package com.forge.api.mcp;

import com.forge.common.mcp.McpProtocolClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ForgeException;
import com.forge.common.mcp.CredentialCipher;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** MCP 客户端与凭据加密 Bean。生产未配置主密钥时启动即失败，避免明文凭据落库。 */
@Configuration
public class McpConfig {

    private static final String LOCAL_MASTER_KEY = "forge-local-mcp-master-key-change-me";

    @Bean
    public CredentialCipher mcpCredentialCipher(ForgeProperties properties) {
        String key = properties.mcp().masterKey();
        if (key == null || key.isBlank()) {
            if (!"local".equals(properties.env())) {
                throw new ForgeException("MCP_MASTER_KEY_MISSING", org.springframework.http.HttpStatus.FAILED_DEPENDENCY,
                        "非 local 环境必须配置 forge.mcp.master-key（AES-256-GCM 数据密钥）");
            }
            key = LOCAL_MASTER_KEY;
        }
        return new CredentialCipher(key);
    }

    @Bean
    public McpProtocolClient mcpProtocolClient(ObjectMapper json, ForgeProperties properties) {
        return new McpProtocolClient(json,
                Duration.ofSeconds(Math.max(1, properties.mcp().connectTimeoutSeconds())));
    }
}
