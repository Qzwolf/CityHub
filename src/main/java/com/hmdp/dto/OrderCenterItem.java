package com.hmdp.dto;

import com.hmdp.utils.OrderIntakeState;
import lombok.Data;

import java.time.LocalDateTime;

@Data
public class OrderCenterItem {
    private String id;
    private String voucherId;
    private Integer status;
    private String state;
    private Integer retryCount;
    private Integer consumeFailures;
    private Boolean redisReleased;
    private LocalDateTime createTime;
    private LocalDateTime payTime;
    private LocalDateTime refundTime;
    private LocalDateTime useTime;

    public String getStateLabel() {
        if (state == null) {
            return "未知";
        }
        switch (state) {
            case OrderIntakeState.ACCEPTED:
                return "已受理";
            case OrderIntakeState.RETRY_PENDING:
                return "投递重试中";
            case OrderIntakeState.PUBLISHED:
                return "已投递，落单中";
            case OrderIntakeState.CREATED:
                return "已落单";
            case OrderIntakeState.DEAD_LETTER:
                return "受理异常，待处理";
            case OrderIntakeState.RELEASE_PENDING:
                return "订单已结束，名额释放中";
            case OrderIntakeState.RELEASED:
                return "名额已释放";
            default:
                return state;
        }
    }

    public String getStateMessage() {
        if (OrderIntakeState.ACCEPTED.equals(state)) {
            return "请求已受理，等待投递";
        }
        if (OrderIntakeState.RETRY_PENDING.equals(state) || OrderIntakeState.PUBLISHED.equals(state)) {
            return "请稍后刷新订单状态";
        }
        if (OrderIntakeState.DEAD_LETTER.equals(state)) {
            return "系统暂未完成受理，请稍后重试或联系客服";
        }
        if (OrderIntakeState.RELEASE_PENDING.equals(state)) {
            return "订单已结束，可售名额正在归还";
        }
        if (OrderIntakeState.CREATED.equals(state) || OrderIntakeState.RELEASED.equals(state)) {
            return null;
        }
        return getStateLabel();
    }
}
