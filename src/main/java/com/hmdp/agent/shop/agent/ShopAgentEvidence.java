package com.hmdp.agent.shop.agent;

import com.hmdp.agent.shop.api.OfferPriceResult;
import com.hmdp.agent.shop.api.ShopSearchRequest;
import com.hmdp.agent.shop.api.ShopSummary;
import com.hmdp.agent.shop.api.VoucherOffer;
import lombok.Getter;
import lombok.Value;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Request-local evidence. Only ordered shops and search criteria can cross turns. */
@Getter
final class ShopAgentEvidence {
    private ShopSearchRequest search;
    private List<ShopSummary> shops = Collections.emptyList();
    private final Map<Long, List<VoucherOffer>> offers = new HashMap<>();
    private final Map<Long, Estimate> estimates = new HashMap<>();

    ShopAgentEvidence(InMemoryShopAgentConversationStore.Snapshot previous) {
        if (previous != null) {
            replaceSearch(previous.getSearch(), previous.getShops());
        }
    }

    void replaceSearch(ShopSearchRequest request, List<ShopSummary> results) {
        search = request;
        shops = results;
        offers.clear();
        estimates.clear();
    }

    ShopSummary shop(long id) {
        return shops.stream().filter(s -> s.getId() == id).findFirst().orElse(null);
    }

    @Value
    static class Estimate {
        int people;
        VoucherOffer voucher;
        OfferPriceResult price;
    }
}
