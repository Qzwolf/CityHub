package com.hmdp.agent.shop.agent.llm;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** HTTP adapter for providers exposing the OpenAI-compatible chat-completions tool-call format. */
@Component
@ConditionalOnProperty(name = "cityhub.shop-agent.engine", havingValue = "llm")
public class OpenAiCompatibleShopAgentLlmClient implements ShopAgentLlmClient {
    private static final String DEFAULT_ENDPOINT = "https://api.openai.com/v1/chat/completions";

    private final RestTemplate restTemplate;
    private final String endpoint;
    private final String apiKey;
    private final String model;

    @Autowired
    public OpenAiCompatibleShopAgentLlmClient(
            @Value("${cityhub.shop-agent.llm.endpoint:" + DEFAULT_ENDPOINT + "}") String endpoint,
            @Value("${cityhub.shop-agent.llm.api-key:}") String apiKey,
            @Value("${cityhub.shop-agent.llm.model:gpt-4o-mini}") String model,
            @Value("${cityhub.shop-agent.llm.timeout-ms:5000}") int timeoutMs) {
        this(newRestTemplate(timeoutMs), endpoint, apiKey, model);
    }

    OpenAiCompatibleShopAgentLlmClient(RestTemplate restTemplate, String endpoint, String apiKey, String model) {
        this.restTemplate = restTemplate;
        this.endpoint = endpoint;
        this.apiKey = apiKey;
        this.model = model;
    }

    @Override
    public boolean isConfigured() {
        return !isBlank(endpoint) && !isBlank(apiKey) && !isBlank(model);
    }

    @Override
    public ShopAgentLlmTurn complete(List<ShopAgentLlmMessage> messages,
                                     List<ShopAgentLlmToolDefinition> tools) {
        if (!isConfigured()) {
            throw new ShopAgentLlmException("LLM is not configured");
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("model", model);
            payload.put("messages", encodeMessages(messages));
            payload.put("tools", encodeTools(tools));

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.setBearerAuth(apiKey);
            ResponseEntity<JsonNode> response = restTemplate.postForEntity(endpoint,
                    new HttpEntity<>(payload, headers), JsonNode.class);
            if (!response.getStatusCode().is2xxSuccessful()) {
                throw new ShopAgentLlmException("Unexpected LLM response status");
            }
            return decodeTurn(response.getBody());
        } catch (RestClientException | IllegalArgumentException ex) {
            throw new ShopAgentLlmException("LLM request failed", ex);
        }
    }

    private List<Map<String, Object>> encodeMessages(List<ShopAgentLlmMessage> messages) {
        List<Map<String, Object>> encoded = new ArrayList<>();
        for (ShopAgentLlmMessage message : messages) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("role", message.getRole());
            if (message.getContent() != null) {
                item.put("content", message.getContent());
            }
            if (message.getToolCallId() != null) {
                item.put("tool_call_id", message.getToolCallId());
            }
            if (message.getToolCalls() != null && !message.getToolCalls().isEmpty()) {
                List<Map<String, Object>> calls = new ArrayList<>();
                for (ShopAgentLlmToolCall call : message.getToolCalls()) {
                    Map<String, Object> function = new LinkedHashMap<>();
                    function.put("name", call.getName());
                    function.put("arguments", call.getArgumentsJson());
                    Map<String, Object> encodedCall = new LinkedHashMap<>();
                    encodedCall.put("id", call.getId());
                    encodedCall.put("type", "function");
                    encodedCall.put("function", function);
                    calls.add(encodedCall);
                }
                item.put("tool_calls", calls);
            }
            encoded.add(item);
        }
        return encoded;
    }

    private List<Map<String, Object>> encodeTools(List<ShopAgentLlmToolDefinition> tools) {
        List<Map<String, Object>> encoded = new ArrayList<>();
        for (ShopAgentLlmToolDefinition tool : tools) {
            Map<String, Object> function = new LinkedHashMap<>();
            function.put("name", tool.getName());
            function.put("description", tool.getDescription());
            function.put("parameters", tool.getParameters());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("type", "function");
            item.put("function", function);
            encoded.add(item);
        }
        return encoded;
    }

    private ShopAgentLlmTurn decodeTurn(JsonNode body) {
        if (body == null || !body.path("choices").isArray() || body.path("choices").size() != 1) {
            throw new ShopAgentLlmException("Expected one LLM response");
        }
        JsonNode choice = body.path("choices").path(0);
        JsonNode message = choice.path("message");
        if (!"assistant".equals(message.path("role").textValue()) || message.hasNonNull("refusal")) {
            throw new ShopAgentLlmException("LLM returned no assistant message");
        }
        JsonNode contentNode = message.path("content");
        JsonNode callsNode = message.path("tool_calls");
        if ((message.hasNonNull("content") && !contentNode.isTextual())
                || (message.hasNonNull("tool_calls") && !callsNode.isArray())) {
            throw new ShopAgentLlmException("Malformed assistant message");
        }
        String finishReason = choice.path("finish_reason").textValue();
        if (callsNode.size() == 0) {
            if (!"stop".equals(finishReason) || isBlank(contentNode.textValue())) {
                throw new ShopAgentLlmException("Incomplete assistant answer");
            }
            return ShopAgentLlmTurn.answer(contentNode.textValue());
        }
        if (!"tool_calls".equals(finishReason)) {
            throw new ShopAgentLlmException("Incomplete assistant tool calls");
        }
        List<ShopAgentLlmToolCall> calls = new ArrayList<>();
        for (JsonNode call : callsNode) {
            JsonNode function = call.path("function");
            String id = call.path("id").textValue();
            String name = function.path("name").textValue();
            String arguments = function.path("arguments").textValue();
            if (!"function".equals(call.path("type").textValue())
                    || isBlank(id) || isBlank(name) || isBlank(arguments)) {
                throw new ShopAgentLlmException("Invalid assistant tool call");
            }
            calls.add(new ShopAgentLlmToolCall(id, name, arguments));
        }
        return new ShopAgentLlmTurn(contentNode.textValue(), calls);
    }

    private static RestTemplate newRestTemplate(int timeoutMs) {
        if (timeoutMs < 100 || timeoutMs > 60000) {
            throw new IllegalArgumentException("LLM timeout must be between 100 and 60000 milliseconds");
        }
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(timeoutMs);
        factory.setReadTimeout(timeoutMs);
        return new RestTemplate(factory);
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
