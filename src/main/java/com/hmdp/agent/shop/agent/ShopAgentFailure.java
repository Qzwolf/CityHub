package com.hmdp.agent.shop.agent;

/** Only internal, stable error codes may cross the orchestration boundary. */
final class ShopAgentFailure extends RuntimeException {
    ShopAgentFailure(String code) {
        super(code);
    }

    String getCode() {
        return getMessage();
    }
}
