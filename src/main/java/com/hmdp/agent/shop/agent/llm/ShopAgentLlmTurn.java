package com.hmdp.agent.shop.agent.llm;

import lombok.Value;

import java.util.Collections;
import java.util.List;

@Value
public class ShopAgentLlmTurn {
    String content;
    List<ShopAgentLlmToolCall> toolCalls;

    public static ShopAgentLlmTurn answer(String content) {
        return new ShopAgentLlmTurn(content, Collections.<ShopAgentLlmToolCall>emptyList());
    }
}
