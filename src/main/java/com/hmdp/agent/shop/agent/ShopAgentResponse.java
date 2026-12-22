package com.hmdp.agent.shop.agent;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.hmdp.agent.shop.api.ShopSummary;
import lombok.Value;

import java.util.List;

@Value
public class ShopAgentResponse {
    String conversationId;
    String answer;
    List<ShopSummary> recommendations;
    List<ToolTraceItem> steps;
    boolean degraded;
    @JsonInclude(JsonInclude.Include.ALWAYS)
    String errorCode;
}
