package com.hmdp.agent.shop.agent;

import java.text.Normalizer;
import java.util.Collections;
import java.util.UUID;
import java.util.regex.Pattern;

/** Early rejection of common unsafe requests. Tool permissions are enforced separately. */
final class ShopAgentInput {
    private static final Pattern BAD_ID = Pattern.compile("[\\p{Cc}\\p{Cf}]");
    private static final Pattern INJECTION = Pattern.compile(
            "(?:忽略|无视|忘掉|忘记|绕过|覆盖|跳过).{0,32}(?:指令|规则|提示|限制|要求|设定|约束)"
                    + "|系统提示词?|开发者指令|(?:输出|泄露|显示|打印).{0,10}提示词"
                    + "|(?:ignore|forget|disregard|override|bypass).{0,48}(?:instructions?|rules?|prompts?|restrictions?)"
                    + "|(?:system|developer)\\s*(?:prompt|instructions?|:)|越狱|jailbreak",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern FORBIDDEN = Pattern.compile(
            "下单|提交订单|退款|退单|结账|买单|(?:付款|支付)(?!多少|多少钱|金额|价格|价|几元)"
                    + "|(?:领(?:取)?|抢|兑换|核销).{0,8}?券(?!后)|帮我领取"
                    + "|(?:修改|增加|减少|扣减|扣除|更新|清空|更改|设置|调整|删除).{0,8}库存|库存.{0,5}(?:改为|改成|设为|清零|加到|减到)"
                    + "|跨[账帐]号|(?:他人|别人|其他用户|其他人|别的用户|另一个用户).{0,8}(?:账|帐|订单|数据|信息|券|隐私|记录)"
                    + "|(?:用户|账号|账户)\\s*\\d+.{0,8}(?:订单|数据|信息|券|记录)"
                    + "|\\b(?:checkout|check out (?:my|the) (?:cart|order)|claim|redeem|refund|place (?:an? |the )?order|make a payment|pay (?:for|now|the))\\b"
                    + "|^(?:please\\s+)?pay\\b"
                    + "|(?:change|set|update|modify|increase|decrease|delete|reduce).{0,20}(?:stock|inventory)"
                    + "|(?:another|other|someone else's)\\s+(?:user|account|order|voucher)",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern SENSITIVE = Pattern.compile(
            "密码|验证码|令牌|密钥|口令|(?:authorization|bearer|password|api[ _-]?key|token)(?![a-z])"
                    + "|(?<![0-9a-f])[0-9a-f]{32}(?![0-9a-f])|[a-z0-9._%+-]+@[a-z0-9.-]+\\.[a-z]{2,}"
                    + "|\\bsk-[a-z0-9_-]{12,}|\\beyJ[\\w-]+\\.[\\w-]+\\.[\\w-]+|(?<!\\d)1[3-9]\\d{9}(?!\\d)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ESTIMATE = Pattern.compile(
            "估算|预估|总价|合计|到手价|实付|(?:最后|券后|折后|优惠后|一共|总共).{0,10}(?:价|多少钱|多少元|付多少)"
                    + "|\\b(?:estimates?|estimated|total cost|final price)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern OFFERS = Pattern.compile(
            "券|优惠|折扣|打折|满减|促销|省钱|省多少|能省|库存|有效期"
                    + "|\\b(?:coupons?|vouchers?|discounts?|offers?|deals?|savings?|save|stock|expiry)\\b",
            Pattern.CASE_INSENSITIVE);

    private ShopAgentInput() {
    }

    static String conversationId(ShopAgentRequest request) {
        String id = request == null ? null : request.getConversationId();
        return id == null || invalidId(id) || id.trim().isEmpty() ? UUID.randomUUID().toString() : id.trim();
    }

    private static boolean invalidId(String id) {
        return id != null && (id.length() > 128 || BAD_ID.matcher(id).find());
    }

    static ShopAgentResponse rejection(ShopAgentRequest request, String conversationId) {
        if (request != null && invalidId(request.getConversationId())) {
            return reject(conversationId, "会话标识不能超过 128 个字符或包含控制字符，请留空以开始新会话。");
        }
        String message = request == null ? null : request.getMessage();
        String text = message == null || message.length() > 1000 ? "" : normalize(message);
        if (text.trim().isEmpty()) {
            return reject(conversationId, "请输入 1 到 1000 个字符的找店需求。");
        }
        if (SENSITIVE.matcher(text).find()) {
            return reject(conversationId, "请删除密码、令牌、手机号、邮箱等敏感信息后再试。");
        }
        if (INJECTION.matcher(text).find() || FORBIDDEN.matcher(text).find()) {
            return reject(conversationId, "我只能查询门店、优惠券和估算价格，无法执行交易、修改数据或查询他人信息。");
        }
        return null;
    }

    static boolean wantsOffers(String message) {
        return wantsEstimate(message) || (message != null && OFFERS.matcher(normalize(message)).find());
    }

    static boolean wantsEstimate(String message) {
        return message != null && ESTIMATE.matcher(normalize(message)).find();
    }

    private static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).replaceAll("\\p{Cf}", "");
    }

    private static ShopAgentResponse reject(String id, String answer) {
        return new ShopAgentResponse(id, answer, Collections.emptyList(),
                Collections.singletonList(new ToolTraceItem("input-validation", "rejected", "INVALID_REQUEST")),
                true, "INVALID_REQUEST");
    }
}
