package com.hmdp;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.hmdp.entity.SeckillOrderIntake;
import com.hmdp.mapper.SeckillOrderIntakeMapper;
import com.hmdp.service.OrderEventRecorder;
import com.hmdp.service.SeckillOrderReliabilityService;
import com.hmdp.utils.OrderIntakeState;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.Message;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SeckillOrderReliabilityServiceTest {

    @BeforeAll
    static void initializeTableMetadata() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                SeckillOrderIntake.class);
    }

    @Test
    void fifthConsumeFailureMovesIntakeToDeadLetter() {
        SeckillOrderIntakeMapper mapper = mock(SeckillOrderIntakeMapper.class);
        OrderEventRecorder events = mock(OrderEventRecorder.class);
        SeckillOrderReliabilityService service = new SeckillOrderReliabilityService(
                mapper, mock(RocketMQTemplate.class), mock(StringRedisTemplate.class), events);
        SeckillOrderIntake current = intake(42L, OrderIntakeState.PUBLISHED).setConsumeFailures(0);

        when(mapper.selectById(42L)).thenReturn(current);
        when(mapper.updateById(any(SeckillOrderIntake.class))).thenAnswer(invocation -> {
            SeckillOrderIntake update = invocation.getArgument(0);
            current.setConsumeFailures(update.getConsumeFailures());
            current.setState(update.getState());
            return 1;
        });

        for (int attempt = 1; attempt <= 5; attempt++) {
            service.recordConsumeFailure(42L, new IllegalStateException("模拟消费失败"));
        }

        assertEquals(5, current.getConsumeFailures());
        assertEquals(OrderIntakeState.DEAD_LETTER, current.getState());
        verify(events).record(eq(42L), eq("ORDER_DEAD_LETTER"), anyString());
        verify(mapper, times(5)).updateById(any(SeckillOrderIntake.class));
    }

    @Test
    void manualRetryReusesOrderAndRepublishesDeadLetter() {
        SeckillOrderIntakeMapper mapper = mock(SeckillOrderIntakeMapper.class);
        RocketMQTemplate rocket = mock(RocketMQTemplate.class);
        OrderEventRecorder events = mock(OrderEventRecorder.class);
        SeckillOrderReliabilityService service = new SeckillOrderReliabilityService(
                mapper, rocket, mock(StringRedisTemplate.class), events);

        SeckillOrderIntake dead = intake(99L, OrderIntakeState.DEAD_LETTER)
                .setRetryCount(5).setConsumeFailures(5);
        SeckillOrderIntake pending = intake(99L, OrderIntakeState.RETRY_PENDING);
        SeckillOrderIntake published = intake(99L, OrderIntakeState.PUBLISHED);
        when(mapper.selectById(99L)).thenReturn(dead, pending, published);
        when(mapper.update(isNull(), any(Wrapper.class))).thenReturn(1);
        SendResult sendResult = new SendResult();
        sendResult.setSendStatus(SendStatus.SEND_OK);
        when(rocket.syncSend(eq(SeckillOrderReliabilityService.ORDER_TOPIC),
                any(Message.class), anyLong())).thenReturn(sendResult);

        String state = service.manualRetryDeadLetter(99L);

        assertEquals(OrderIntakeState.PUBLISHED, state);
        verify(events).record(99L, "ORDER_MANUAL_RETRY", "管理员已重新投递订单消息");
        verify(events).record(99L, "ORDER_PUBLISHED", "订单消息已投递至 RocketMQ");
        verify(rocket).syncSend(eq(SeckillOrderReliabilityService.ORDER_TOPIC),
                any(Message.class), eq(3000L));
    }

    private static SeckillOrderIntake intake(Long id, String state) {
        return new SeckillOrderIntake()
                .setId(id)
                .setUserId(1001L)
                .setVoucherId(10L)
                .setState(state)
                .setRetryCount(0)
                .setConsumeFailures(0)
                .setRedisReleased(false)
                .setNextRetryTime(LocalDateTime.now())
                .setCreateTime(LocalDateTime.now())
                .setUpdateTime(LocalDateTime.now());
    }
}
