package com.hmdp.agent.shop.agent;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import javax.annotation.PreDestroy;
import java.net.SocketTimeoutException;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Bounds blocking model and tool calls even when a dependency ignores cancellation. */
@Component
@ConditionalOnProperty(name = "cityhub.shop-agent.engine", havingValue = "llm")
class ShopAgentCalls implements AutoCloseable {
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(
            0, 8, 30, TimeUnit.SECONDS, new SynchronousQueue<>(), task -> {
                Thread thread = new Thread(task, "shop-agent-call");
                thread.setDaemon(true);
                return thread;
            });

    <T> T run(Callable<T> task, int timeoutMs, String timeoutCode, String failedCode) {
        Future<T> future;
        try {
            future = workers.submit(task);
        } catch (RejectedExecutionException ex) {
            throw new ShopAgentFailure(failedCode);
        }
        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            future.cancel(true);
            throw new ShopAgentFailure(timeoutCode);
        } catch (InterruptedException ex) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new ShopAgentFailure(failedCode);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            for (int depth = 0; cause != null && depth < 16; depth++, cause = cause.getCause()) {
                if (cause instanceof SocketTimeoutException || cause instanceof TimeoutException) {
                    throw new ShopAgentFailure(timeoutCode);
                }
            }
            throw new ShopAgentFailure(failedCode);
        }
    }

    @Override
    @PreDestroy
    public void close() {
        workers.shutdownNow();
    }
}
