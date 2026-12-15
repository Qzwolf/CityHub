package com.hmdp.listener;

import cn.hutool.json.JSONUtil;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.service.SeckillOrderReliabilityService;
import lombok.RequiredArgsConstructor;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.rocketmq.client.producer.SendStatus;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@RocketMQMessageListener(topic = "seckill-order-topic", consumerGroup = "seckill-order-consumer",
        maxReconsumeTimes = 5)
public class SeckillVoucherListener implements RocketMQListener<String> {

    private final IVoucherOrderService voucherOrderService;
    private final RocketMQTemplate rocketMQTemplate;
    private final SeckillOrderReliabilityService reliabilityService;

    @Override
    public void onMessage(String msg) {
        VoucherOrder order = JSONUtil.toBean(msg, VoucherOrder.class);
        try {
            voucherOrderService.createVoucherOrder(order);

            // 事务提交后安排关单。发送失败交由 MQ 重试，已落库订单会跳过再次扣库存。
            SendStatus status = rocketMQTemplate.syncSend(
                    "order-timeout-topic",
                    MessageBuilder.withPayload(order.getId().toString()).build(),
                    3000,
                    5
            ).getSendStatus();
            if (status != SendStatus.SEND_OK) {
                throw new IllegalStateException("超时关单消息发送失败: " + order.getId() + ", " + status);
            }
        } catch (RuntimeException e) {
            reliabilityService.recordConsumeFailure(order.getId(), e);
            throw e;
        }
    }
}
