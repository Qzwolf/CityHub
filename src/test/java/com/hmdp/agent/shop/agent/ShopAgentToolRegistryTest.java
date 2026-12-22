package com.hmdp.agent.shop.agent;

import com.hmdp.agent.shop.agent.llm.ShopAgentLlmToolCall;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;

import static com.hmdp.agent.shop.agent.ShopAgentToolRegistry.*;
import static java.util.Collections.singletonList;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ShopAgentToolRegistryTest {
    private static final String SEARCH_ARGS = "{\"keyword\":\" 茶餐厅 \",\"maxAvgPrice\":100}";
    private static final String LOOKUP_ARGS = "{\"shopId\":701}";
    private static final String PRICE_ARGS = "{\"shopId\":701,\"voucherId\":901,\"people\":2}";
    private final ShopSearchTool shops = mock(ShopSearchTool.class);
    private final VoucherLookupTool vouchers = mock(VoucherLookupTool.class);
    private final OfferPriceCalculator calculator = mock(OfferPriceCalculator.class);
    private final ShopAgentCalls calls = new ShopAgentCalls();
    private final ShopAgentToolRegistry registry = new ShopAgentToolRegistry(
            shops, vouchers, calculator, calls, new ShopAgentProperties());
    private final List<ToolTraceItem> steps = new ArrayList<>();
    private final ShopAgentEvidence evidence = new ShopAgentEvidence(null);

    @AfterEach
    void close() {
        calls.close();
    }

    @Test
    void searchAndLookupSupplyAllPriceFieldsWithThePublicToolsUnits() {
        search();
        verify(shops).search(new ShopSearchRequest("茶餐厅", 100, 3));
        lookup();
        verify(vouchers).list(new VoucherLookupRequest(701L, null));
        OfferPriceResult result = new OfferPriceResult(16000L, 250L, 15750L, null);
        when(calculator.calculate(new OfferPriceRequest(80L, 2, 5000L, 4750L))).thenReturn(result);
        assertEquals(result, execute(PRICE, PRICE_ARGS));
        assertEquals(result, evidence.getEstimates().get(701L).getPrice());
        assertEquals(3, steps.size());
        assertTrue(steps.stream().allMatch(step -> "succeeded".equals(step.getStatus())));
        lookup();
        assertTrue(evidence.getEstimates().isEmpty());
        search();
        assertTrue(evidence.getOffers().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "[]", "{}", "{bad", "{\"keyword\":42}", "{\"keyword\":\" \"}",
            "{\"keyword\":\"　\"}", "{\"keyword\":\"%\"}", "{\"keyword\":\"a_b\"}", "{\"keyword\":\"a\\\\b\"}",
            "{\"keyword\":\"a\",\"limit\":11}", "{\"keyword\":\"a\",\"limit\":0}", "{\"keyword\":\"a\",\"limit\":null}",
            "{\"keyword\":\"a\",\"limit\":2.0}", "{\"keyword\":\"a\",\"limit\":\"3\"}",
            "{\"keyword\":\"a\",\"maxAvgPrice\":-1}", "{\"keyword\":\"a\",\"maxAvgPrice\":2147483648}",
            "{\"keyword\":\"a\",\"userId\":5}", "{\"keyword\":\"a\",\"keyword\":\"b\"}", "{\"keyword\":\"a\"} {}"})
    void rejectsMalformedOrAmbiguousSearchBeforeCallingTools(String args) {
        assertRejected(SEARCH, args);
        verifyNoInteractions(shops, vouchers, calculator);
    }

    @Test
    void rejectsOversizeAndMissingArguments() {
        assertRejected(SEARCH, null);
        assertRejected(SEARCH, "{\"keyword\":\"" + new String(new char[1024]).replace('\0', 'a') + "\"}");
        verifyNoInteractions(shops);
    }

    @Test
    void restrictsToolNamesAndOfferLookupsIndependentlyOfWhatTheModelSees() {
        assertEquals(1, registry.definitions(false).size());
        assertEquals(3, registry.definitions(true).size());
        search();
        for (String name : new String[]{"claim_private", OFFERS, PRICE}) {
            ShopAgentFailure failure = assertThrows(ShopAgentFailure.class, () ->
                    registry.execute(new ShopAgentLlmToolCall("c", name, LOOKUP_ARGS), evidence, false, steps));
            assertEquals("TOOL_REJECTED", failure.getCode());
        }
        assertFalse(steps.toString().contains("private"));
        verifyNoInteractions(vouchers, calculator);
    }

    @Test
    void requiresActualShopAndFreshVoucherAndNeverAcceptsMonetaryFields() {
        assertRejected(OFFERS, LOOKUP_ARGS);
        search();
        assertRejected(OFFERS, "{\"shopId\":702}");
        assertRejected(OFFERS, "{\"shopId\":701,\"asOf\":\"2026-01-01\"}");
        assertRejected(OFFERS, "{\"shopId\":18446744073709552317}");
        assertRejected(PRICE, PRICE_ARGS);
        verifyNoInteractions(vouchers);
        lookup();
        assertRejected(PRICE, PRICE_ARGS.replace("901", "902"));
        assertRejected(PRICE, PRICE_ARGS.replace("701", "702"));
        assertRejected(PRICE, PRICE_ARGS.replace(":2", ":0"));
        assertRejected(PRICE, PRICE_ARGS.replace("}", ",\"payValue\":0}"));
        verifyNoInteractions(calculator);
    }

    @Test
    void rejectsMismatchedToolData() {
        search();
        when(vouchers.list(any())).thenReturn(new VoucherLookupResult(singletonList(offer(702L)), null));
        assertEquals("VOUCHER_LOOKUP_FAILED", assertThrows(ShopAgentFailure.class,
                () -> execute(OFFERS, LOOKUP_ARGS)).getCode());
        assertTrue(evidence.getOffers().isEmpty());
    }

    @Test
    void passesThroughKnownCodesOnlyAndSuppressesBackendDetails() {
        when(shops.search(any())).thenReturn(new ShopSearchResult(null, new ToolError("private", "secret")))
                .thenThrow(new IllegalStateException("secret"));
        assertEquals("TOOL_FAILED", assertThrows(ShopAgentFailure.class, () -> execute(SEARCH, SEARCH_ARGS)).getCode());
        assertEquals("SHOP_SEARCH_FAILED", assertThrows(ShopAgentFailure.class,
                () -> execute(SEARCH, SEARCH_ARGS)).getCode());
        reset(shops);
        search();
        lookup();
        when(calculator.calculate(any())).thenReturn(new OfferPriceResult(null, null, null,
                new ToolError("PRICE_OVERFLOW", "secret")));
        assertEquals("PRICE_OVERFLOW", assertThrows(ShopAgentFailure.class, () -> execute(PRICE, PRICE_ARGS)).getCode());
        assertFalse(steps.toString().contains("private"));
        assertFalse(steps.toString().contains("secret"));
    }

    private void search() {
        ShopSummary shop = new ShopSummary(701L, "湖畔茶餐厅", null, 80L, 45, null);
        when(shops.search(any())).thenReturn(new ShopSearchResult(singletonList(shop), null));
        execute(SEARCH, SEARCH_ARGS);
    }

    private void lookup() {
        when(vouchers.list(any())).thenReturn(new VoucherLookupResult(singletonList(offer(701L)), null));
        execute(OFFERS, LOOKUP_ARGS);
    }

    private VoucherOffer offer(long shopId) {
        return new VoucherOffer(901L, shopId, "下午茶", null, null, 4750L, 5000L, 0, null, null, null, 250L);
    }

    private Object execute(String name, String args) {
        return registry.execute(new ShopAgentLlmToolCall("c", name, args), evidence, true, steps);
    }

    private void assertRejected(String tool, String args) {
        assertEquals("TOOL_ARGUMENT_INVALID", assertThrows(ShopAgentFailure.class, () -> execute(tool, args)).getCode());
        assertEquals("rejected", steps.get(steps.size() - 1).getStatus());
    }
}
