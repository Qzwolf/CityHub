package com.hmdp.agent.shop.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdp.agent.shop.agent.llm.ShopAgentLlmClient;
import com.hmdp.agent.shop.agent.llm.ShopAgentLlmMessage;
import com.hmdp.agent.shop.agent.llm.ShopAgentLlmToolCall;
import com.hmdp.agent.shop.agent.llm.ShopAgentLlmToolDefinition;
import com.hmdp.agent.shop.agent.llm.ShopAgentLlmTurn;
import com.hmdp.agent.shop.api.ShopSummary;
import com.hmdp.dto.UserDTO;
import com.hmdp.utils.UserHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "cityhub.shop-agent.engine", havingValue = "llm")
class LlmShopAgentEngine implements ShopAgentEngine {
    private static final String UNVERIFIED = "UNVERIFIED_RESPONSE";
    private final ShopAgentLlmClient client;
    private final ShopAgentToolRegistry registry;
    private final ShopAgentCalls calls;
    private final InMemoryShopAgentConversationStore conversations;
    private final ShopAgentProperties properties;
    private final ObjectMapper mapper;

    @Override
    public ShopAgentResponse respond(ShopAgentRequest request) {
        String id = ShopAgentInput.conversationId(request);
        ShopAgentResponse rejection = ShopAgentInput.rejection(request, id);
        if (rejection != null) return rejection;
        if (!client.isConfigured()) return NotConfiguredShopAgentEngine.unavailable(id);

        // Authentication is request-thread local. Neither account nor conversation IDs go to the model.
        UserDTO user = UserHolder.getUser();
        Long owner = user == null ? null : user.getId();
        InMemoryShopAgentConversationStore.Snapshot previous = conversations.load(owner, id);
        ShopAgentEvidence evidence = new ShopAgentEvidence(previous);
        List<ToolTraceItem> steps = new ArrayList<>();
        try {
            List<ShopSummary> selected = run(request.getMessage(), previous, evidence, steps);
            verifyFollowUp(request.getMessage(), previous, evidence, selected);
            String answer = ShopAgentAnswer.render(selected, evidence);
            conversations.save(owner, id, evidence.getSearch(), selected);
            steps.add(new ToolTraceItem("agent-engine", "complete", "verified"));
            return new ShopAgentResponse(id, answer, selected, steps, false, null);
        } catch (ShopAgentFailure failure) {
            String code = failure.getCode();
            if ("NO_RESULTS".equals(code)) {
                conversations.save(owner, id, evidence.getSearch(), Collections.emptyList());
            }
            steps.add(new ToolTraceItem("agent-engine", "degraded", code));
            return new ShopAgentResponse(id, explanation(code), Collections.emptyList(), steps, true, code);
        }
    }

    private List<ShopSummary> run(String message, InMemoryShopAgentConversationStore.Snapshot previous,
                                  ShopAgentEvidence evidence, List<ToolTraceItem> steps) {
        int limit = Math.max(1, Math.min(8, properties.getMaxToolCalls()));
        int timeout = Math.max(1, Math.min(60000, properties.getLlm().getTimeoutMs()));
        boolean offersRequested = ShopAgentInput.wantsOffers(message);
        List<ShopAgentLlmToolDefinition> definitions = registry.definitions(offersRequested);
        List<ShopAgentLlmMessage> history = new ArrayList<>();
        history.add(ShopAgentLlmMessage.text("system", ShopAgentPrompt.system(limit)));
        if (previous != null) {
            history.add(ShopAgentLlmMessage.text("user", json(previous)));
            steps.add(new ToolTraceItem("conversation", "loaded", "count=" + previous.getShops().size()));
        }
        history.add(ShopAgentLlmMessage.text("user", message));
        Set<String> usedIds = new HashSet<>();
        // Each non-final turn consumes at least one call. Allow a final answer after the last call.
        for (int turn = 0; turn <= limit; turn++) {
            List<ShopAgentLlmMessage> input = Collections.unmodifiableList(new ArrayList<>(history));
            ShopAgentLlmTurn reply = calls.run(() -> client.complete(input, definitions), timeout,
                    "MODEL_TIMEOUT", "MODEL_UNAVAILABLE");
            if (reply == null || reply.getToolCalls() == null) throw new ShopAgentFailure("MODEL_UNAVAILABLE");
            List<ShopAgentLlmToolCall> batch = reply.getToolCalls();
            if (batch.isEmpty()) return select(reply.getContent(), evidence, offersRequested);
            if (batch.size() > limit - usedIds.size()) throw new ShopAgentFailure("TOOL_LIMIT");
            for (ShopAgentLlmToolCall call : batch) {
                if (call == null || call.getId() == null || call.getId().trim().isEmpty()
                        || call.getId().length() > 128 || !usedIds.add(call.getId())) {
                    throw new ShopAgentFailure("TOOL_ARGUMENT_INVALID");
                }
            }
            history.add(ShopAgentLlmMessage.assistantToolCalls(batch));
            for (ShopAgentLlmToolCall call : batch) {
                Object result = registry.execute(call, evidence, offersRequested, steps);
                if (evidence.getShops().isEmpty()) throw new ShopAgentFailure("NO_RESULTS");
                history.add(ShopAgentLlmMessage.toolResult(call.getId(), call.getName(), json(result)));
            }
        }
        throw new ShopAgentFailure("TOOL_LIMIT");
    }

    private List<ShopSummary> select(String content, ShopAgentEvidence evidence, boolean offersRequested) {
        JsonNode answer = ShopAgentJson.object(content, UNVERIFIED, "action", "shopIds");
        if (answer.size() != 1) throw new ShopAgentFailure(UNVERIFIED);
        String action = answer.path("action").textValue();
        if ("clarify".equals(action)) throw new ShopAgentFailure("NEEDS_CLARIFICATION");
        if ("unrelated".equals(action)) throw new ShopAgentFailure("OUT_OF_SCOPE");
        JsonNode ids = answer.path("shopIds");
        if (!ids.isArray() || ids.size() == 0 || ids.size() > evidence.getShops().size()) {
            throw new ShopAgentFailure(UNVERIFIED);
        }
        List<ShopSummary> selected = new ArrayList<>();
        for (JsonNode value : ids) {
            long id = ShopAgentJson.number(value, 1, Long.MAX_VALUE, UNVERIFIED);
            ShopSummary shop = evidence.shop(id);
            if (shop == null || selected.contains(shop) || (offersRequested && !evidence.getOffers().containsKey(id))) {
                throw new ShopAgentFailure(UNVERIFIED);
            }
            selected.add(shop);
        }
        return selected;
    }

    private void verifyFollowUp(String message, InMemoryShopAgentConversationStore.Snapshot previous,
                                ShopAgentEvidence evidence, List<ShopSummary> selected) {
        if (ShopAgentInput.wantsEstimate(message)) {
            for (ShopSummary shop : selected) {
                if (!evidence.getEstimates().containsKey(shop.getId())) throw new ShopAgentFailure(UNVERIFIED);
            }
        }
        boolean cheaper = message.contains("再便宜") || message.trim().startsWith("便宜一点")
                || message.contains("比第一家便宜") || message.contains("第一家便宜一点");
        boolean first = message.trim().startsWith("第一家");
        if (!cheaper && !first) return;
        if (previous == null) throw new ShopAgentFailure("NEEDS_CLARIFICATION");
        ShopSummary reference = previous.getShops().get(0);
        if (cheaper) {
            Long ceiling = reference.getAvgPrice();
            if (ceiling == null && previous.getSearch().getMaxAvgPrice() != null) {
                ceiling = previous.getSearch().getMaxAvgPrice().longValue();
            }
            if (ceiling == null) throw new ShopAgentFailure("NEEDS_CLARIFICATION");
            Integer budget = evidence.getSearch().getMaxAvgPrice();
            if (!previous.getSearch().getKeyword().equals(evidence.getSearch().getKeyword())
                    || budget == null || budget >= ceiling) {
                throw new ShopAgentFailure(UNVERIFIED);
            }
        } else if (!selected.get(0).getId().equals(reference.getId())) {
            throw new ShopAgentFailure(UNVERIFIED);
        }
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new ShopAgentFailure(UNVERIFIED);
        }
    }

    private String explanation(String code) {
        switch (code) {
            case "NEEDS_CLARIFICATION": return "请补充门店名称、预算或用餐人数。追问时请沿用之前的会话。";
            case "OUT_OF_SCOPE": return "我只能查询门店、公开优惠券和估算券后价格。";
            case "NO_RESULTS": return "没有找到符合条件的门店，请缩短店名或放宽预算。";
            case "MODEL_TIMEOUT": return "模型响应超时，请重试或使用 /agent/shop 规则版接口。";
            case "MODEL_UNAVAILABLE": return "模型暂时不可用，请稍后重试或使用 /agent/shop 规则版接口。";
            case "TOOL_TIMEOUT": return "查询超时，暂时无法确认结果，请稍后重试。";
            case "TOOL_LIMIT": return "本次查询步骤过多，请减少候选门店或缩小查询范围。";
            case "TOOL_REJECTED": return "无法执行该操作，只支持查询公开门店、优惠券和估算价格。";
            case "INVALID_REQUEST":
            case "TOOL_ARGUMENT_INVALID": return "查询条件无法确认，请核对门店、预算或人数后重试。";
            case "SHOP_SEARCH_FAILED": return "门店查询暂时不可用，请稍后重试。";
            case "VOUCHER_LOOKUP_FAILED": return "暂时无法确认可用优惠券，请稍后重试。";
            case "PRICE_OVERFLOW": return "金额超出可计算范围，请核对人数或选择其他门店。";
            case "TOOL_FAILED": return "查询暂时不可用，请稍后重试。";
            default: return "暂时无法根据查询结果确认答案，请补充条件或稍后重试。";
        }
    }
}
