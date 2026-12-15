-- 适用于已经执行过 upgrade-voucher-order.sql 的旧数据库。执行前请备份。
-- 1. 已取消/已退款订单不再占用一人一单约束，但同一用户对同一券仍只能有一笔有效订单。
ALTER TABLE tb_voucher_order
    DROP INDEX uk_voucher_order_user_voucher,
    ADD COLUMN active_voucher_id BIGINT UNSIGNED
        GENERATED ALWAYS AS (IF(status IN (1, 2, 3, 5), voucher_id, NULL)) STORED,
    ADD UNIQUE KEY uk_voucher_order_active (user_id, active_voucher_id);

CREATE TABLE tb_seckill_order_intake (
    id BIGINT NOT NULL,
    user_id BIGINT UNSIGNED NOT NULL,
    voucher_id BIGINT UNSIGNED NOT NULL,
    state VARCHAR(24) NOT NULL,
    retry_count INT UNSIGNED NOT NULL DEFAULT 0,
    consume_failures INT UNSIGNED NOT NULL DEFAULT 0,
    next_retry_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_error VARCHAR(512) NULL,
    redis_released TINYINT(1) NOT NULL DEFAULT 0,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_intake_retry (state, next_retry_time),
    KEY idx_intake_user (user_id, create_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci;

CREATE TABLE tb_seckill_stock_ledger (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    voucher_id BIGINT UNSIGNED NOT NULL,
    order_id BIGINT NOT NULL,
    change_type VARCHAR(32) NOT NULL,
    stock_delta INT NOT NULL,
    balance_after INT NOT NULL,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_stock_ledger_order_change (order_id, change_type),
    KEY idx_stock_ledger_voucher (voucher_id, create_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci;

CREATE TABLE tb_voucher_order_event (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    order_id BIGINT NOT NULL,
    event_type VARCHAR(32) NOT NULL,
    description VARCHAR(255) NOT NULL,
    create_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_order_event_type (order_id, event_type),
    KEY idx_order_event_order (order_id, create_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci;

-- 2. 为历史订单补齐受理记录。旧版本的关单没有回补 Redis，因此历史取消单直接标记为已释放。
INSERT IGNORE INTO tb_seckill_order_intake
    (id, user_id, voucher_id, state, retry_count, consume_failures, next_retry_time,
     redis_released, create_time, update_time)
SELECT id, user_id, voucher_id,
       IF(status = 4, 'RELEASED', 'CREATED'),
       0, 0, NOW(), IF(status = 4, 1, 0), create_time, update_time
FROM tb_voucher_order;

INSERT IGNORE INTO tb_voucher_order_event (order_id, event_type, description, create_time)
SELECT id, 'ORDER_CREATED', '历史订单已落单', create_time FROM tb_voucher_order;
