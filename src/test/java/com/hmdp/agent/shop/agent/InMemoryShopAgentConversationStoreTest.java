package com.hmdp.agent.shop.agent;

import com.hmdp.agent.shop.api.ShopSearchRequest;
import com.hmdp.agent.shop.api.ShopSummary;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class InMemoryShopAgentConversationStoreTest {
    private final ShopAgentProperties properties = new ShopAgentProperties();
    private final ShopSearchRequest search = new ShopSearchRequest("茶餐厅", 90, 3);
    private final List<ShopSummary> shops = Collections.singletonList(
            new ShopSummary(17L, "星光茶餐厅", "中心街", 80L, 46, "09:00-20:00"));

    @Test
    void isolatesAccountsAndConversationsAndClearsEmptyResults() {
        InMemoryShopAgentConversationStore store = new InMemoryShopAgentConversationStore(properties);
        store.save(1L, "c", search, shops);
        store.save(null, "c", search, shops);
        assertNull(store.load(null, "c"));
        assertNull(store.load(2L, "c"));
        assertNull(store.load(1L, "other"));

        store.save(2L, "c", search, shops);
        store.save(1L, "c", search, Collections.emptyList());
        assertNull(store.load(1L, "c"));
        assertNotNull(store.load(2L, "c"));
    }

    @Test
    void keepsAnImmutableSnapshotOfTheSearchAndResults() {
        InMemoryShopAgentConversationStore store = new InMemoryShopAgentConversationStore(properties);
        List<ShopSummary> source = new ArrayList<>(shops);
        store.save(1L, "c", search, source);
        source.clear();
        InMemoryShopAgentConversationStore.Snapshot snapshot = store.load(1L, "c");
        assertEquals(search, snapshot.getSearch());
        assertEquals(shops, snapshot.getShops());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.getShops().clear());
    }

    @Test
    void evictsLeastRecentlyUsedConversationAtCapacity() {
        properties.setMaxSessions(2);
        InMemoryShopAgentConversationStore store = new InMemoryShopAgentConversationStore(properties);
        store.save(1L, "a", search, shops);
        store.save(1L, "b", search, shops);
        assertNotNull(store.load(1L, "a"));
        store.save(1L, "c", search, shops);
        assertNull(store.load(1L, "b"));
        assertNotNull(store.load(1L, "a"));
        assertNotNull(store.load(1L, "c"));
    }

    @Test
    void readsCannotExtendTheThirtyMinuteLifetimeOfSearchResults() {
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(Instant.EPOCH, Instant.ofEpochSecond(1799), Instant.ofEpochSecond(1800));
        InMemoryShopAgentConversationStore store = new InMemoryShopAgentConversationStore(properties, clock);
        store.save(1L, "c", search, shops);
        assertNotNull(store.load(1L, "c"));
        assertNull(store.load(1L, "c"));
    }
}
