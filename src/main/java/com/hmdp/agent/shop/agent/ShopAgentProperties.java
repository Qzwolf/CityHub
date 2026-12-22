package com.hmdp.agent.shop.agent;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Getter
@Setter
@Component
@ConditionalOnProperty(name = "cityhub.shop-agent.engine", havingValue = "llm")
@ConfigurationProperties(prefix = "cityhub.shop-agent")
class ShopAgentProperties {
    private int maxSessions = 500;
    private int maxToolCalls = 4;
    private int toolTimeoutMs = 2000;
    private final Llm llm = new Llm();

    @Getter
    @Setter
    static class Llm {
        private int timeoutMs = 5000;
    }
}
