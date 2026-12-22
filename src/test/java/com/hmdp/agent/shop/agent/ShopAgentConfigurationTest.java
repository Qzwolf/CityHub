package com.hmdp.agent.shop.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdp.agent.shop.agent.llm.ShopAgentLlmClient;
import com.hmdp.agent.shop.api.OfferPriceCalculator;
import com.hmdp.agent.shop.api.ShopSearchTool;
import com.hmdp.agent.shop.api.VoucherLookupTool;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.ComponentScan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class ShopAgentConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(AgentConfiguration.class)
            .withBean(ObjectMapper.class, () -> new ObjectMapper().findAndRegisterModules())
            .withBean(ShopSearchTool.class, () -> mock(ShopSearchTool.class))
            .withBean(VoucherLookupTool.class, () -> mock(VoucherLookupTool.class))
            .withBean(OfferPriceCalculator.class, () -> mock(OfferPriceCalculator.class));

    @Test
    void defaultAndExplicitFallbackRegisterOnlyTheFallbackEngine() {
        assertFallback(runner);
        assertFallback(runner.withPropertyValues("cityhub.shop-agent.engine=fallback"));
    }

    private void assertFallback(ApplicationContextRunner contextRunner) {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(ShopAgentEngine.class)
                    .hasSingleBean(NotConfiguredShopAgentEngine.class)
                    .doesNotHaveBean(ShopAgentLlmClient.class);
        });
    }

    @Test
    void llmWithoutCredentialsStartsAndReturnsAnExplicitDegradedResponse() {
        runner.withPropertyValues("cityhub.shop-agent.engine=llm", "cityhub.shop-agent.llm.api-key=")
                .run(context -> {
                    assertThat(context).hasSingleBean(ShopAgentEngine.class).hasSingleBean(LlmShopAgentEngine.class);
                    assertThat(context.getBean(ShopAgentLlmClient.class).isConfigured()).isFalse();
                    ShopAgentResponse response = context.getBean(ShopAgentEngine.class)
                            .respond(new ShopAgentRequest("demo", "找茶餐厅"));
                    assertThat(response.isDegraded()).isTrue();
                    assertThat(response.getErrorCode()).isEqualTo("AGENT_NOT_CONFIGURED");
                });
    }

    @Test
    void llmRegistersOneEngineAndBindsTimeoutsAndLimits() {
        runner.withPropertyValues("cityhub.shop-agent.engine=llm",
                        "cityhub.shop-agent.llm.api-key=test-only",
                        "cityhub.shop-agent.llm.timeout-ms=1234",
                        "cityhub.shop-agent.max-tool-calls=3",
                        "cityhub.shop-agent.tool-timeout-ms=432",
                        "cityhub.shop-agent.max-sessions=23")
                .run(context -> {
                    assertThat(context).hasSingleBean(ShopAgentEngine.class).hasSingleBean(LlmShopAgentEngine.class)
                            .doesNotHaveBean(NotConfiguredShopAgentEngine.class);
                    assertThat(context.getBean(ShopAgentLlmClient.class).isConfigured()).isTrue();
                    ShopAgentProperties properties = context.getBean(ShopAgentProperties.class);
                    assertThat(properties.getLlm().getTimeoutMs()).isEqualTo(1234);
                    assertThat(properties.getMaxToolCalls()).isEqualTo(3);
                    assertThat(properties.getToolTimeoutMs()).isEqualTo(432);
                    assertThat(properties.getMaxSessions()).isEqualTo(23);
                });
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties
    @ComponentScan(basePackageClasses = ShopAgentEngine.class,
            excludeFilters = @ComponentScan.Filter(TestConfiguration.class))
    static class AgentConfiguration {
    }
}
