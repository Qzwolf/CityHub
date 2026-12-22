package com.hmdp.agent.shop.agent.llm;

import java.util.List;

/** Provider-neutral boundary for one model turn. */
public interface ShopAgentLlmClient {
    default boolean isConfigured() {
        return true;
    }

    ShopAgentLlmTurn complete(List<ShopAgentLlmMessage> messages,
                              List<ShopAgentLlmToolDefinition> tools);
}
