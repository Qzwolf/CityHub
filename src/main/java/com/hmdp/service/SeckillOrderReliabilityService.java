package com.hmdp.service;

import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.hmdp.entity.SeckillOrderIntake;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.mapper.SeckillOrderIntakeMapper;
import com.hmdp.utils.OrderIntakeState;
import com.hmdp.utils.RedisConstants;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 负责 Redis 预留、MySQL 受理记录、RocketMQ 发布三者的对账和补偿。
 * 所有补偿动作都可重入：重复发布由订单主键幂等，重复归还由 release Lua 幂等。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SeckillOrderReliabilityService {
    public static final String ORDER_TOPIC = "seckill-order-topic";
    private static final int MAX_PUBLISH_FAILURES = 5;
    private static final int MAX_CONSUME_FAILURES = 5;
    private static final int BATCH_SIZE = 50;

    private static final DefaultRedisScript<Long> RELEASE_SCRIPT = new DefaultRedisScript<>();

    static {
        RELEASE_SCRIPT.setLocation(new ClassPathResource("release_seckill.lua"));
        RELEASE_SCRIPT.setResultType(Long.class);
    }

    private final SeckillOrderIntakeMapper intakeMapper;
    private final RocketMQTemplate rocketMQTemplate;
    private final StringRedisTemplate stringRedisTemplate;
    private final OrderEventRecorder eventRecorder;

    /**
     * Lua 成功后同步落受理记录。如果数据库此时不可用，记录仍留在 Redis unpersisted 集合中，
     * 定时任务会按原订单号补建，不会直接回滚已经预扣的名额。
     */
    public SeckillOrderIntake registerAccepted(VoucherOrder order, long acceptedAtMillis) {
        LocalDateTime acceptedAt = LocalDateTime.ofInstant(
                Instant.ofEpochMilli(acceptedAtMillis), ZoneId.systemDefault());
        SeckillOrderIntake candidate = newIntake(order, OrderIntakeState.ACCEPTED, acceptedAt);
        candidate.setRetryCount(0).setConsumeFailures(0)
                .setNextRetryTime(LocalDateTime.now()).setRedisReleased(false);
        SeckillOrderIntake intake = candidate;
        try {
            intakeMapper.insert(candidate);
        } catch (DuplicateKeyException duplicate) {
            intake = intakeMapper.selectById(order.getId());
        } catch (RuntimeException e) {
            log.error("受理记录暂未持久化，留给对账任务恢复 orderId={}", order.getId(), e);
            return null;
        }
        try {
            stringRedisTemplate.opsForZSet().remove(
                    RedisConstants.SECKILL_RESERVATION_UNPERSISTED_KEY, order.getId().toString());
            eventRecorder.record(order.getId(), "ORDER_ACCEPTED", "抢券请求已受理，等待异步落单");
        } catch (RuntimeException e) {
            // 受理记录已经存在，辅助索引和事件失败不能把已受理请求报告成失败。
            log.warn("受理辅助信息更新失败 orderId={}", order.getId(), e);
        }
        return intake;
    }

    public void publish(Long orderId) {
        attemptPublish(orderId);
    }

    /**
     * 恢复 "Lua 已预扣，但进程在写 MySQL 前退出" 的窗口。
     */
    public int recoverUnpersistedReservations() {
        Set<String> orderIds;
        try {
            orderIds = stringRedisTemplate.opsForZSet().rangeByScore(
                    RedisConstants.SECKILL_RESERVATION_UNPERSISTED_KEY,
                    0, System.currentTimeMillis(), 0, BATCH_SIZE);
        } catch (RuntimeException e) {
            log.warn("读取未持久化预留失败", e);
            return 0;
        }
        if (orderIds == null || orderIds.isEmpty()) {
            return 0;
        }
        int recovered = 0;
        for (String orderIdText : orderIds) {
            try {
                Long orderId = Long.valueOf(orderIdText);
                if (intakeMapper.selectById(orderId) != null) {
                    stringRedisTemplate.opsForZSet().remove(
                            RedisConstants.SECKILL_RESERVATION_UNPERSISTED_KEY, orderIdText);
                    continue;
                }
                Map<Object, Object> reservation = stringRedisTemplate.opsForHash()
                        .entries(RedisConstants.SECKILL_RESERVATION_KEY + orderIdText);
                if (reservation == null || reservation.isEmpty()) {
                    log.warn("未找到预留详情，暂时保留待人工核对 orderId={}", orderIdText);
                    continue;
                }
                if ("RELEASED".equals(String.valueOf(reservation.get("state")))) {
                    stringRedisTemplate.opsForZSet().remove(
                            RedisConstants.SECKILL_RESERVATION_UNPERSISTED_KEY, orderIdText);
                    continue;
                }
                VoucherOrder recoveredOrder = new VoucherOrder()
                        .setId(orderId)
                        .setUserId(Long.valueOf(String.valueOf(reservation.get("userId"))))
                        .setVoucherId(Long.valueOf(String.valueOf(reservation.get("voucherId"))));
                long acceptedAt = Long.parseLong(String.valueOf(reservation.get("acceptedAt")));
                SeckillOrderIntake intake = registerAccepted(recoveredOrder, acceptedAt);
                if (intake != null) {
                    recovered++;
                    attemptPublish(orderId);
                }
            } catch (RuntimeException e) {
                log.error("恢复预留失败 orderId={}", orderIdText, e);
            }
        }
        return recovered;
    }

    public void retryDuePublications() {
        LocalDateTime now = LocalDateTime.now();
        List<SeckillOrderIntake> due = intakeMapper.selectList(
                Wrappers.<SeckillOrderIntake>lambdaQuery()
                        .in(SeckillOrderIntake::getState,
                                OrderIntakeState.ACCEPTED, OrderIntakeState.RETRY_PENDING)
                        .le(SeckillOrderIntake::getNextRetryTime, now)
                        .orderByAsc(SeckillOrderIntake::getNextRetryTime)
                        .last("LIMIT " + BATCH_SIZE));
        for (SeckillOrderIntake intake : due) {
            attemptPublish(intake.getId());
        }
    }

    private void attemptPublish(Long orderId) {
        SeckillOrderIntake intake = intakeMapper.selectById(orderId);
        if (intake == null || !(OrderIntakeState.ACCEPTED.equals(intake.getState())
                || OrderIntakeState.RETRY_PENDING.equals(intake.getState()))) {
            return;
        }
        String payload = JSONUtil.toJsonStr(new VoucherOrder()
                .setId(intake.getId())
                .setUserId(intake.getUserId())
                .setVoucherId(intake.getVoucherId()));
        try {
            SendResult sendResult = rocketMQTemplate.syncSend(
                    ORDER_TOPIC, MessageBuilder.withPayload(payload).build(), 3000);
            if (sendResult == null || sendResult.getSendStatus() != SendStatus.SEND_OK) {
                throw new IllegalStateException("Broker 未确认消息: "
                        + (sendResult == null ? "null" : sendResult.getSendStatus()));
            }
            // 消费者可能已经先一步把状态改成 CREATED，因此这里使用条件更新。
            int updated = intakeMapper.update(null,
                    Wrappers.<SeckillOrderIntake>lambdaUpdate()
                            .eq(SeckillOrderIntake::getId, orderId)
                            .in(SeckillOrderIntake::getState,
                                    OrderIntakeState.ACCEPTED, OrderIntakeState.RETRY_PENDING)
                            .set(SeckillOrderIntake::getState, OrderIntakeState.PUBLISHED)
                            .set(SeckillOrderIntake::getLastError, null)
                            .set(SeckillOrderIntake::getUpdateTime, LocalDateTime.now()));
            eventRecorder.record(orderId, "ORDER_PUBLISHED", "订单消息已投递至 RocketMQ");
            if (updated > 0) {
                log.info("订单消息发布成功 orderId={}", orderId);
            }
        } catch (RuntimeException e) {
            recordPublishFailure(intake, e);
        }
    }

    private void recordPublishFailure(SeckillOrderIntake intake, RuntimeException error) {
        SeckillOrderIntake current = intakeMapper.selectById(intake.getId());
        if (current == null || !(OrderIntakeState.ACCEPTED.equals(current.getState())
                || OrderIntakeState.RETRY_PENDING.equals(current.getState()))) {
            return;
        }
        int failures = (current.getRetryCount() == null ? 0 : current.getRetryCount()) + 1;
        boolean dead = failures >= MAX_PUBLISH_FAILURES;
        LocalDateTime nextRetry = LocalDateTime.now().plusSeconds(backoffSeconds(failures));
        int updated = intakeMapper.update(null,
                Wrappers.<SeckillOrderIntake>lambdaUpdate()
                        .eq(SeckillOrderIntake::getId, current.getId())
                        .eq(SeckillOrderIntake::getState, current.getState())
                        .set(SeckillOrderIntake::getRetryCount, failures)
                        .set(SeckillOrderIntake::getState,
                                dead ? OrderIntakeState.DEAD_LETTER : OrderIntakeState.RETRY_PENDING)
                        .set(SeckillOrderIntake::getNextRetryTime, nextRetry)
                        .set(SeckillOrderIntake::getLastError, truncate(errorMessage(error), 512))
                        .set(SeckillOrderIntake::getUpdateTime, LocalDateTime.now()));
        if (updated > 0) {
            log.error("订单消息发布失败 orderId={}, failures={}, dead={}",
                    current.getId(), failures, dead, error);
            if (dead) {
                eventRecorder.record(current.getId(), "ORDER_DEAD_LETTER",
                        "消息投递多次失败，已进入人工处理队列");
            }
        }
    }

    /**
     * 消费者业务失败时记录次数。RocketMQ 仍会按自己的重试策略重新投递；
     * 达到阈值后标记为死信受理，管理员可从后台重新发布原订单消息。
     */
    public void recordConsumeFailure(Long orderId, Throwable error) {
        try {
            SeckillOrderIntake current = intakeMapper.selectById(orderId);
            if (current == null || OrderIntakeState.CREATED.equals(current.getState())
                    || OrderIntakeState.RELEASED.equals(current.getState())) {
                return;
            }
            int failures = (current.getConsumeFailures() == null ? 0 : current.getConsumeFailures()) + 1;
            String state = failures >= MAX_CONSUME_FAILURES
                    ? OrderIntakeState.DEAD_LETTER : current.getState();
            SeckillOrderIntake update = new SeckillOrderIntake()
                    .setId(orderId)
                    .setConsumeFailures(failures)
                    .setState(state)
                    .setLastError(truncate(errorMessage(error), 512))
                    .setUpdateTime(LocalDateTime.now());
            intakeMapper.updateById(update);
            if (failures >= MAX_CONSUME_FAILURES) {
                eventRecorder.record(orderId, "ORDER_DEAD_LETTER",
                        "订单消费多次失败，已进入人工处理队列");
            }
        } catch (RuntimeException recordingError) {
            log.error("记录消费失败次数时再次出错 orderId={}", orderId, recordingError);
        }
    }

    /**
     * 由落单事务调用，保证 intake.CREATED 与订单、库存扣减同提交。
     */
    public void ensurePublishedIntake(VoucherOrder order) {
        if (intakeMapper.selectById(order.getId()) != null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        SeckillOrderIntake intake = newIntake(order, OrderIntakeState.PUBLISHED, now)
                .setRetryCount(0).setConsumeFailures(0).setNextRetryTime(now).setRedisReleased(false);
        intakeMapper.insert(intake);
    }

    public void markCreated(Long orderId) {
        intakeMapper.update(null,
                Wrappers.<SeckillOrderIntake>lambdaUpdate()
                        .eq(SeckillOrderIntake::getId, orderId)
                        .set(SeckillOrderIntake::getState, OrderIntakeState.CREATED)
                        .set(SeckillOrderIntake::getConsumeFailures, 0)
                        .set(SeckillOrderIntake::getLastError, null)
                        .set(SeckillOrderIntake::getUpdateTime, LocalDateTime.now()));
    }

    /**
     * 订单关单/退款事务提交后，原子回补 Redis 库存并移除该用户的购买标记。
     */
    public void markReleasePending(Long orderId) {
        int updated = intakeMapper.update(null,
                Wrappers.<SeckillOrderIntake>lambdaUpdate()
                        .eq(SeckillOrderIntake::getId, orderId)
                        .eq(SeckillOrderIntake::getRedisReleased, false)
                        .set(SeckillOrderIntake::getState, OrderIntakeState.RELEASE_PENDING)
                        .set(SeckillOrderIntake::getLastError, null)
                        .set(SeckillOrderIntake::getUpdateTime, LocalDateTime.now()));
        if (updated == 0) {
            log.debug("受理记录无需进入库存释放队列 orderId={}", orderId);
        }
    }

    public void retryPendingReleases() {
        List<SeckillOrderIntake> pending = intakeMapper.selectList(
                Wrappers.<SeckillOrderIntake>lambdaQuery()
                        .eq(SeckillOrderIntake::getState, OrderIntakeState.RELEASE_PENDING)
                        .eq(SeckillOrderIntake::getRedisReleased, false)
                        .orderByAsc(SeckillOrderIntake::getUpdateTime)
                        .last("LIMIT " + BATCH_SIZE));
        for (SeckillOrderIntake intake : pending) {
            releaseRedisStock(intake.getId());
        }
    }

    public boolean releaseRedisStock(Long orderId) {
        SeckillOrderIntake intake = intakeMapper.selectById(orderId);
        if (intake == null || !OrderIntakeState.RELEASE_PENDING.equals(intake.getState())
                || Boolean.TRUE.equals(intake.getRedisReleased())) {
            return false;
        }
        Long result;
        try {
            result = stringRedisTemplate.execute(RELEASE_SCRIPT,
                    Arrays.asList(
                            RedisConstants.SECKILL_STOCK_KEY + intake.getVoucherId(),
                            RedisConstants.SECKILL_ORDER_USERS_KEY + intake.getVoucherId(),
                            RedisConstants.SECKILL_RESERVATION_KEY + orderId,
                            RedisConstants.SECKILL_RELEASED_KEY + orderId,
                            RedisConstants.SECKILL_RESERVATION_UNPERSISTED_KEY),
                    intake.getUserId().toString(),
                    intake.getVoucherId().toString(),
                    orderId.toString(),
                    String.valueOf(System.currentTimeMillis()));
        } catch (RuntimeException e) {
            recordReleaseFailure(intake, e);
            return false;
        }
        if (result != null && (result == 1L || result == 0L)) {
            intakeMapper.update(null,
                    Wrappers.<SeckillOrderIntake>lambdaUpdate()
                            .eq(SeckillOrderIntake::getId, orderId)
                            .eq(SeckillOrderIntake::getState, OrderIntakeState.RELEASE_PENDING)
                            .set(SeckillOrderIntake::getState, OrderIntakeState.RELEASED)
                            .set(SeckillOrderIntake::getRedisReleased, true)
                            .set(SeckillOrderIntake::getLastError, null)
                            .set(SeckillOrderIntake::getNextRetryTime, LocalDateTime.now())
                            .set(SeckillOrderIntake::getUpdateTime, LocalDateTime.now()));
            eventRecorder.record(orderId, "STOCK_RELEASED", "Redis 可售名额已归还");
            log.info("订单 Redis 名额释放成功 orderId={}, result={}", orderId, result);
            return true;
        }
        String reason;
        if (result == null) {
            reason = "Redis 释放脚本无返回值";
        } else if (result == -1L) {
            reason = "活动库存键不存在，无法归还名额";
        } else if (result == -2L) {
            reason = "找不到原订单预留记录";
        } else if (result == -3L) {
            reason = "预留记录与订单信息不一致";
        } else {
            reason = "Redis 释放脚本异常返回 " + result;
        }
        recordReleaseFailure(intake, new IllegalStateException(reason));
        return false;
    }

    private void recordReleaseFailure(SeckillOrderIntake intake, RuntimeException error) {
        intakeMapper.update(null,
                Wrappers.<SeckillOrderIntake>lambdaUpdate()
                        .eq(SeckillOrderIntake::getId, intake.getId())
                        .eq(SeckillOrderIntake::getState, OrderIntakeState.RELEASE_PENDING)
                        .set(SeckillOrderIntake::getLastError, truncate(errorMessage(error), 512))
                        .set(SeckillOrderIntake::getNextRetryTime,
                                LocalDateTime.now().plusSeconds(5))
                        .set(SeckillOrderIntake::getUpdateTime, LocalDateTime.now()));
        log.error("Redis 名额释放失败，等待定时补偿 orderId={}", intake.getId(), error);
    }

    /**
     * 管理员人工重试死信。重置计数后复用同一个订单号重新发布，不创建新名额。
     */
    public String manualRetryDeadLetter(Long orderId) {
        SeckillOrderIntake current = intakeMapper.selectById(orderId);
        if (current == null) {
            return "NOT_FOUND";
        }
        if (OrderIntakeState.CREATED.equals(current.getState())) {
            return "ALREADY_CREATED";
        }
        if (!OrderIntakeState.DEAD_LETTER.equals(current.getState())) {
            return "NOT_DEAD_LETTER";
        }
        int updated = intakeMapper.update(null,
                Wrappers.<SeckillOrderIntake>lambdaUpdate()
                        .eq(SeckillOrderIntake::getId, orderId)
                        .eq(SeckillOrderIntake::getState, OrderIntakeState.DEAD_LETTER)
                        .set(SeckillOrderIntake::getState, OrderIntakeState.RETRY_PENDING)
                        .set(SeckillOrderIntake::getRetryCount, 0)
                        .set(SeckillOrderIntake::getConsumeFailures, 0)
                        .set(SeckillOrderIntake::getNextRetryTime, LocalDateTime.now())
                        .set(SeckillOrderIntake::getLastError, null)
                        .set(SeckillOrderIntake::getUpdateTime, LocalDateTime.now()));
        if (updated == 0) {
            return "CONCURRENT_UPDATE";
        }
        eventRecorder.record(orderId, "ORDER_MANUAL_RETRY", "管理员已重新投递订单消息");
        attemptPublish(orderId);
        SeckillOrderIntake after = intakeMapper.selectById(orderId);
        return after == null ? OrderIntakeState.RETRY_PENDING : after.getState();
    }

    private SeckillOrderIntake newIntake(VoucherOrder order, String state, LocalDateTime time) {
        return new SeckillOrderIntake()
                .setId(order.getId())
                .setUserId(order.getUserId())
                .setVoucherId(order.getVoucherId())
                .setState(state)
                .setCreateTime(time)
                .setUpdateTime(time);
    }

    private static long backoffSeconds(int failures) {
        if (failures >= MAX_PUBLISH_FAILURES) {
            return 60;
        }
        return Math.min(60, 3L * (1L << Math.min(failures, 4)));
    }

    private static String errorMessage(Throwable error) {
        Throwable root = error;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String message = root.getMessage();
        return root.getClass().getSimpleName() + (message == null ? "" : ": " + message);
    }

    private static String truncate(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        return value.substring(0, max);
    }
}
