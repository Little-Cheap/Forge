package com.forge.api.app;

import com.forge.spi.app.AppDeploymentDriver;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 本地部署驱动：把静态产物写入 .run/apps，并托管真实 Python HTTP 进程。
 * 健康检查必须通过才返回 active；进程启动失败、端口不可用或页面标记不符都会如实返回 failed。
 * 仅用于开发/联调，访问控制由 forge-api 的 /apps/{tenant}/{app} 网关执行。
 */
@Component
public class LocalAppDeploymentDriver implements AppDeploymentDriver {

    private static final Logger log = LoggerFactory.getLogger(LocalAppDeploymentDriver.class);

    private final AppPlatformProperties properties;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    public LocalAppDeploymentDriver(AppPlatformProperties properties) {
        this.properties = properties;
    }

    @Override
    public String name() {
        return "local";
    }

    @Override
    public boolean supports(String environment) {
        return properties.enabled() && ("dev".equals(environment) || "staging".equals(environment));
    }

    @Override
    public DeployResult deploy(DeployRequest request) {
        Path directory;
        try {
            directory = artifactDirectory(request);
            writeFiles(directory, request.files());
        } catch (IOException ex) {
            return DeployResult.failed(null, "写入静态产物失败：" + ex.getMessage(),
                    Map.of("healthy", false), Map.of());
        }

        int port = allocatePort();
        if (port <= 0) {
            return DeployResult.failed(null,
                    "本地端口区间 " + properties.local().portMin() + "-" + properties.local().portMax()
                            + " 无可用端口", Map.of("healthy", false), Map.of("directory", directory.toString()));
        }
        Path logFile = directory.resolve("server.log");
        Process process;
        try {
            process = startProcess(port, directory, logFile);
        } catch (IOException ex) {
            return DeployResult.failed(null, "启动本地进程失败：" + ex.getMessage(),
                    Map.of("healthy", false, "logFile", logFile.toString()),
                    Map.of("directory", directory.toString()));
        }

        Map<String, Object> runtime = runtime(process, port, directory, logFile, request);
        HealthResult health = waitHealthy(request.appKey(), port, properties.local().startTimeoutMs());
        if (!health.healthy()) {
            stop(process);
            Map<String, Object> detail = new LinkedHashMap<>(health.detail());
            detail.put("logTail", tail(logFile, 800));
            return DeployResult.failed(unitRef(port), "本地进程健康检查未通过：" + health.detail().get("message"),
                    detail, runtime);
        }
        return DeployResult.active(unitRef(port), accessUrl(request.tenantCode(), request.appKey()),
                health.detail(), runtime);
    }

    @Override
    public DeployResult rollback(UnitState state) {
        Map<String, Object> runtime = state.runtime() == null ? Map.of() : state.runtime();
        int port = intValue(runtime.get("port"));
        String host = String.valueOf(runtime.getOrDefault("host", properties.local().bindHost()));
        String appKey = String.valueOf(runtime.getOrDefault("appKey", ""));
        String directoryValue = String.valueOf(runtime.getOrDefault("directory", ""));
        if (port <= 0 || directoryValue.isBlank()) {
            return DeployResult.failed(state.unitRef(), "回滚失败：部署单元缺少端口或产物目录",
                    Map.of("healthy", false), runtime);
        }
        Path directory = Paths.get(directoryValue);
        if (!Files.isDirectory(directory)) {
            return DeployResult.failed(state.unitRef(), "回滚失败：产物目录已不存在 " + directoryValue,
                    Map.of("healthy", false), runtime);
        }
        HealthResult existing = probe(appKey, host, port);
        if (isAlive(runtime) && existing.healthy()) {
            return DeployResult.active(state.unitRef(), String.valueOf(runtime.getOrDefault("accessUrl", "")),
                    existing.detail(), runtime);
        }
        Path logFile = directory.resolve("server.log");
        try {
            Process process = startProcess(port, directory, logFile);
            Map<String, Object> restarted = new LinkedHashMap<>(runtime);
            restarted.put("pid", process.pid());
            restarted.put("restartedAt", OffsetDateTime.now(ZoneOffset.UTC).toString());
            HealthResult health = waitHealthy(appKey, port, properties.local().startTimeoutMs());
            if (!health.healthy()) {
                stop(process);
                return DeployResult.failed(state.unitRef(), "回滚重启后健康检查未通过："
                        + health.detail().get("message"), health.detail(), restarted);
            }
            return DeployResult.active(state.unitRef(), String.valueOf(runtime.getOrDefault("accessUrl", "")),
                    health.detail(), restarted);
        } catch (IOException ex) {
            return DeployResult.failed(state.unitRef(), "回滚重启进程失败：" + ex.getMessage(),
                    Map.of("healthy", false), runtime);
        }
    }

    @Override
    public void destroy(UnitState state) {
        Map<String, Object> runtime = state.runtime() == null ? Map.of() : state.runtime();
        int port = intValue(runtime.get("port"));
        long pid = longValue(runtime.get("pid"));
        if (pid > 0) {
            ProcessHandle.of(pid).ifPresent(handle -> {
                handle.destroy();
                try {
                    handle.onExit().get(2, java.util.concurrent.TimeUnit.SECONDS);
                } catch (Exception ex) {
                    handle.destroyForcibly();
                }
            });
        } else if (port > 0) {
            log.warn("销毁本地部署单元缺少 PID，仅记录 unitRef={}", state.unitRef());
        }
    }

    @Override
    public HealthResult health(UnitState state) {
        Map<String, Object> runtime = state.runtime() == null ? Map.of() : state.runtime();
        int port = intValue(runtime.get("port"));
        String host = String.valueOf(runtime.getOrDefault("host", properties.local().bindHost()));
        String appKey = String.valueOf(runtime.getOrDefault("appKey", ""));
        Map<String, Object> detail = new LinkedHashMap<>();
        if (port <= 0) {
            detail.put("healthy", false);
            detail.put("message", "部署单元缺少端口");
            return new HealthResult(false, detail);
        }
        boolean alive = isAlive(runtime);
        HealthResult probe = probe(appKey, host, port);
        detail.putAll(probe.detail());
        detail.put("processAlive", alive);
        detail.put("healthy", alive && probe.healthy());
        if (!alive) {
            detail.put("message", "本地进程不存在或已退出");
        }
        return new HealthResult(alive && probe.healthy(), detail);
    }

    private Path artifactDirectory(DeployRequest request) throws IOException {
        Path root = Paths.get(properties.local().runDir()).toAbsolutePath().normalize();
        Path directory = root.resolve(request.tenantId())
                .resolve(request.appKey())
                .resolve("v" + request.version() + "-" + request.deploymentId().substring(0, 8));
        Files.createDirectories(directory);
        return directory;
    }

    private void writeFiles(Path directory, Map<String, byte[]> files) throws IOException {
        for (Map.Entry<String, byte[]> entry : files.entrySet()) {
            String name = entry.getKey();
            if (name.contains("..") || name.startsWith("/") || name.contains("\\")) {
                throw new IOException("产物文件名不合法：" + name);
            }
            Path target = directory.resolve(name).normalize();
            if (!target.startsWith(directory)) {
                throw new IOException("产物路径越界：" + name);
            }
            Files.write(target, entry.getValue());
        }
    }

    private Process startProcess(int port, Path directory, Path logFile) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(
                properties.local().python(), "-m", "http.server", String.valueOf(port),
                "--bind", properties.local().bindHost(), "--directory", directory.toString());
        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.appendTo(logFile.toFile()));
        return builder.start();
    }

    private HealthResult waitHealthy(String appKey, int port, int timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        HealthResult last = probe(appKey, properties.local().bindHost(), port);
        while (!last.healthy() && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(150);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
            last = probe(appKey, properties.local().bindHost(), port);
        }
        return last;
    }

    private HealthResult probe(String appKey, String host, int port) {
        long startedAt = System.nanoTime();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("url", "http://" + host + ":" + port + "/health.json");
        detail.put("checkedAt", OffsetDateTime.now(ZoneOffset.UTC).toString());
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("http://" + host + ":" + port + "/health.json"))
                    .timeout(Duration.ofMillis(properties.local().healthTimeoutMs()))
                    .GET()
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            String body = response.body() == null ? "" : response.body();
            String normalized = body.replaceAll("\\s+", "");
            boolean markerOk = (appKey == null || appKey.isBlank())
                    || normalized.contains("\"app\":\"" + appKey + "\"");
            boolean ok = response.statusCode() == 200 && markerOk;
            detail.put("statusCode", response.statusCode());
            detail.put("markerOk", markerOk);
            detail.put("latencyMs", (System.nanoTime() - startedAt) / 1_000_000);
            detail.put("healthy", ok);
            if (!ok) {
                detail.put("message", markerOk ? "健康检查返回非 200" : "健康检查标记不匹配");
            }
            return new HealthResult(ok, detail);
        } catch (Exception ex) {
            detail.put("latencyMs", (System.nanoTime() - startedAt) / 1_000_000);
            detail.put("healthy", false);
            detail.put("message", "无法访问本地进程：" + ex.getClass().getSimpleName());
            return new HealthResult(false, detail);
        }
    }

    private boolean isAlive(Map<String, Object> runtime) {
        long pid = longValue(runtime.get("pid"));
        return pid > 0 && ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
    }

    private void stop(Process process) {
        process.destroy();
        try {
            if (!process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
    }

    private Map<String, Object> runtime(Process process, int port, Path directory, Path logFile,
                                        DeployRequest request) {
        Map<String, Object> runtime = new LinkedHashMap<>();
        runtime.put("driver", "local");
        runtime.put("pid", process.pid());
        runtime.put("port", port);
        runtime.put("host", properties.local().bindHost());
        runtime.put("directory", directory.toString());
        runtime.put("logFile", logFile.toString());
        runtime.put("appKey", request.appKey());
        runtime.put("tenantCode", request.tenantCode());
        runtime.put("version", request.version());
        runtime.put("deployedAt", OffsetDateTime.now(ZoneOffset.UTC).toString());
        runtime.put("accessUrl", accessUrl(request.tenantCode(), request.appKey()));
        return runtime;
    }

    private String accessUrl(String tenantCode, String appKey) {
        String base = properties.publicBaseUrl().replaceAll("/+$", "");
        return base + "/apps/" + tenantCode + "/" + appKey;
    }

    private String unitRef(int port) {
        return "local://" + properties.local().bindHost() + ":" + port;
    }

    private int allocatePort() {
        for (int port = properties.local().portMin(); port <= properties.local().portMax(); port++) {
            try (ServerSocket socket = new ServerSocket()) {
                socket.setReuseAddress(false);
                socket.bind(new InetSocketAddress(properties.local().bindHost(), port));
                return port;
            } catch (IOException ignored) {
                // 端口占用则继续尝试下一个
            }
        }
        return -1;
    }

    private static int intValue(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    private static long longValue(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    /** 供排障：读取进程日志尾部。 */
    static String tail(Path logFile, int maxChars) {
        try {
            if (!Files.exists(logFile) || Files.size(logFile) > 256 * 1024) {
                return "";
            }
            String content = Files.readString(logFile, StandardCharsets.UTF_8);
            return content.length() <= maxChars ? content : content.substring(content.length() - maxChars);
        } catch (IOException ex) {
            return "";
        }
    }

    static String shortId(UUID id) {
        return Optional.ofNullable(id).map(value -> value.toString().substring(0, 8)).orElse("");
    }
}
