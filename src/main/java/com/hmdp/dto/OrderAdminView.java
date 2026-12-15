package com.hmdp.dto;

import com.hmdp.entity.SeckillOrderIntake;
import lombok.Data;

import java.time.LocalDateTime;

@Data
public class OrderAdminView {
    private final String id;
    private final String userId;
    private final String voucherId;
    private final String state;
    private final Integer retryCount;
    private final Integer consumeFailures;
    private final LocalDateTime nextRetryTime;
    private final String lastError;
    private final Boolean redisReleased;
    private final LocalDateTime createTime;
    private final LocalDateTime updateTime;

    public OrderAdminView(SeckillOrderIntake intake) {
        id = String.valueOf(intake.getId());
        userId = String.valueOf(intake.getUserId());
        voucherId = String.valueOf(intake.getVoucherId());
        state = intake.getState();
        retryCount = intake.getRetryCount();
        consumeFailures = intake.getConsumeFailures();
        nextRetryTime = intake.getNextRetryTime();
        lastError = intake.getLastError();
        redisReleased = intake.getRedisReleased();
        createTime = intake.getCreateTime();
        updateTime = intake.getUpdateTime();
    }
}
