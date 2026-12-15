package com.hmdp.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.dto.OrderCenterItem;
import com.hmdp.dto.OrderTimelineItem;
import com.hmdp.dto.PageDTO;
import com.hmdp.dto.Result;
import com.hmdp.entity.SeckillOrderIntake;
import com.hmdp.entity.SeckillStockLedger;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.entity.VoucherOrderEvent;
import com.hmdp.mapper.OrderCenterMapper;
import com.hmdp.mapper.SeckillStockLedgerMapper;
import com.hmdp.mapper.VoucherOrderEventMapper;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.service.OrderEventRecorder;
import com.hmdp.service.SeckillOrderReliabilityService;
import com.hmdp.utils.RedisConstants;
import com.hmdp.utils.RedisIdWorker;
import com.hmdp.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationAdapter;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.annotation.Resource;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

@Slf4j
@Service
public class VoucherOrderServiceImpl extends ServiceImpl<VoucherOrderMapper, VoucherOrder>
        implements IVoucherOrderService {

    private static final DefaultRedisScript<Long> SECKILL_SCRIPT = new DefaultRedisScript<>();

    static {
        SECKILL_SCRIPT.setLocation(new ClassPathResource("seckill.lua"));
        SECKILL_SCRIPT.setResultType(Long.class);
    }

    @Resource
    private ISeckillVoucherService seckillVoucherService;
    @Resource
    private RedisIdWorker redisIdWorker;
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Resource
    private SeckillOrderReliabilityService reliabilityService;
    @Resource
    private OrderEventRecorder eventRecorder;
    @Resource
    private SeckillStockLedgerMapper stockLedgerMapper;
    @Resource
    private OrderCenterMapper orderCenterMapper;
    @Resource
    private VoucherOrderEventMapper orderEventMapper;

    @Override
    public Result seckillVoucher(Long voucherId) {
        Long userId = UserHolder.getUser().getId();
        long orderId = redisIdWorker.nextId("order");
        long acceptedAt = System.currentTimeMillis();
        Long result = stringRedisTemplate.execute(SECKILL_SCRIPT,
                Arrays.asList(
                        RedisConstants.SECKILL_STOCK_KEY + voucherId,
                        RedisConstants.SECKILL_ORDER_USERS_KEY + voucherId,
                        RedisConstants.SECKILL_RESERVATION_KEY + orderId,
                        RedisConstants.SECKILL_RESERVATION_UNPERSISTED_KEY),
                userId.toString(),
                Long.toString(orderId),
                voucherId.toString(),
                Long.toString(acceptedAt));

        if (result == null || result == -1L) {
            return Result.fail("秒杀活动未初始化");
        }
        if (result == 1L) {
            return Result.fail("库存不足");
        }
        if (result == 2L) {
            return Result.fail("不能重复下单");
        }

        VoucherOrder order = new VoucherOrder()
                .setId(orderId)
                .setUserId(userId)
                .setVoucherId(voucherId);
        SeckillOrderIntake intake = reliabilityService.registerAccepted(order, acceptedAt);
        if (intake != null) {
            // 消费和发布都可重入；即使同步发送超时，受理状态也会由对账任务继续推进。
            reliabilityService.publish(orderId);
        }
        return Result.ok(Long.toString(orderId));
    }

    @Override
    @Transactional
    public void createVoucherOrder(VoucherOrder order) {
        VoucherOrder existing = getById(order.getId());
        if (existing != null) {
            if (!existing.getUserId().equals(order.getUserId())
                    || !existing.getVoucherId().equals(order.getVoucherId())) {
                throw new IllegalStateException("订单号对应的用户或优惠券不一致: " + order.getId());
            }
            reliabilityService.markCreated(order.getId());
            eventRecorder.record(order.getId(), "ORDER_CREATED", "订单已落库，库存已占用");
            return;
        }

        // 兼容直接投递的历史消息：先补受理记录，再与订单、库存和流水同事务提交。
        reliabilityService.ensurePublishedIntake(order);
        if (order.getPayType() == null) {
            order.setPayType(1);
        }
        if (order.getStatus() == null) {
            order.setStatus(1);
        }
        if (!save(order)) {
            throw new IllegalStateException("订单入库失败: " + order.getId());
        }
        boolean deducted = seckillVoucherService.update()
                .setSql("stock = stock - 1")
                .eq("voucher_id", order.getVoucherId())
                .gt("stock", 0)
                .update();
        if (!deducted) {
            throw new IllegalStateException("数据库库存扣减失败: " + order.getVoucherId());
        }
        int balance = seckillVoucherService.getById(order.getVoucherId()).getStock();
        stockLedgerMapper.insert(new SeckillStockLedger()
                .setVoucherId(order.getVoucherId())
                .setOrderId(order.getId())
                .setChangeType("ORDER_DEDUCT")
                .setStockDelta(-1)
                .setBalanceAfter(balance)
                .setCreateTime(LocalDateTime.now()));
        reliabilityService.markCreated(order.getId());
        eventRecorder.record(order.getId(), "ORDER_CREATED", "订单已落库，数据库库存已扣减");
    }

    @Override
    public VoucherOrder findOwnedOrder(Long orderId, Long userId) {
        return lambdaQuery()
                .eq(VoucherOrder::getId, orderId)
                .eq(VoucherOrder::getUserId, userId)
                .one();
    }

    @Override
    public OrderCenterItem findOwnedOrderView(Long orderId, Long userId) {
        return orderCenterMapper.selectOwnedOrder(orderId, userId);
    }

    @Override
    public PageDTO<OrderCenterItem> listOwnedOrders(Long userId, Integer status, String state,
                                                   Long current, Long size) {
        long safeCurrent = current == null || current < 1 ? 1 : current;
        long safeSize = size == null || size < 1 ? 10 : Math.min(size, 50);
        String normalizedState = state == null || state.trim().isEmpty()
                ? null : state.trim().toUpperCase();
        int offset = Math.toIntExact((safeCurrent - 1) * safeSize);
        long total = orderCenterMapper.countOwnedPage(userId, status, normalizedState);
        List<OrderCenterItem> records = orderCenterMapper.selectOwnedPage(
                userId, status, normalizedState, offset, (int) safeSize);
        return new PageDTO<>(records, total, safeCurrent, safeSize,
                safeCurrent * safeSize < total);
    }

    @Override
    public List<OrderTimelineItem> findOwnedTimeline(Long orderId) {
        List<VoucherOrderEvent> events = orderEventMapper.selectList(
                Wrappers.<VoucherOrderEvent>lambdaQuery()
                        .eq(VoucherOrderEvent::getOrderId, orderId)
                        .orderByAsc(VoucherOrderEvent::getCreateTime)
                        .orderByAsc(VoucherOrderEvent::getId));
        return events.stream()
                .map(event -> new OrderTimelineItem(
                        orderId.toString(), event.getEventType(), event.getDescription(), event.getCreateTime()))
                .collect(Collectors.toList());
    }

    @Override
    @Transactional
    public boolean payCallback(Long orderId, Long userId) {
        boolean updated = update()
                .eq("id", orderId)
                .eq("user_id", userId)
                .eq("status", 1)
                .set("status", 2)
                .set("pay_time", LocalDateTime.now())
                .update();
        if (updated) {
            eventRecorder.record(orderId, "ORDER_PAID", "模拟支付成功");
        }
        return updated;
    }

    @Override
    @Transactional
    public boolean cancelOwnedOrder(Long orderId, Long userId) {
        VoucherOrder order = getById(orderId);
        if (order == null || !order.getUserId().equals(userId)) {
            return false;
        }
        boolean closed = update()
                .eq("id", orderId)
                .eq("user_id", userId)
                .eq("status", 1)
                .set("status", 4)
                .update();
        if (!closed) {
            return false;
        }
        finishAndReturnStock(order, "CANCEL_RETURN", "ORDER_CANCELED", "用户主动取消待支付订单");
        return true;
    }

    @Override
    @Transactional
    public boolean refundPaidOrder(Long orderId, Long userId) {
        VoucherOrder order = getById(orderId);
        if (order == null || !order.getUserId().equals(userId)) {
            return false;
        }
        boolean refunded = update()
                .eq("id", orderId)
                .eq("user_id", userId)
                .eq("status", 2)
                .set("status", 6)
                .set("refund_time", LocalDateTime.now())
                .update();
        if (!refunded) {
            return false;
        }
        finishAndReturnStock(order, "REFUND_RETURN", "ORDER_REFUNDED", "模拟退款成功，订单名额已释放");
        return true;
    }

    @Override
    @Transactional
    public boolean closeTimeoutOrder(Long orderId) {
        VoucherOrder order = getById(orderId);
        if (order == null) {
            return false;
        }
        boolean closed = update()
                .eq("id", orderId)
                .eq("status", 1)
                .set("status", 4)
                .update();
        if (!closed) {
            return false;
        }
        finishAndReturnStock(order, "TIMEOUT_RETURN", "ORDER_TIMEOUT_CLOSED", "待支付超时，系统自动关闭订单");
        return true;
    }

    private void finishAndReturnStock(VoucherOrder order, String changeType,
                                      String eventType, String description) {
        boolean restored = seckillVoucherService.update()
                .setSql("stock = stock + 1")
                .eq("voucher_id", order.getVoucherId())
                .update();
        if (!restored) {
            throw new IllegalStateException("订单结束后恢复数据库库存失败: " + order.getId());
        }
        int balance = seckillVoucherService.getById(order.getVoucherId()).getStock();
        stockLedgerMapper.insert(new SeckillStockLedger()
                .setVoucherId(order.getVoucherId())
                .setOrderId(order.getId())
                .setChangeType(changeType)
                .setStockDelta(1)
                .setBalanceAfter(balance)
                .setCreateTime(LocalDateTime.now()));
        reliabilityService.markReleasePending(order.getId());
        eventRecorder.record(order.getId(), eventType, description);
        runAfterCommit(() -> reliabilityService.releaseRedisStock(order.getId()));
    }

    private void runAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronizationAdapter() {
                        @Override
                        public void afterCommit() {
                            runReleaseSafely(action);
                        }
                    });
        } else {
            runReleaseSafely(action);
        }
    }

    private void runReleaseSafely(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            // 数据库已经提交，定时任务会根据 RELEASE_PENDING 状态继续补偿。
            log.error("事务提交后的 Redis 名额释放失败，已留给定时任务重试", e);
        }
    }
}
