package com.hmdp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serializable;
import java.time.LocalDateTime;

@Data
@Accessors(chain = true)
@TableName("tb_seckill_order_intake")
public class SeckillOrderIntake implements Serializable {
    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.INPUT)
    private Long id;
    private Long userId;
    private Long voucherId;
    private String state;
    private Integer retryCount;
    private Integer consumeFailures;
    private LocalDateTime nextRetryTime;
    private String lastError;
    private Boolean redisReleased;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
