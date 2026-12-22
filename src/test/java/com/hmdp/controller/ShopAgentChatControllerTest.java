package com.hmdp.controller;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdp.agent.shop.agent.NotConfiguredShopAgentEngine;
import com.hmdp.agent.shop.agent.ShopAgentEngine;
import com.hmdp.agent.shop.agent.ShopAgentRequest;
import com.hmdp.agent.shop.agent.ShopAgentResponse;
import com.hmdp.interceptor.LoginInterceptor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ShopAgentChatControllerTest {
    @Test
    void delegatesTheStableChatContractToTheEngine() {
        ShopAgentEngine engine = mock(ShopAgentEngine.class);
        ShopAgentRequest request = new ShopAgentRequest("c-1", "找店");
        ShopAgentResponse expected = new ShopAgentResponse("c-1", "答案", Collections.emptyList(),
                Collections.emptyList(), false, null);
        when(engine.respond(request)).thenReturn(expected);

        assertSame(expected, new ShopAgentChatController(engine).chat(request));
    }

    @Test
    void preservesAllSixResponseKeysWithCityHubNullOmission() throws Exception {
        ObjectMapper mapper = new ObjectMapper().setSerializationInclusion(JsonInclude.Include.NON_NULL);
        ShopAgentEngine engine = request -> new ShopAgentResponse(request.getConversationId(), request.getMessage(),
                Collections.emptyList(), Collections.emptyList(), false, null);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new ShopAgentChatController(engine))
                .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper)).build();
        mvc.perform(post("/agent/shop/chat").contentType(MediaType.APPLICATION_JSON)
                .content("{\"conversationId\":\"c\",\"message\":\"tea\"}"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"conversationId\":\"c\",\"answer\":\"tea\",\"recommendations\":[],"
                        + "\"steps\":[],\"degraded\":false,\"errorCode\":null}", true));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{", "{}", "{\"message\":null}", "{\"message\":42}", "{\"message\":true}",
            "{\"message\":[]}", "{\"message\":{}}",
            "{\"conversationId\":42,\"message\":\"tea\"}",
            "{\"conversationId\":false,\"message\":\"tea\"}"
    })
    void invalidRequestsUseTheChatErrorContract(String body) throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new ShopAgentChatController(new NotConfiguredShopAgentEngine())).build();
        mvc.perform(post("/agent/shop/chat").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.degraded").value(true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"message\":\"tea\"}", "{\"conversationId\":null,\"message\":\"tea\"}"})
    void omittedOrNullConversationIdStartsANewConversation(String body) throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new ShopAgentChatController(new NotConfiguredShopAgentEngine())).build();
        mvc.perform(post("/agent/shop/chat").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conversationId").isNotEmpty())
                .andExpect(jsonPath("$.errorCode").value("AGENT_NOT_CONFIGURED"));
    }

    @Test
    void loginInterceptorBlocksUnauthenticatedChatBeforeItReachesTheEngine() throws Exception {
        ShopAgentEngine engine = mock(ShopAgentEngine.class);
        MockMvcBuilders.standaloneSetup(new ShopAgentChatController(engine))
                .addInterceptors(new LoginInterceptor()).build()
                .perform(post("/agent/shop/chat").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(engine);
    }
}
