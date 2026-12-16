package com.forge.api.app;

import com.forge.spi.app.AppDeploymentDriver;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 生产部署驱动：生成 K8s 清单（Deployment/Service/Ingress/ConfigMap/Secret），不连接集群、不下发。
 * 因此状态只能是 rendered（清单已生成、未生效），绝不返回 active，也不能作为发布成功。
 */
@Component
public class K8sAppDeploymentDriver implements AppDeploymentDriver {

    private final AppPlatformProperties properties;
    private final SecureRandom random = new SecureRandom();

    public K8sAppDeploymentDriver(AppPlatformProperties properties) {
        this.properties = properties;
    }

    @Override
    public String name() {
        return "k8s";
    }

    @Override
    public boolean supports(String environment) {
        return properties.enabled() && "prod".equals(environment);
    }

    @Override
    public DeployResult deploy(DeployRequest request) {
        String namespace = namespace(request.tenantCode());
        String name = "app-" + request.appKey();
        String host = request.appKey() + "-" + request.tenantCode() + "." + properties.k8s().domain();
        Path directory = directory(request);
        Map<String, String> manifests = manifests(request, namespace, name, host);
        Map<String, byte[]> files = new LinkedHashMap<>(request.files());
        try {
            Files.createDirectories(directory);
            for (Map.Entry<String, String> entry : manifests.entrySet()) {
                Path target = directory.resolve(entry.getKey());
                Files.createDirectories(target.getParent());
                Files.writeString(target, entry.getValue(), StandardCharsets.UTF_8);
            }
        } catch (IOException ex) {
            return DeployResult.failed(null, "生成 K8s 清单失败：" + ex.getMessage(),
                    Map.of("healthy", false, "applied", false), Map.of());
        }

        Map<String, Object> health = new LinkedHashMap<>();
        health.put("healthy", false);
        health.put("applied", false);
        health.put("reason", "K8S_MANIFESTS_ONLY");
        health.put("message", "已生成清单，未连接集群、未下发；状态不是发布成功");
        health.put("checkedAt", OffsetDateTime.now(ZoneOffset.UTC).toString());
        health.put("manifests", List.copyOf(manifests.keySet()));

        Map<String, Object> runtime = new LinkedHashMap<>();
        runtime.put("driver", "k8s");
        runtime.put("namespace", namespace);
        runtime.put("deployment", name);
        runtime.put("host", host);
        runtime.put("manifestDir", directory.toString());
        runtime.put("image", properties.k8s().image());
        runtime.put("renderedAt", OffsetDateTime.now(ZoneOffset.UTC).toString());

        return DeployResult.rendered("k8s://" + namespace + "/deployments/" + name,
                "https://" + host, health, runtime);
    }

    @Override
    public DeployResult rollback(UnitState state) {
        Map<String, Object> runtime = state.runtime() == null ? Map.of() : state.runtime();
        return DeployResult.failed(state.unitRef(),
                "K8s 清单尚未下发到集群，无法回滚；请在集群侧按清单发布后再使用平台回滚",
                Map.of("healthy", false, "applied", false), runtime);
    }

    @Override
    public void destroy(UnitState state) {
        // 未下发集群，无需销毁；清单目录保留作为审计产物。
    }

    @Override
    public HealthResult health(UnitState state) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("healthy", false);
        detail.put("applied", false);
        detail.put("reason", "K8S_MANIFESTS_ONLY");
        detail.put("message", "平台未连接集群，无法执行集群健康检查");
        return new HealthResult(false, detail);
    }

    private Map<String, String> manifests(DeployRequest request, String namespace, String name, String host) {
        Map<String, Object> spec = request.spec();
        Map<String, Object> resources = AppSpecValidator.asMap(spec.get("resources"));
        String cpu = String.valueOf(resources.getOrDefault("cpu", "0.25"));
        String memory = String.valueOf(resources.getOrDefault("memory", "256Mi"));
        int replicas = intValue(resources.getOrDefault("minReplicas", 1), 1);
        int maxReplicas = intValue(resources.getOrDefault("maxReplicas", 1), 1);
        int max = Math.max(maxReplicas, replicas);
        String labels = "app.kubernetes.io/name: " + name + "\n"
                + "app.kubernetes.io/managed-by: forge\n"
                + "forge.io/tenant: " + request.tenantCode() + "\n"
                + "forge.io/app: " + request.appKey();

        String configMap = """
                apiVersion: v1
                kind: ConfigMap
                metadata:
                  name: %s-assets
                  namespace: %s
                  labels:
                %s
                data:
                  index.html: |-
                %s
                  manifest.json: |-
                %s
                  health.json: |-
                %s
                """.formatted(name, namespace, indent(labels, 4),
                indent(text(request.files().get("index.html")), 6),
                indent(text(request.files().get("manifest.json")), 6),
                indent(text(request.files().get("health.json")), 6));

        String secret = """
                apiVersion: v1
                kind: Secret
                metadata:
                  name: %s-access
                  namespace: %s
                  labels:
                %s
                type: Opaque
                data:
                  access-token: %s
                """.formatted(name, namespace, indent(labels, 4), token());

        String deployment = """
                apiVersion: apps/v1
                kind: Deployment
                metadata:
                  name: %s
                  namespace: %s
                  labels:
                %s
                spec:
                  replicas: %d
                  selector:
                    matchLabels:
                      app.kubernetes.io/name: %s
                  template:
                    metadata:
                      labels:
                        app.kubernetes.io/name: %s
                        forge.io/tenant: %s
                        forge.io/app: %s
                    spec:
                      automountServiceAccountToken: false
                      securityContext:
                        runAsNonRoot: true
                        seccompProfile:
                          type: RuntimeDefault
                      containers:
                        - name: app-runtime
                          image: %s
                          imagePullPolicy: IfNotPresent
                          ports:
                            - name: http
                              containerPort: %d
                          resources:
                            requests:
                              cpu: "%s"
                              memory: "%s"
                            limits:
                              cpu: "%s"
                              memory: "%s"
                          readinessProbe:
                            httpGet:
                              path: /health.json
                              port: http
                            initialDelaySeconds: 2
                            periodSeconds: 5
                          livenessProbe:
                            httpGet:
                              path: /health.json
                              port: http
                            initialDelaySeconds: 10
                            periodSeconds: 15
                          securityContext:
                            allowPrivilegeEscalation: false
                            readOnlyRootFilesystem: true
                          volumeMounts:
                            - name: assets
                              mountPath: /usr/share/nginx/html
                              readOnly: true
                            - name: cache
                              mountPath: /var/cache/nginx
                            - name: run
                              mountPath: /var/run
                      volumes:
                        - name: assets
                          configMap:
                            name: %s-assets
                        - name: cache
                          emptyDir: {}
                        - name: run
                          emptyDir: {}
                  strategy:
                    type: RollingUpdate
                    rollingUpdate:
                      maxSurge: 1
                      maxUnavailable: 0
                  minReadySeconds: 3
                """.formatted(name, namespace, indent(labels, 4), Math.max(replicas, 1), name, name,
                request.tenantCode(), request.appKey(), properties.k8s().image(),
                properties.k8s().containerPort(), cpu, memory, cpu, memory, name);

        String hpa = max > 1 ? """
                apiVersion: autoscaling/v2
                kind: HorizontalPodAutoscaler
                metadata:
                  name: %s
                  namespace: %s
                spec:
                  scaleTargetRef:
                    apiVersion: apps/v1
                    kind: Deployment
                    name: %s
                  minReplicas: %d
                  maxReplicas: %d
                  metrics:
                    - type: Resource
                      resource:
                        name: cpu
                        target:
                          type: Utilization
                          averageUtilization: 70
                """.formatted(name, namespace, name, Math.max(replicas, 1), max) : "";

        String service = """
                apiVersion: v1
                kind: Service
                metadata:
                  name: %s
                  namespace: %s
                  labels:
                %s
                spec:
                  type: ClusterIP
                  selector:
                    app.kubernetes.io/name: %s
                  ports:
                    - name: http
                      port: 80
                      targetPort: http
                """.formatted(name, namespace, indent(labels, 4), name);

        String ingress = """
                apiVersion: networking.k8s.io/v1
                kind: Ingress
                metadata:
                  name: %s
                  namespace: %s
                  labels:
                %s
                  annotations:
                    nginx.ingress.kubernetes.io/ssl-redirect: "false"
                    forge.io/access-policy: "%s"
                    forge.io/tls-secret: "%s-tls"
                spec:
                  ingressClassName: %s
                  rules:
                    - host: %s
                      http:
                        paths:
                          - path: /
                            pathType: Prefix
                            backend:
                              service:
                                name: %s
                                port:
                                  number: 80
                """.formatted(name, namespace, indent(labels, 4), visibility(spec),
                name, properties.k8s().ingressClass(), host, name);

        List<String> documents = new java.util.ArrayList<>(List.of(configMap, secret, deployment));
        if (!hpa.isBlank()) {
            documents.add(hpa);
        }
        documents.add(service);
        documents.add(ingress);
        String all = String.join("\n---\n", documents);
        Map<String, String> manifests = new LinkedHashMap<>();
        manifests.put("k8s/configmap.yaml", configMap);
        manifests.put("k8s/secret.yaml", secret);
        manifests.put("k8s/deployment.yaml", deployment);
        if (!hpa.isBlank()) {
            manifests.put("k8s/hpa.yaml", hpa);
        }
        manifests.put("k8s/service.yaml", service);
        manifests.put("k8s/ingress.yaml", ingress);
        manifests.put("k8s/all.yaml", all);
        return manifests;
    }

    private String visibility(Map<String, Object> spec) {
        return String.valueOf(AppSpecValidator.asMap(spec.get("permissions")).getOrDefault("visibility", "tenant"));
    }

    private Path directory(DeployRequest request) {
        Path root = Paths.get(properties.local().runDir()).toAbsolutePath().normalize();
        return root.resolve(request.tenantId())
                .resolve(request.appKey())
                .resolve("v" + request.version() + "-" + request.deploymentId().substring(0, 8))
                .resolve("k8s-bundle");
    }

    private String namespace(String tenantCode) {
        return properties.k8s().namespacePrefix() + "-" + tenantCode;
    }

    private String token() {
        byte[] bytes = new byte[24];
        random.nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static String text(byte[] value) {
        return value == null ? "" : new String(value, StandardCharsets.UTF_8);
    }

    private static String indent(String value, int spaces) {
        String prefix = " ".repeat(spaces);
        return value.lines().map(line -> prefix + line).reduce((left, right) -> left + "\n" + right).orElse("");
    }

    private static int intValue(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return value == null ? fallback : Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }
}
