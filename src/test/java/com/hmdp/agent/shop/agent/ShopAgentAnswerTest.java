package com.hmdp.agent.shop.agent;

import com.hmdp.agent.shop.api.OfferPriceResult;
import com.hmdp.agent.shop.api.ShopSummary;
import com.hmdp.agent.shop.api.VoucherOffer;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShopAgentAnswerTest {
    private final ShopAgentEvidence evidence = new ShopAgentEvidence(null);
    private final ShopSummary cafe = new ShopSummary(7L, "湖畔茶餐厅", "西街8号", 80L, 45, "09:00-20:00");
    private final ShopSummary bakery = new ShopSummary(8L, "朝阳面包店", null, null, null, null);
    private final VoucherOffer plain = new VoucherOffer(31L, 7L, "下午茶券", null, null, 8999L,
            10000L, 0, null, null, null, 1001L);
    private final VoucherOffer timed = new VoucherOffer(32L, 7L, "早鸟券", null, null, 7550L,
            10000L, 1, 9, LocalDateTime.of(2026, 12, 1, 8, 0),
            LocalDateTime.of(2026, 12, 31, 17, 59, 59), 2450L);

    @Test
    void preservesSelectedOrderAndOmitsUnavailableDetailsAndUnqueriedOffers() {
        assertEquals("1. 朝阳面包店。\n2. 湖畔茶餐厅，西街8号，人均80元，评分4.5，营业时间09:00-20:00。",
                ShopAgentAnswer.render(Arrays.asList(bakery, cafe), evidence));
    }

    @Test
    void distinguishesEmptyVoucherResultsFromNoLookupAndIgnoresOtherShops() {
        evidence.getOffers().put(7L, Collections.singletonList(plain));
        evidence.getOffers().put(8L, Collections.emptyList());
        assertEquals("1. 朝阳面包店。\n暂未查到可用优惠券。",
                ShopAgentAnswer.render(Collections.singletonList(bakery), evidence));
    }

    @Test
    void displaysOneHighestSavingVoucherWithExactAmountsAndTimeWindow() {
        evidence.getOffers().put(7L, Arrays.asList(plain, timed));
        String answer = ShopAgentAnswer.render(Collections.singletonList(cafe), evidence);
        assertTrue(answer.contains("早鸟券，面额100.00元，售价75.50元，可省24.50元"));
        assertTrue(answer.contains("查询时库存9张"));
        assertTrue(answer.contains("2026-12-01 08:00:00起生效"));
        assertTrue(answer.contains("有效期至2026-12-31 17:59:59"));
        assertTrue(answer.contains("以实际核销条件为准"));
        assertFalse(answer.contains("下午茶券"));
        assertFalse(answer.contains("预计合计"));
    }

    @Test
    void showsTheVoucherUsedForTheEstimateAndTheCalculatorTotal() {
        evidence.getOffers().put(7L, Arrays.asList(plain, timed));
        evidence.getEstimates().put(7L, new ShopAgentEvidence.Estimate(2, plain,
                new OfferPriceResult(16000L, 1001L, 14999L, null)));
        String answer = ShopAgentAnswer.render(Collections.singletonList(cafe), evidence);
        assertTrue(answer.contains("下午茶券，面额100.00元，售价89.99元，可省10.01元"));
        assertTrue(answer.contains("2人用券后预计合计149.99元"));
        assertFalse(answer.contains("早鸟券"));
        assertFalse(answer.contains("库存"));
        assertFalse(answer.contains("有效期"));
    }
}
