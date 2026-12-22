package com.hmdp.agent.shop.agent.llm;

public class ShopAgentLlmException extends RuntimeException {
    public ShopAgentLlmException(String message) {
        super(message);
    }

    public ShopAgentLlmException(String message, Throwable cause) {
        super(message, cause);
    }
}
