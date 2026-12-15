package com.hmdp.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hmdp.entity.VoucherOrderEvent;
import org.apache.ibatis.annotations.Insert;

public interface VoucherOrderEventMapper extends BaseMapper<VoucherOrderEvent> {

    @Insert("INSERT IGNORE INTO tb_voucher_order_event(order_id, event_type, description, create_time) "
            + "VALUES(#{orderId}, #{eventType}, #{description}, #{createTime})")
    int insertIgnore(VoucherOrderEvent event);
}
