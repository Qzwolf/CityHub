# CityHub · 本地生活服务平台

CityHub 提供门店浏览、探店笔记、关注互动和优惠券秒杀。当前订单链路不仅完成异步落单，还覆盖**受理查询、失败重试、人工处理、取消/退款库存回补、库存流水和状态时间线**。

**技术栈**　Java 8 · Spring Boot 2.3.12 · MyBatis-Plus · MySQL · Redis · Lua · RocketMQ · Docker Compose

## 秒杀订单怎么走

~~~text
请求抢券 → 登录校验与限流 → Redis Lua 原子预扣并记录预留
         → MySQL 受理记录 → RocketMQ 同步确认发布
         → MySQL 事务落单与扣库存 → 用户轮询或查看订单中心
         → 支付 / 超时关单 / 主动取消 / 模拟退款
         → 数据库库存流水 + Redis 幂等回补
~~~

- **受理与落单分离。** Lua 在扣减 Redis 库存、登记用户的同时写入本单预留详情。接口仍返回字符串订单号；`GET /voucher-order/{orderId}` 在落库前就能返回“已受理、投递重试中”等状态，而不是简单查询不到。
- **失败对账。** 受理状态持久化到 `tb_seckill_order_intake`。如果进程在 Lua 预扣后、写 MySQL 前退出，定时任务会从 Redis 预留恢复受理记录；如果 MQ 发布失败，则按退避策略重试。MySQL 主键和消费端状态判断保证重复发布不会重复扣库存。
- **死信与人工重试。** MQ 发布连续失败 5 次，或消费连续失败 5 次后，受理记录进入 `DEAD_LETTER`。管理员可通过受令牌保护的接口查看并复用原订单号重新投递；RocketMQ 自身也配置了消费重试次数。
- **取消、退款与再次购买。** 超时关单、主动取消待支付订单、模拟退款已支付订单，都会在同一数据库事务中修改订单状态、归还 MySQL 库存并写库存流水。事务提交后执行幂等 Lua，归还 Redis 库存并移除购买标记，失败则由定时任务继续补偿。
- **库存流水与时间线。** 每次有效扣减和归还都记录变动量、变动后余额。受理、发布、落单、支付、取消、退款和 Redis 释放都写入订单时间线。

## 本地体验

准备 JDK 8、Maven 3.9 和 Docker Compose，从仓库根目录运行。首次启动会导入示例门店、分类和优惠券。

~~~powershell
docker compose up -d --wait
foreach ($topic in 'seckill-order-topic','order-timeout-topic','cache-delete-topic') {
    docker compose exec -T broker sh mqadmin updateTopic -n nameserver:9876 -b 127.0.0.1:10911 -t $topic
}
mvn -DskipTests package
$env:CITYHUB_ADMIN_TOKEN = 'cityhub-local-admin'
java -jar target/hm-dianping-0.0.1-SNAPSHOT.jar
~~~

默认监听 `127.0.0.1:8081`。`CITYHUB_ADMIN_TOKEN` 未配置时管理接口不可用。首次创建的全量数据库已包含新表和新索引；已有旧数据库请先备份，再执行 `src/main/resources/db/upgrade-order-reliability.sql`。历史取消订单会被标记为已释放，不会再次增加旧活动的 Redis 库存。

另开 PowerShell 7.3 或更新版本验证：

~~~powershell
./scripts/order-smoke.ps1 -WaitForTimeout -AdminToken 'cityhub-local-admin'
~~~

脚本会创建测试券和测试订单，覆盖异步落单、MQ 重投、重复抢券、账号隔离、模拟支付、约一分钟延时关单、取消/退款、Redis 库存恢复、取消后再次购买、订单中心、筛选分页、时间线和管理员鉴权。

## 主要接口

以下用户接口除请求验证码和登录外，均需携带 `authorization` Token。

| 接口 | 用途 |
| --- | --- |
| `POST /voucher-order/seckill/{voucherId}` | 抢券并获取用于查询的字符串订单号 |
| `GET /voucher-order/{orderId}` | 查询自己的订单；未落库时返回受理状态，落库后同时有订单支付状态 |
| `GET /voucher-order/my?status=&state=&current=1&size=10` | 我的订单中心，可按支付状态或受理状态筛选并分页 |
| `GET /voucher-order/{orderId}/timeline` | 查询自己的订单时间线 |
| `POST /voucher-order/pay/callback/{orderId}` | 对自己的待支付订单执行模拟支付 |
| `POST /voucher-order/{orderId}/cancel` | 取消自己的待支付订单并归还名额 |
| `POST /voucher-order/{orderId}/refund` | 对自己已支付的订单执行模拟退款并归还名额 |

订单支付状态：`1` 待支付、`2` 已支付、`3` 已核销、`4` 已取消、`5` 退款中、`6` 已退款。

受理状态：`ACCEPTED` 已受理、`RETRY_PENDING` 投递重试中、`PUBLISHED` 已投递、`CREATED` 已落单、`DEAD_LETTER` 待人工处理、`RELEASE_PENDING` 名额释放中、`RELEASED` 名额已释放。

运维接口使用请求头 `X-Admin-Token`，令牌来自环境变量 `CITYHUB_ADMIN_TOKEN`：

| 接口 | 用途 |
| --- | --- |
| `GET /admin/orders/dead-letters` | 查看最近 100 条死信受理记录 |
| `POST /admin/orders/{orderId}/retry` | 重置失败计数并重新投递原订单消息 |
| `GET /admin/orders/{orderId}/stock-ledger` | 查看某订单的数据库库存变动流水 |

## 验收结果与边界

端到端脚本已验证：库存为 2 的券完成支付与超时取消后，MySQL 和 Redis 库存都恢复为 1；重新抢券并主动取消后库存再次一致；原已支付订单模拟退款后恢复为 2，退款用户仍可再次购买。订单时间线包含受理、发布、落单、支付/取消、退款和库存释放事件。单元测试还覆盖消费失败累计进入死信及管理员重试后复用原订单号重新发布。

当前支付与退款仍是演示接口，退款不连接真实支付渠道；管理员采用运维令牌而非完整用户-角色-权限体系；余额、核销和真实资金对账不在本版本范围内。设计说明见 [PORTFOLIO.md](PORTFOLIO.md)。

## 许可证

本项目采用 [MIT 许可证](LICENSE)。
