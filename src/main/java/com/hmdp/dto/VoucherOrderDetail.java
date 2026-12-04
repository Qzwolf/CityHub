package com.hmdp.dto;

import com.hmdp.entity.VoucherOrder;
import lombok.Getter;

import java.time.LocalDateTime;

@Getter
public class VoucherOrderDetail {
    private final String id;
    private final String voucherId;
    private final Integer status;
    private final LocalDateTime createTime;
    private final LocalDateTime payTime;

    public VoucherOrderDetail(VoucherOrder order) {
        id = order.getId().toString();
        voucherId = order.getVoucherId().toString();
        status = order.getStatus();
        createTime = order.getCreateTime();
        payTime = order.getPayTime();
    }
}
