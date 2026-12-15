package com.hmdp.controller;


import com.hmdp.annotation.RateLimiter;
import com.hmdp.dto.Result;
import com.hmdp.dto.OrderCenterItem;
import com.hmdp.utils.UserHolder;
import org.springframework.web.bind.annotation.GetMapping;
import com.hmdp.service.IVoucherOrderService;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;

/**
 * <p>
 *  前端控制器
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
@RestController
@RequestMapping("/voucher-order")
public class VoucherOrderController {
    @Resource
    private IVoucherOrderService voucherOrderService;
    @RateLimiter(key = "seckill", windowSeconds = 1, count = 5, dimension = "user")
    @PostMapping("seckill/{id}")
    public Result seckillVoucher(@PathVariable("id") Long voucherId) {
        return voucherOrderService.seckillVoucher(voucherId);
    }

    @GetMapping("/{orderId}")
    public Result getOrder(@PathVariable("orderId") Long orderId) {
        OrderCenterItem order = voucherOrderService.findOwnedOrderView(orderId, UserHolder.getUser().getId());
        return order == null
                ? Result.fail("订单不存在或受理信息仍在恢复")
                : Result.ok(order);
    }

    @GetMapping("/my")
    public Result myOrders(@RequestParam(value = "status", required = false) Integer status,
                           @RequestParam(value = "state", required = false) String state,
                           @RequestParam(value = "current", defaultValue = "1") Long current,
                           @RequestParam(value = "size", defaultValue = "10") Long size) {
        return Result.ok(voucherOrderService.listOwnedOrders(
                UserHolder.getUser().getId(), status, state, current, size));
    }

    @GetMapping("/{orderId}/timeline")
    public Result orderTimeline(@PathVariable("orderId") Long orderId) {
        OrderCenterItem order = voucherOrderService.findOwnedOrderView(orderId, UserHolder.getUser().getId());
        if (order == null) {
            return Result.fail("订单不存在");
        }
        return Result.ok(voucherOrderService.findOwnedTimeline(orderId));
    }

    // 本地模拟支付入口，沿用原路由。
    @PostMapping("pay/callback/{orderId}")
    public Result payCallback(@PathVariable("orderId") Long orderId) {
        boolean success = voucherOrderService.payCallback(orderId, UserHolder.getUser().getId());
        return success ? Result.ok() : Result.fail("支付回调处理失败或订单状态已变更");
    }

    @PostMapping("/{orderId}/cancel")
    public Result cancelOrder(@PathVariable("orderId") Long orderId) {
        boolean success = voucherOrderService.cancelOwnedOrder(orderId, UserHolder.getUser().getId());
        return success ? Result.ok() : Result.fail("只有自己的待支付订单可以取消");
    }

    @PostMapping("/{orderId}/refund")
    public Result refundOrder(@PathVariable("orderId") Long orderId) {
        boolean success = voucherOrderService.refundPaidOrder(orderId, UserHolder.getUser().getId());
        return success ? Result.ok() : Result.fail("只有自己的已支付订单可以退款");
    }
}
