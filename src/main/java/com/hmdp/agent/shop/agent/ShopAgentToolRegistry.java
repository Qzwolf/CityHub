package com.hmdp.agent.shop.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.hmdp.agent.shop.agent.llm.ShopAgentLlmToolCall;
import com.hmdp.agent.shop.agent.llm.ShopAgentLlmToolDefinition;
import com.hmdp.agent.shop.api.OfferPriceCalculator;
import com.hmdp.agent.shop.api.OfferPriceRequest;
import com.hmdp.agent.shop.api.OfferPriceResult;
import com.hmdp.agent.shop.api.ShopSearchRequest;
import com.hmdp.agent.shop.api.ShopSearchResult;
import com.hmdp.agent.shop.api.ShopSearchTool;
import com.hmdp.agent.shop.api.ShopSummary;
import com.hmdp.agent.shop.api.ToolError;
import com.hmdp.agent.shop.api.VoucherLookupRequest;
import com.hmdp.agent.shop.api.VoucherLookupResult;
import com.hmdp.agent.shop.api.VoucherLookupTool;
import com.hmdp.agent.shop.api.VoucherOffer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;

/** The complete read-only allowlist. Monetary inputs always come from typed tool results. */
@Component
@ConditionalOnProperty(name = "cityhub.shop-agent.engine", havingValue = "llm")
final class ShopAgentToolRegistry {
    static final String SEARCH = "search_shops";
    static final String OFFERS = "list_vouchers";
    static final String PRICE = "calculate_offer_price";
    private static final String INVALID = "TOOL_ARGUMENT_INVALID";
    private static final Pattern UNSAFE_KEYWORD = Pattern.compile("[%_\\\\\\p{Cc}\\p{Cf}]");
    private static final ShopAgentLlmToolDefinition SEARCH_TOOL = definition(SEARCH,
            "按店名关键词搜索。maxAvgPrice 是人均预算上限（整数元），limit 为 1 到 10，默认 3。",
            Collections.singletonList("keyword"), "keyword", "maxAvgPrice", "limit");
    private static final List<ShopAgentLlmToolDefinition> ALL = Collections.unmodifiableList(Arrays.asList(
            SEARCH_TOOL,
            definition(OFFERS, "查询候选门店当前可用的券。", Collections.singletonList("shopId"), "shopId"),
            definition(PRICE, "用本轮查到的券和用户明确给出的人数估算总价，结果单位为分。",
                    Arrays.asList("shopId", "voucherId", "people"), "shopId", "voucherId", "people")));

    private final ShopSearchTool shops;
    private final VoucherLookupTool vouchers;
    private final OfferPriceCalculator calculator;
    private final ShopAgentCalls calls;
    private final int timeoutMs;

    ShopAgentToolRegistry(ShopSearchTool shops, VoucherLookupTool vouchers, OfferPriceCalculator calculator,
                          ShopAgentCalls calls, ShopAgentProperties properties) {
        this.shops = shops;
        this.vouchers = vouchers;
        this.calculator = calculator;
        this.calls = calls;
        this.timeoutMs = Math.max(1, Math.min(60000, properties.getToolTimeoutMs()));
    }

    List<ShopAgentLlmToolDefinition> definitions(boolean offersRequested) {
        return offersRequested ? ALL : Collections.singletonList(SEARCH_TOOL);
    }

    Object execute(ShopAgentLlmToolCall call, ShopAgentEvidence evidence, boolean offersRequested,
                   List<ToolTraceItem> steps) {
        String name = call.getName();
        String args = call.getArgumentsJson();
        try {
            Object result;
            int count;
            if (SEARCH.equals(name)) {
                result = search(args, evidence);
                count = evidence.getShops().size();
            } else if (offersRequested && OFFERS.equals(name)) {
                VoucherLookupResult lookup = lookup(args, evidence);
                result = lookup;
                count = lookup.getVouchers().size();
            } else if (offersRequested && PRICE.equals(name)) {
                result = estimate(args, evidence);
                count = 1;
            } else {
                // Never echo arbitrary model-supplied names or arguments to the client.
                name = "tool-policy";
                throw new ShopAgentFailure("TOOL_REJECTED");
            }
            steps.add(new ToolTraceItem(name, count == 0 ? "empty" : "succeeded", "count=" + count));
            return result;
        } catch (ShopAgentFailure failure) {
            String code = failure.getCode();
            boolean rejected = INVALID.equals(code) || "TOOL_REJECTED".equals(code);
            steps.add(new ToolTraceItem(name, rejected ? "rejected" : "failed", code));
            throw failure;
        }
    }

    private ShopSearchResult search(String source, ShopAgentEvidence evidence) {
        JsonNode args = ShopAgentJson.object(source, INVALID, "keyword", "maxAvgPrice", "limit");
        String keyword = args.path("keyword").textValue();
        if (keyword == null || keyword.trim().isEmpty() || keyword.length() > 100
                || UNSAFE_KEYWORD.matcher(keyword).find()
                || keyword.chars().allMatch(Character::isSpaceChar)) {
            throw new ShopAgentFailure(INVALID);
        }
        Integer budget = args.has("maxAvgPrice") ? integer(args, "maxAvgPrice", 0, Integer.MAX_VALUE) : null;
        int limit = args.has("limit") ? integer(args, "limit", 1, 10) : 3;
        ShopSearchRequest request = new ShopSearchRequest(keyword.trim(), budget, limit);
        ShopSearchResult result = invoke(() -> shops.search(request), "SHOP_SEARCH_FAILED");
        checkError(result.getError());
        if (result.getShops() == null || result.getShops().size() > limit || result.getShops().stream().anyMatch(s ->
                s == null || s.getId() == null || s.getId() <= 0 || s.getName() == null || s.getName().trim().isEmpty()
                        || (s.getAvgPrice() != null && s.getAvgPrice() < 0)
                        || (budget != null && (s.getAvgPrice() == null || s.getAvgPrice() > budget)))) {
            throw new ShopAgentFailure("SHOP_SEARCH_FAILED");
        }
        evidence.replaceSearch(request, result.getShops());
        return result;
    }

    private VoucherLookupResult lookup(String source, ShopAgentEvidence evidence) {
        JsonNode args = ShopAgentJson.object(source, INVALID, "shopId");
        long id = id(args, "shopId");
        if (evidence.shop(id) == null) throw new ShopAgentFailure(INVALID);
        VoucherLookupRequest request = new VoucherLookupRequest(id, null);
        VoucherLookupResult result = invoke(() -> vouchers.list(request), "VOUCHER_LOOKUP_FAILED");
        checkError(result.getError());
        if (result.getVouchers() == null || result.getVouchers().stream().anyMatch(v ->
                v == null || v.getId() == null || v.getId() <= 0 || v.getShopId() == null || v.getShopId() != id
                        || v.getActualValue() == null || v.getActualValue() < 0 || v.getPayValue() == null
                        || v.getPayValue() < 0 || v.getSaving() == null || v.getSaving() < 0)) {
            throw new ShopAgentFailure("VOUCHER_LOOKUP_FAILED");
        }
        evidence.getOffers().put(id, result.getVouchers());
        evidence.getEstimates().remove(id);
        return result;
    }

    private OfferPriceResult estimate(String source, ShopAgentEvidence evidence) {
        JsonNode args = ShopAgentJson.object(source, INVALID, "shopId", "voucherId", "people");
        long shopId = id(args, "shopId");
        long voucherId = id(args, "voucherId");
        int people = integer(args, "people", 1, Integer.MAX_VALUE);
        ShopSummary shop = evidence.shop(shopId);
        if (shop == null || shop.getAvgPrice() == null) throw new ShopAgentFailure(INVALID);
        VoucherOffer offer = evidence.getOffers().getOrDefault(shopId, Collections.emptyList()).stream()
                .filter(v -> v.getId() == voucherId).findFirst().orElseThrow(() -> new ShopAgentFailure(INVALID));
        // The public calculator on this branch takes whole yuan and performs the conversion to fen.
        OfferPriceRequest request = new OfferPriceRequest(shop.getAvgPrice(), people,
                offer.getActualValue(), offer.getPayValue());
        OfferPriceResult result = invoke(() -> calculator.calculate(request), "TOOL_FAILED");
        checkError(result.getError());
        if (result.getEstimatedPrice() == null || result.getEstimatedPrice() < 0) {
            throw new ShopAgentFailure("TOOL_FAILED");
        }
        evidence.getEstimates().put(shopId, new ShopAgentEvidence.Estimate(people, offer, result));
        return result;
    }

    private <T> T invoke(Callable<T> task, String failure) {
        T result = calls.run(task, timeoutMs, "TOOL_TIMEOUT", failure);
        if (result == null) throw new ShopAgentFailure(failure);
        return result;
    }

    private static void checkError(ToolError error) {
        if (error == null) return;
        String code = error.getCode();
        if (Arrays.asList("SHOP_SEARCH_FAILED", "VOUCHER_LOOKUP_FAILED", "PRICE_OVERFLOW", "INVALID_REQUEST")
                .contains(code)) {
            throw new ShopAgentFailure(code);
        }
        throw new ShopAgentFailure("TOOL_FAILED");
    }

    private static int integer(JsonNode args, String key, int min, int max) {
        return (int) ShopAgentJson.number(args.path(key), min, max, INVALID);
    }

    private static long id(JsonNode args, String key) {
        return ShopAgentJson.number(args.path(key), 1, Long.MAX_VALUE, INVALID);
    }

    private static ShopAgentLlmToolDefinition definition(String name, String description,
                                                        List<String> required, String... fields) {
        Map<String, Object> properties = new LinkedHashMap<>();
        for (String field : fields) {
            properties.put(field, Collections.singletonMap("type", field.equals("keyword") ? "string" : "integer"));
        }
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", required);
        schema.put("additionalProperties", false);
        return new ShopAgentLlmToolDefinition(name, description, schema);
    }
}
