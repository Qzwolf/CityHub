package com.hmdp.agent.shop.agent;

import com.hmdp.agent.shop.api.ShopSummary;
import com.hmdp.agent.shop.api.VoucherOffer;

import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.StringJoiner;

/** The model selects shops. All displayed facts come from the read-only tools. */
final class ShopAgentAnswer {
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private ShopAgentAnswer() {
    }

    static String render(List<ShopSummary> selected, ShopAgentEvidence evidence) {
        StringJoiner answer = new StringJoiner("\n");
        boolean hasVoucher = false;
        int index = 1;
        for (ShopSummary shop : selected) {
            answer.add(index++ + ". " + describe(shop));
            ShopAgentEvidence.Estimate estimate = evidence.getEstimates().get(shop.getId());
            List<VoucherOffer> offers = evidence.getOffers().get(shop.getId());
            if (estimate != null) {
                answer.add(describe(estimate.getVoucher()));
                answer.add(estimate.getPeople() + "人用券后预计合计" + yuan(estimate.getPrice().getEstimatedPrice()) + "。");
                hasVoucher = true;
            } else if (offers != null) {
                if (offers.isEmpty()) {
                    answer.add("暂未查到可用优惠券。");
                } else {
                    answer.add(describe(offers.stream().max(Comparator.comparing(VoucherOffer::getSaving)).get()));
                    hasVoucher = true;
                }
            }
        }
        if (hasVoucher) {
            answer.add("优惠券能否使用以实际核销条件为准。");
        }
        return answer.toString();
    }

    private static String describe(ShopSummary shop) {
        StringJoiner facts = new StringJoiner("，");
        facts.add(shop.getName());
        if (shop.getAddress() != null && !shop.getAddress().trim().isEmpty()) {
            facts.add(shop.getAddress());
        }
        if (shop.getAvgPrice() != null) {
            facts.add("人均" + shop.getAvgPrice() + "元");
        }
        if (shop.getScore() != null) {
            facts.add("评分" + BigDecimal.valueOf(shop.getScore(), 1));
        }
        if (shop.getOpenHours() != null && !shop.getOpenHours().trim().isEmpty()) {
            facts.add("营业时间" + shop.getOpenHours());
        }
        return facts + "。";
    }

    private static String describe(VoucherOffer offer) {
        StringJoiner facts = new StringJoiner("，");
        String title = offer.getTitle();
        facts.add(title == null || title.trim().isEmpty() ? "优惠券" : title);
        facts.add("面额" + yuan(offer.getActualValue()));
        facts.add("售价" + yuan(offer.getPayValue()));
        facts.add("可省" + yuan(offer.getSaving()));
        if (offer.getStock() != null) {
            facts.add("查询时库存" + offer.getStock() + "张");
        }
        if (offer.getBeginTime() != null) {
            facts.add(DATE_TIME.format(offer.getBeginTime()) + "起生效");
        }
        if (offer.getEndTime() != null) {
            facts.add("有效期至" + DATE_TIME.format(offer.getEndTime()));
        }
        return facts + "。";
    }

    private static String yuan(long fen) {
        return BigDecimal.valueOf(fen, 2).toPlainString() + "元";
    }
}
