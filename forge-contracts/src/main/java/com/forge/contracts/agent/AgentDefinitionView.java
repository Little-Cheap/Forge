package com.forge.contracts.agent;

import java.util.Map;

/** 运行时读取的已发布 Agent 定义（内部接口）。 */
public record AgentDefinitionView(
        String id,
        String key,
        String name,
        String versionId,
        Integer version,
        String status,
        Map<String, Object> spec) {
}
