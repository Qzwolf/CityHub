package com.hmdp.service.impl;

import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.dto.Result;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.utils.RedisIdWorker;
import com.hmdp.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.time.LocalDateTime;
import java.util.Arrays;

import static com.hmdp.utils.RedisConstants.SECKILL_STOCK_KEY;

@Slf4j
@Service
public class VoucherOrderServiceImpl extends ServiceImpl<VoucherOrderMapper, VoucherOrder> implements IVoucherOrderService {

    private static final DefaultRedisScript<Long> SECKILL_SCRIPT = new DefaultRedisScript<>();

    static {
        SECKILL_SCRIPT.setLocation(new ClassPathResource("seckill.lua"));
        SECKILL_SCRIPT.setResultType(Long.class);
    }

    @Resource
    private ISeckillVoucherService seckillVoucherService;
    @Resource
    private RocketMQTemplate rocketMQTemplate;
    @Resource
    private RedisIdWorker redisIdWorker;
    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Override
    public Result seckillVoucher(Long voucherId) {
        Long userId = UserHolder.getUser().getId();
        long orderId = redisIdWorker.nextId("order");
        Long result = stringRedisTemplate.execute(SECKILL_SCRIPT,
                Arrays.asList(SECKILL_STOCK_KEY + voucherId, "seckill:order:" + voucherId),
                userId.toString());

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
                .setId(orderId).setUserId(userId).setVoucherId(voucherId);
        try {
            rocketMQTemplate.convertAndSend("seckill-order-topic", JSONUtil.toJsonStr(order));
        } catch (RuntimeException e) {
            log.error("发送秒杀订单消息失败，需核对 Redis 预扣和 MQ 投递状态，orderId={}", orderId, e);
            return Result.fail("订单受理结果未知，请稍后确认");
        }
        // 使用字符串传递 64 位订单号，避免浏览器解析时丢失精度。
        return Result.ok(Long.toString(orderId));
    }

    @Override
    public VoucherOrder findOwnedOrder(Long orderId, Long userId) {
        return lambdaQuery()
                .eq(VoucherOrder::getId, orderId)
                .eq(VoucherOrder::getUserId, userId)
                .one();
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
            return;
        }

        // 主键和用户-优惠券唯一索引兜底。同一订单并发投递时，失败的一方由 MQ 重试。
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
    }

    @Override
    @Transactional
    public boolean payCallback(Long orderId, Long userId) {
        return update()
                .eq("id", orderId)
                .eq("user_id", userId)
                .eq("status", 1)
                .set("status", 2)
                .set("pay_time", LocalDateTime.now())
                .update();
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
        boolean released = seckillVoucherService.update()
                .setSql("stock = stock + 1")
                .eq("voucher_id", order.getVoucherId())
                .update();
        if (!released) {
            throw new IllegalStateException("关单后恢复数据库库存失败: " + orderId);
        }
        return true;
    }
}
