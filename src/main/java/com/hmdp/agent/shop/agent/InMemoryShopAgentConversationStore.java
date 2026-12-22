package com.hmdp.agent.shop.agent;

import com.hmdp.agent.shop.api.ShopSearchRequest;
import com.hmdp.agent.shop.api.ShopSummary;
import lombok.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Keep only the last search and ordered results, never chat history or voucher availability. */
@Component
@ConditionalOnProperty(name = "cityhub.shop-agent.engine", havingValue = "llm")
class InMemoryShopAgentConversationStore {
    private static final Duration TTL = Duration.ofMinutes(30);
    private final Map<SessionKey, Session> sessions = new LinkedHashMap<>(16, 0.75f, true);
    private final int capacity;
    private final Clock clock;

    @Autowired
    InMemoryShopAgentConversationStore(ShopAgentProperties properties) {
        this(properties, Clock.systemUTC());
    }

    InMemoryShopAgentConversationStore(ShopAgentProperties properties, Clock clock) {
        this.capacity = Math.max(0, properties.getMaxSessions());
        this.clock = clock;
    }

    synchronized Snapshot load(Long ownerId, String conversationId) {
        if (ownerId == null) return null;
        SessionKey key = new SessionKey(ownerId, conversationId);
        Session session = sessions.get(key);
        if (session == null) return null;
        if (!clock.instant().isBefore(session.expiresAt)) {
            sessions.remove(key);
            return null;
        }
        return session.snapshot;
    }

    synchronized void save(Long ownerId, String conversationId, ShopSearchRequest search, List<ShopSummary> shops) {
        if (ownerId == null || capacity == 0) return;
        SessionKey key = new SessionKey(ownerId, conversationId);
        if (shops.isEmpty()) {
            sessions.remove(key);
            return;
        }
        Instant now = clock.instant();
        sessions.values().removeIf(session -> !now.isBefore(session.expiresAt));
        sessions.put(key, new Session(new Snapshot(search, shops), now.plus(TTL)));
        if (sessions.size() > capacity) {
            sessions.remove(sessions.keySet().iterator().next());
        }
    }

    @Value
    private static class SessionKey {
        Long ownerId;
        String conversationId;
    }

    @Value
    private static class Session {
        Snapshot snapshot;
        Instant expiresAt;
    }

    @Value
    static class Snapshot {
        ShopSearchRequest search;
        List<ShopSummary> shops;

        Snapshot(ShopSearchRequest search, List<ShopSummary> shops) {
            this.search = search;
            this.shops = Collections.unmodifiableList(new ArrayList<>(shops));
        }
    }
}
