package com.hmdp.controller;


import com.hmdp.annotation.RateLimiter;
import com.hmdp.dto.Result;
import com.hmdp.dto.VoucherOrderDetail;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.utils.UserHolder;
import org.springframework.web.bind.annotation.GetMapping;
import com.hmdp.service.IVoucherOrderService;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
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
        VoucherOrder order = voucherOrderService.findOwnedOrder(orderId, UserHolder.getUser().getId());
        return order == null
                ? Result.fail("订单不存在或尚未入库")
                : Result.ok(new VoucherOrderDetail(order));
    }

    // 本地模拟支付入口，沿用原路由。
    @PostMapping("pay/callback/{orderId}")
    public Result payCallback(@PathVariable("orderId") Long orderId) {
        boolean success = voucherOrderService.payCallback(orderId, UserHolder.getUser().getId());
        return success ? Result.ok() : Result.fail("支付回调处理失败或订单状态已变更");
    }
}
