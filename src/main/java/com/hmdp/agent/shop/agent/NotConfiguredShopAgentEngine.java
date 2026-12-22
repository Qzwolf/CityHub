package com.hmdp.agent.shop.agent;

import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.util.Collections;

/** Default engine when model access is disabled or unavailable. */
@Component
@ConditionalOnProperty(name = "cityhub.shop-agent.engine", havingValue = "fallback", matchIfMissing = true)
public class NotConfiguredShopAgentEngine implements ShopAgentEngine {
    @Override
    public ShopAgentResponse respond(ShopAgentRequest request) {
        String conversationId = ShopAgentInput.conversationId(request);
        ShopAgentResponse rejected = ShopAgentInput.rejection(request, conversationId);
        return rejected == null ? unavailable(conversationId) : rejected;
    }

    static ShopAgentResponse unavailable(String conversationId) {
        return new ShopAgentResponse(conversationId,
                "智能店铺助手尚未配置语言模型，请先使用 /agent/shop 规则版接口。",
                Collections.emptyList(),
                Collections.singletonList(new ToolTraceItem("agent-engine", "degraded", "LLM engine is not configured")),
                true, "AGENT_NOT_CONFIGURED");
    }
}
