package com.hmall.agent.model;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmall.agent.config.AgentProperties;
import com.hmall.agent.tool.ToolDefinition;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
/** OpenAI-compatible 适配器；API Key 只用于请求头，不进入日志或错误消息。 */
public class OpenAiCompatibleChatModel implements ChatModel {

    private final AgentProperties properties;
    private final ObjectMapper objectMapper;
    private final RestTemplate restTemplate;

    public OpenAiCompatibleChatModel(AgentProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        int timeout = Math.max(1, properties.getToolTimeoutMs());
        requestFactory.setConnectTimeout(timeout);
        requestFactory.setReadTimeout(timeout);
        this.restTemplate = new RestTemplate(requestFactory);
    }

    @Override
    public ModelResponse complete(List<ChatMessage> messages,
                                 List<ToolDefinition> tools,
                                 String traceId) {
        // 未配置模型时直接返回受控失败，启动和单元测试不依赖外部服务。
        if (!StringUtils.hasText(properties.getModelBaseUrl())
                || !StringUtils.hasText(properties.getModelName())
                || !StringUtils.hasText(properties.getModelApiKey())) {
            return ModelResponse.failure("MODEL_NOT_CONFIGURED", "模型服务未配置");
        }

        try {
            Map<String, Object> request = new HashMap<>();
            request.put("model", properties.getModelName());
            request.put("messages", toRequestMessages(messages));
            request.put("tools", toRequestTools(tools));
            request.put("temperature", 0);

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            // 密钥不拼接到 URL，也不写入异常文本或审计内容。
            headers.setBearerAuth(properties.getModelApiKey());
            ResponseEntity<String> response = restTemplate.postForEntity(
                    endpoint(), new HttpEntity<>(request, headers), String.class);
            return parseResponse(response.getBody());
        } catch (RestClientException ex) {
            return ModelResponse.failure("MODEL_UNAVAILABLE", "模型服务暂时不可用");
        } catch (Exception ex) {
            return ModelResponse.failure("MODEL_INVALID_RESPONSE", "模型返回格式无效");
        }
    }

    private String endpoint() {
        String baseUrl = properties.getModelBaseUrl().trim();
        if (baseUrl.endsWith("/chat/completions")) {
            return baseUrl;
        }
        return baseUrl.replaceAll("/+$", "") + "/chat/completions";
    }

    private List<Map<String, Object>> toRequestMessages(List<ChatMessage> messages) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (ChatMessage message : messages) {
            Map<String, Object> item = new HashMap<>();
            item.put("role", message.getRole());
            item.put("content", message.getContent());
            if ("tool".equals(message.getRole())) {
                item.put("name", message.getToolName());
            }
            result.add(item);
        }
        return result;
    }

    private List<Map<String, Object>> toRequestTools(List<ToolDefinition> tools) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (ToolDefinition definition : tools) {
            Map<String, Object> function = new HashMap<>();
            function.put("name", definition.getName());
            function.put("description", definition.getDescription());
            function.put("parameters", parseSchema(definition.getJsonSchema()));
            Map<String, Object> item = new HashMap<>();
            item.put("type", "function");
            item.put("function", function);
            result.add(item);
        }
        return result;
    }

    private Object parseSchema(String schema) {
        try {
            return objectMapper.readTree(schema);
        } catch (Exception ex) {
            return Collections.singletonMap("type", "object");
        }
    }

    private ModelResponse parseResponse(String body) throws Exception {
        // 只读取 choices[0] 的 message，未知响应字段不会进入业务对象。
        if (!StringUtils.hasText(body)) {
            return ModelResponse.failure("MODEL_INVALID_RESPONSE", "模型返回为空");
        }
        JsonNode root = objectMapper.readTree(body);
        JsonNode choices = root.path("choices");
        if (!choices.isArray() || choices.isEmpty()) {
            return ModelResponse.failure("MODEL_INVALID_RESPONSE", "模型未返回有效选择");
        }
        JsonNode message = choices.get(0).path("message");
        String text = message.path("content").isNull()
                ? null : message.path("content").asText(null);
        List<ToolCall> calls = new ArrayList<>();
        JsonNode toolCalls = message.path("tool_calls");
        if (toolCalls.isArray()) {
            for (JsonNode call : toolCalls) {
                String id = call.path("id").asText(null);
                JsonNode function = call.path("function");
                String name = function.path("name").asText(null);
                String arguments = function.path("arguments").asText("{}");
                Map<String, Object> parsedArguments = objectMapper.readValue(
                        arguments, new TypeReference<Map<String, Object>>() { });
                calls.add(new ToolCall(id, name, parsedArguments));
            }
        }
        JsonNode usage = root.path("usage");
        return ModelResponse.toolCalls(calls, text,
                integerOrNull(usage, "prompt_tokens"),
                integerOrNull(usage, "completion_tokens"),
                integerOrNull(usage, "total_tokens"));
    }

    private Integer integerOrNull(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isInt() ? value.intValue() : null;
    }
}
