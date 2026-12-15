package com.forge.modelgateway.chat;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;

/** OpenAI 兼容请求的最小字段集。未知字段忽略，保证向前兼容。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ChatCompletionRequest(
        String model,
        List<ChatMessage> messages,
        Boolean stream,
        @JsonProperty("max_tokens") Integer maxTokens,
        Double temperature,
        @JsonProperty("stream_options") Map<String, Object> streamOptions) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ChatMessage(String role, String content) {
    }
}
