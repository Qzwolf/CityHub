package com.hmdp.agent.shop.agent.llm;

import lombok.Value;

import java.util.Map;

@Value
public class ShopAgentLlmToolDefinition {
    String name;
    String description;
    Map<String, Object> parameters;
}
