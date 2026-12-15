-- FlashMall AI 核心数据库表结构 (MySQL 8 / H2 MySQL 模式兼容)
CREATE TABLE IF NOT EXISTS t_user (
    id BIGINT NOT NULL AUTO_INCREMENT,
    username VARCHAR(64) NOT NULL,
    password_hash VARCHAR(128) NOT NULL,
    nickname VARCHAR(64) NOT NULL,
    preference_profile TEXT,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_username (username)
);

CREATE TABLE IF NOT EXISTS t_seckill_item (
    id BIGINT NOT NULL AUTO_INCREMENT,
    spu_code VARCHAR(32) NOT NULL,
    title VARCHAR(160) NOT NULL,
    brand VARCHAR(64) NOT NULL,
    category VARCHAR(64) NOT NULL,
    gender VARCHAR(16) NOT NULL DEFAULT 'UNISEX',
    color VARCHAR(32) NOT NULL,
    size_list VARCHAR(64) NOT NULL,
    tags VARCHAR(255) NOT NULL,
    description VARCHAR(500) NOT NULL,
    orig_price DECIMAL(10, 2) NOT NULL,
    seckill_price DECIMAL(10, 2) NOT NULL,
    stock INT NOT NULL DEFAULT 0,
    sale_count INT NOT NULL DEFAULT 0,
    start_time DATETIME NOT NULL,
    end_time DATETIME NOT NULL,
    version INT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_spu_code (spu_code),
    KEY idx_category_gender_price (category, gender, seckill_price)
);

CREATE TABLE IF NOT EXISTS t_seckill_order (
    id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    item_id BIGINT NOT NULL,
    item_title VARCHAR(160) NOT NULL,
    pay_amount DECIMAL(10, 2) NOT NULL,
    coupon_id BIGINT DEFAULT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'CREATED',
    active_flag BIGINT NOT NULL DEFAULT 0,
    trace_id VARCHAR(64) DEFAULT NULL,
    expire_time DATETIME NOT NULL,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_item_active (user_id, item_id, active_flag),
    KEY idx_status_expire (status, expire_time)
);

CREATE TABLE IF NOT EXISTS t_coupon (
    id BIGINT NOT NULL AUTO_INCREMENT,
    name VARCHAR(128) NOT NULL,
    type VARCHAR(24) NOT NULL,
    category_scope VARCHAR(64) NOT NULL DEFAULT 'ALL',
    threshold_amount DECIMAL(10, 2) NOT NULL DEFAULT 0.00,
    discount_value DECIMAL(10, 2) NOT NULL,
    stackable TINYINT NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS t_user_coupon (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    coupon_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'UNUSED',
    expire_time DATETIME NOT NULL,
    PRIMARY KEY (id),
    KEY idx_user_status (user_id, status)
);

CREATE TABLE IF NOT EXISTS t_chat_session (
    id VARCHAR(64) NOT NULL,
    user_id BIGINT NOT NULL,
    rolling_summary TEXT,
    turn_count INT NOT NULL DEFAULT 0,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_user_update (user_id, update_time)
);

CREATE TABLE IF NOT EXISTS t_chat_message (
    id BIGINT NOT NULL AUTO_INCREMENT,
    session_id VARCHAR(64) NOT NULL,
    role VARCHAR(16) NOT NULL,
    content TEXT NOT NULL,
    tool_trace TEXT,
    latency_ms INT NOT NULL DEFAULT 0,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_session_time (session_id, create_time)
);

CREATE TABLE IF NOT EXISTS t_dead_letter (
    id BIGINT NOT NULL AUTO_INCREMENT,
    stream_msg_id VARCHAR(64) NOT NULL,
    payload TEXT NOT NULL,
    error_reason VARCHAR(500) NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING_REVIEW',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
);
