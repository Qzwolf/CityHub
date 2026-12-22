package com.hmdp.agent.shop.agent;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.SocketTimeoutException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShopAgentCallsTest {
    private final ShopAgentCalls calls = new ShopAgentCalls();

    @AfterEach
    void close() {
        calls.close();
    }

    @Test
    void returnsResultsAndTranslatesTaskFailures() {
        assertEquals("result", calls.run(() -> "result", 2000, "TIMEOUT", "FAILED"));
        ShopAgentFailure error = assertThrows(ShopAgentFailure.class, () ->
                calls.run(() -> { throw new IllegalStateException("private details"); }, 2000, "TIMEOUT", "FAILED"));
        assertEquals("FAILED", error.getCode());
    }

    @Test
    void enforcesDeadlineEvenWhenTheTaskHasNoTimeout() {
        CountDownLatch blocked = new CountDownLatch(1);
        ShopAgentFailure error = assertThrows(ShopAgentFailure.class, () ->
                calls.run(() -> { blocked.await(); return null; }, 50, "TIMEOUT", "FAILED"));
        assertEquals("TIMEOUT", error.getCode());
    }

    @Test
    void recognizesTimeoutsInsideProviderExceptions() {
        for (Exception timeout : new Exception[]{new SocketTimeoutException(), new TimeoutException()}) {
            ShopAgentFailure error = assertThrows(ShopAgentFailure.class, () ->
                    calls.run(() -> { throw new RuntimeException(timeout); }, 2000, "TIMEOUT", "FAILED"));
            assertEquals("TIMEOUT", error.getCode());
        }
    }

    @Test
    void preservesCallerInterruptStatus() {
        CountDownLatch blocked = new CountDownLatch(1);
        Thread.currentThread().interrupt();
        try {
            ShopAgentFailure error = assertThrows(ShopAgentFailure.class, () ->
                    calls.run(() -> { blocked.await(); return null; }, 2000, "TIMEOUT", "FAILED"));
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals("FAILED", error.getCode());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void translatesRejectionAfterShutdown() {
        calls.close();
        ShopAgentFailure error = assertThrows(ShopAgentFailure.class, () ->
                calls.run(() -> "unused", 2000, "TIMEOUT", "FAILED"));
        assertEquals("FAILED", error.getCode());
    }
}
