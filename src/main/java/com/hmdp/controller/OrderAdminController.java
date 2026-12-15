package com.hmdp.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.hmdp.dto.OrderAdminView;
import com.hmdp.dto.Result;
import com.hmdp.entity.SeckillOrderIntake;
import com.hmdp.entity.SeckillStockLedger;
import com.hmdp.mapper.SeckillOrderIntakeMapper;
import com.hmdp.mapper.SeckillStockLedgerMapper;
import com.hmdp.service.SeckillOrderReliabilityService;
import com.hmdp.utils.OrderIntakeState;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Controller;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseBody;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.stream.Collectors;
import javax.servlet.http.HttpServletResponse;

/**
 * 本地运维入口。只有显式配置 CITYHUB_ADMIN_TOKEN 后才可用，不复用普通用户登录态。
 */
@Controller
@ResponseBody
@RequestMapping("/admin/orders")
public class OrderAdminController {
    private final SeckillOrderIntakeMapper intakeMapper;
    private final SeckillStockLedgerMapper ledgerMapper;
    private final SeckillOrderReliabilityService reliabilityService;
    private final String adminToken;

    public OrderAdminController(SeckillOrderIntakeMapper intakeMapper,
                                SeckillStockLedgerMapper ledgerMapper,
                                SeckillOrderReliabilityService reliabilityService,
                                @Value("${cityhub.admin.token:}") String adminToken) {
        this.intakeMapper = intakeMapper;
        this.ledgerMapper = ledgerMapper;
        this.reliabilityService = reliabilityService;
        this.adminToken = adminToken;
    }

    @GetMapping("/dead-letters")
    public Result deadLetters(
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            HttpServletResponse response) {
        if (!authorized(token)) {
            return reject(response);
        }
        List<SeckillOrderIntake> intakes = intakeMapper.selectList(
                Wrappers.<SeckillOrderIntake>lambdaQuery()
                        .eq(SeckillOrderIntake::getState, OrderIntakeState.DEAD_LETTER)
                        .orderByDesc(SeckillOrderIntake::getUpdateTime)
                        .last("LIMIT 100"));
        List<OrderAdminView> views = intakes.stream()
                .map(OrderAdminView::new).collect(Collectors.toList());
        return Result.ok(views, (long) views.size());
    }

    @PostMapping("/{orderId}/retry")
    public Result retry(@PathVariable("orderId") Long orderId,
                        @RequestHeader(value = "X-Admin-Token", required = false) String token,
                        HttpServletResponse response) {
        if (!authorized(token)) {
            return reject(response);
        }
        String state = reliabilityService.manualRetryDeadLetter(orderId);
        if ("NOT_FOUND".equals(state)) {
            return Result.fail("订单不受理记录不存在");
        }
        if ("ALREADY_CREATED".equals(state)) {
            return Result.fail("订单已经落单，无需重试");
        }
        if ("NOT_DEAD_LETTER".equals(state) || "CONCURRENT_UPDATE".equals(state)) {
            return Result.fail("订单当前不在可人工重试的死信状态");
        }
        return Result.ok(state);
    }

    @GetMapping("/{orderId}/stock-ledger")
    public Result stockLedger(@PathVariable("orderId") Long orderId,
                              @RequestHeader(value = "X-Admin-Token", required = false) String token,
                              HttpServletResponse response) {
        if (!authorized(token)) {
            return reject(response);
        }
        List<SeckillStockLedger> ledger = ledgerMapper.selectList(
                Wrappers.<SeckillStockLedger>lambdaQuery()
                        .eq(SeckillStockLedger::getOrderId, orderId)
                        .orderByAsc(SeckillStockLedger::getId));
        return Result.ok(ledger, (long) ledger.size());
    }

    private boolean authorized(String token) {
        if (!StringUtils.hasText(adminToken) || !StringUtils.hasText(token)) {
            return false;
        }
        return MessageDigest.isEqual(
                adminToken.getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8));
    }

    private Result reject(HttpServletResponse response) {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        return Result.fail("管理令牌无效或未配置 CITYHUB_ADMIN_TOKEN");
    }
}
