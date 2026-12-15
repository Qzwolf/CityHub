package com.hmdp.utils;

/**
 * 受理记录状态。订单支付状态仍保存在 tb_voucher_order.status 中，
 * 这里只描述异步落单和库存补偿是否完成。
 */
public final class OrderIntakeState {
    public static final String ACCEPTED = "ACCEPTED";
    public static final String RETRY_PENDING = "RETRY_PENDING";
    public static final String PUBLISHED = "PUBLISHED";
    public static final String CREATED = "CREATED";
    public static final String DEAD_LETTER = "DEAD_LETTER";
    public static final String RELEASE_PENDING = "RELEASE_PENDING";
    public static final String RELEASED = "RELEASED";

    private OrderIntakeState() {
    }
}
