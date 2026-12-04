# CityHub · 本地生活服务平台

CityHub 提供门店浏览、探店笔记、关注互动和优惠券秒杀。这个版本重点解决一个订单问题：**抢券请求已经受理，用户怎么查到结果，消息重投又怎么避免重复扣库存？**

**技术栈**　Java 8 · Spring Boot 2.3.12 · MyBatis-Plus · MySQL · Redis · Lua · RocketMQ · Docker Compose

## 秒杀订单怎么走

~~~text
请求抢券 → 登录校验与限流 → Redis Lua 预扣库存
           → RocketMQ 投递 → MySQL 事务落单 → 用户轮询订单
                                   └→ 延时检查 → 关闭未支付订单
~~~

- **受理与落单。** Redis Lua 在一次执行中检查库存和购买记录，再预扣库存。受理接口返回字符串订单号，客户端可以凭订单号查询自己的订单，避免长整数在浏览器里丢失精度。
- **重投与幂等。** 消费者用订单 ID 识别已经处理的消息，订单入库和条件扣库存放在同一个 MySQL 事务里。联合唯一索引限制同一用户对同一张券重复建单。
- **支付与超时。** 模拟支付校验订单归属。支付和关单都要求订单处于待支付状态。关单成功后，在同一事务里恢复 MySQL 库存。

## 本地体验

准备 JDK 8、Maven 3.9 和 Docker Compose，从仓库根目录运行。首次启动会导入示例门店、分类和优惠券。

~~~powershell
docker compose up -d --wait
foreach ($topic in 'seckill-order-topic','order-timeout-topic','cache-delete-topic') {
    docker compose exec -T broker sh mqadmin updateTopic -n nameserver:9876 -b 127.0.0.1:10911 -t $topic
}
mvn -DskipTests package
java -jar target/hm-dianping-0.0.1-SNAPSHOT.jar
~~~

默认监听 `127.0.0.1:8081`。另开 PowerShell 7.3 或更新版本运行验证脚本：

~~~powershell
./scripts/order-smoke.ps1 -WaitForTimeout
~~~

| 接口 | 用途 |
| --- | --- |
| `POST /voucher-order/seckill/{voucherId}` | 抢券并获取用于轮询的订单号 |
| `GET /voucher-order/{orderId}` | 查询自己的订单。状态 1 为待支付、2 为已支付、4 为已取消 |
| `POST /voucher-order/pay/callback/{orderId}` | 对自己的待支付订单执行模拟支付 |

## 验收结果与边界

本地验证中，库存为 2 的券生成两笔订单。一笔支付，一笔超时取消，MySQL 最终库存为 1。同一条下单消息重投后，数据库库存没有被再次扣减。验证脚本也覆盖重复抢券和跨账号访问。

Redis 预扣与 RocketMQ 投递之间仍需补充失败对账。当前超时关单恢复 MySQL 库存，Redis 可售库存回补仍待接入。详情见[项目设计与面试笔记](PORTFOLIO.md)。

## 来源与许可

项目参考黑马点评课程，使用 [Xiaoc7r/CityHub](https://github.com/Xiaoc7r/CityHub) 提供的开源基础代码。保留原 [MIT 许可证](LICENSE)。
