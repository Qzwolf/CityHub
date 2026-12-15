package com.hmdp.service;

import com.hmdp.entity.VoucherOrderEvent;
import com.hmdp.mapper.VoucherOrderEventMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 订单事件只追加、不更新。唯一索引 (order_id, event_type) 让重复消息不会产生重复时间线。
 */
@Component
@RequiredArgsConstructor
public class OrderEventRecorder {
    private final VoucherOrderEventMapper eventMapper;

    public void record(Long orderId, String eventType, String description) {
        String safeDescription = description;
        if (safeDescription != null && safeDescription.length() > 255) {
            safeDescription = safeDescription.substring(0, 255);
        }
        eventMapper.insertIgnore(new VoucherOrderEvent()
                .setOrderId(orderId)
                .setEventType(eventType)
                .setDescription(safeDescription)
                .setCreateTime(LocalDateTime.now()));
    }
}
