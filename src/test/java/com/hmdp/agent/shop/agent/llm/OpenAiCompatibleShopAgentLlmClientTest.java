package com.hmdp.agent.shop.agent.llm;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class OpenAiCompatibleShopAgentLlmClientTest {
    private static final String ENDPOINT = "https://llm.example.test/v1/chat/completions";
    private static final String CALL = "{\"choices\":[{\"finish_reason\":\"tool_calls\",\"message\":{"
            + "\"role\":\"assistant\",\"content\":null,\"tool_calls\":[{\"id\":\"call-1\",\"type\":\"function\","
            + "\"function\":{\"name\":\"search_shops\",\"arguments\":\"{\\\"keyword\\\":\\\"tea\\\"}\"}}]}}]}";
    private static final String ANSWER = "{\"choices\":[{\"finish_reason\":\"stop\","
            + "\"message\":{\"role\":\"assistant\",\"content\":\"done\"}}]}";

    private final RestTemplate http = new RestTemplate();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(http).build();
    private final ShopAgentLlmClient client = new OpenAiCompatibleShopAgentLlmClient(
            http, ENDPOINT, "test-key", "test-model");

    @Test
    void exchangesToolDefinitionsCallsAndResults() {
        server.expect(requestTo(ENDPOINT))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer test-key"))
                .andExpect(jsonPath("$.model").value("test-model"))
                .andExpect(jsonPath("$.tools[0].function.name").value("search_shops"))
                .andRespond(withSuccess(CALL, MediaType.APPLICATION_JSON));
        server.expect(requestTo(ENDPOINT))
                .andExpect(jsonPath("$.messages[1].role").value("assistant"))
                .andExpect(jsonPath("$.messages[1].tool_calls[0].id").value("call-1"))
                .andExpect(jsonPath("$.messages[1].tool_calls[0].type").value("function"))
                .andExpect(jsonPath("$.messages[1].tool_calls[0].function.name").value("search_shops"))
                .andExpect(jsonPath("$.messages[1].tool_calls[0].function.arguments").value("{\"keyword\":\"tea\"}"))
                .andExpect(jsonPath("$.messages[2].role").value("tool"))
                .andExpect(jsonPath("$.messages[2].tool_call_id").value("call-1"))
                .andExpect(jsonPath("$.messages[2].content").value("{\"shops\":[]}"))
                .andRespond(withSuccess(ANSWER, MediaType.APPLICATION_JSON));

        List<ShopAgentLlmToolDefinition> tools = Collections.singletonList(new ShopAgentLlmToolDefinition(
                "search_shops", "Search shops", Collections.singletonMap("type", "object")));
        List<ShopAgentLlmMessage> messages = new ArrayList<>();
        messages.add(ShopAgentLlmMessage.text("user", "find tea"));
        assertTrue(client.isConfigured());
        ShopAgentLlmTurn turn = client.complete(messages, tools);
        assertEquals(1, turn.getToolCalls().size());
        ShopAgentLlmToolCall call = turn.getToolCalls().get(0);
        messages.add(ShopAgentLlmMessage.assistantToolCalls(turn.getToolCalls()));
        messages.add(ShopAgentLlmMessage.toolResult(call.getId(), call.getName(), "{\"shops\":[]}"));
        assertEquals("done", client.complete(messages, tools).getContent());
        server.verify();
    }

    @Test
    void missingConfigurationNeverMakesARequest() {
        assertFalse(new OpenAiCompatibleShopAgentLlmClient(http, null, "key", "model").isConfigured());
        assertFalse(new OpenAiCompatibleShopAgentLlmClient(http, ENDPOINT, "key", "").isConfigured());
        ShopAgentLlmClient missing = new OpenAiCompatibleShopAgentLlmClient(http, ENDPOINT, "  ", "model");
        assertFalse(missing.isConfigured());
        assertThrows(ShopAgentLlmException.class, () -> missing.complete(Collections.emptyList(), Collections.emptyList()));
        server.verify();
    }

    @ParameterizedTest
    @MethodSource("invalidResponses")
    void rejectsIncompleteOrMalformedTurns(String response) {
        server.expect(requestTo(ENDPOINT)).andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        assertThrows(ShopAgentLlmException.class, () -> client.complete(Collections.emptyList(), Collections.emptyList()));
        server.verify();
    }

    static Stream<String> invalidResponses() {
        return Stream.of("{}",
                ANSWER.replace("stop", "length"),
                ANSWER.replace("assistant", "user"),
                ANSWER.replace("\"done\"", "42"),
                ANSWER.replace("\"done\"", "\"done\",\"tool_calls\":{}"),
                CALL.replace("\"tool_calls\",\"message\"", "\"stop\",\"message\""),
                CALL.replace("\"type\":\"function\"", "\"type\":\"custom\""),
                CALL.replace("\"call-1\"", "1"),
                CALL.replace("\"search_shops\"", "true"),
                CALL.replace("\"{\\\"keyword\\\":\\\"tea\\\"}\"", "{}"));
    }

    @Test
    void wrapsProviderErrorsAndSocketTimeouts() {
        server.expect(requestTo(ENDPOINT)).andRespond(withServerError().body("private provider error"));
        server.expect(requestTo(ENDPOINT)).andRespond(request -> {
            throw new SocketTimeoutException();
        });
        ShopAgentLlmException error = assertThrows(ShopAgentLlmException.class,
                () -> client.complete(Collections.emptyList(), Collections.emptyList()));
        assertFalse(error.getMessage().contains("private provider error"));
        ShopAgentLlmException timeout = assertThrows(ShopAgentLlmException.class,
                () -> client.complete(Collections.emptyList(), Collections.emptyList()));
        assertTrue(timeout.getCause().getCause() instanceof SocketTimeoutException);
        server.verify();
    }
}
