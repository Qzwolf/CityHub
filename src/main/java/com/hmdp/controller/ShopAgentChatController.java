package com.hmdp.controller;

import com.hmdp.agent.shop.agent.ShopAgentEngine;
import com.hmdp.agent.shop.agent.ShopAgentRequest;
import com.hmdp.agent.shop.agent.ShopAgentResponse;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ShopAgentChatController {
    private final ShopAgentEngine engine;

    public ShopAgentChatController(ShopAgentEngine engine) {
        this.engine = engine;
    }

    @PostMapping("/agent/shop/chat")
    public ShopAgentResponse chat(@RequestBody(required = false) ShopAgentRequest request) {
        return engine.respond(request);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ShopAgentResponse invalidBody() {
        return engine.respond(null);
    }
}
