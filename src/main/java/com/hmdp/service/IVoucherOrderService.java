package com.hmdp.service;

import com.hmdp.dto.Result;
import com.hmdp.dto.OrderCenterItem;
import com.hmdp.dto.OrderTimelineItem;
import com.hmdp.dto.PageDTO;
import com.hmdp.entity.VoucherOrder;
import com.baomidou.mybatisplus.extension.service.IService;

import java.util.List;

/**
 * <p>
 *  服务类
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
public interface IVoucherOrderService extends IService<VoucherOrder> {

    Result seckillVoucher(Long voucherId);

    void createVoucherOrder(VoucherOrder voucherOrder);

    VoucherOrder findOwnedOrder(Long orderId, Long userId);

    OrderCenterItem findOwnedOrderView(Long orderId, Long userId);

    PageDTO<OrderCenterItem> listOwnedOrders(Long userId, Integer status, String state,
                                             Long current, Long size);

    List<OrderTimelineItem> findOwnedTimeline(Long orderId);

    boolean payCallback(Long orderId, Long userId);

    boolean cancelOwnedOrder(Long orderId, Long userId);

    boolean refundPaidOrder(Long orderId, Long userId);

    boolean closeTimeoutOrder(Long orderId);
}
