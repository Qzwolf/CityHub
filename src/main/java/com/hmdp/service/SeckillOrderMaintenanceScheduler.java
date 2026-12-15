package com.hmdp.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 本地单实例补偿任务。多实例部署时各节点可同时扫描：
 * 补建受理记录有主键约束，MQ 重复发布由消费幂等吸收，Redis 回补由 Lua 标记去重。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SeckillOrderMaintenanceScheduler {
    private final SeckillOrderReliabilityService reliabilityService;

    @Scheduled(initialDelayString = "${cityhub.order.maintenance-initial-delay-ms:5000}",
            fixedDelayString = "${cityhub.order.maintenance-interval-ms:3000}")
    public void reconcile() {
        try {
            int recovered = reliabilityService.recoverUnpersistedReservations();
            reliabilityService.retryDuePublications();
            reliabilityService.retryPendingReleases();
            if (recovered > 0) {
                log.info("订单对账已恢复 {} 条未持久化预留", recovered);
            }
        } catch (RuntimeException e) {
            log.error("订单对账任务执行失败，下个周期继续", e);
        }
    }
}
