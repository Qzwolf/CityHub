package com.hmdp.agent.shop.agent.llm;

import lombok.Value;

@Value
public class ShopAgentLlmToolCall {
    String id;
    String name;
    String argumentsJson;
}
