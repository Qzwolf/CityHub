package com.hmdp.agent.shop.agent.llm;

import lombok.Value;

import java.util.Collections;
import java.util.List;

/** Internal chat message representation independent of any provider SDK. */
@Value
public class ShopAgentLlmMessage {
    String role;
    String content;
    String toolCallId;
    String name;
    List<ShopAgentLlmToolCall> toolCalls;

    public static ShopAgentLlmMessage text(String role, String content) {
        return new ShopAgentLlmMessage(role, content, null, null, Collections.<ShopAgentLlmToolCall>emptyList());
    }

    public static ShopAgentLlmMessage assistantToolCalls(List<ShopAgentLlmToolCall> calls) {
        return new ShopAgentLlmMessage("assistant", null, null, null, calls);
    }

    public static ShopAgentLlmMessage toolResult(String callId, String name, String content) {
        return new ShopAgentLlmMessage("tool", content, callId, name,
                Collections.<ShopAgentLlmToolCall>emptyList());
    }
}
