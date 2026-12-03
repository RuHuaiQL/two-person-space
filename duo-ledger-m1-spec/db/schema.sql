-- DuoLedger PostgreSQL 16 Schema (Phase 1 MVP + Extensible Shared Space Base)
CREATE EXTENSION IF NOT EXISTS "pgcrypto";

-- ============================================================
-- 1. 通用双人空间底座（后续拓展待办、纪念日等模块直接复用）
-- ============================================================
CREATE TABLE spaces (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name        VARCHAR(80) NOT NULL DEFAULT '我们的账本',
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE users (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    space_id      UUID NOT NULL REFERENCES spaces(id) ON DELETE CASCADE,
    username      VARCHAR(40) NOT NULL UNIQUE,
    display_name  VARCHAR(40) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    device_brand  VARCHAR(40),
    is_active     BOOLEAN NOT NULL DEFAULT TRUE,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- ============================================================
-- 2. 记账模块核心表（/api/v1/ledger/*）
-- ============================================================
CREATE TABLE categories (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    space_id    UUID NOT NULL REFERENCES spaces(id) ON DELETE CASCADE,
    name        VARCHAR(40) NOT NULL,
    direction   VARCHAR(16) NOT NULL CHECK (direction IN ('expense', 'income', 'transfer')),
    icon        VARCHAR(40),
    color       VARCHAR(16),
    is_system   BOOLEAN NOT NULL DEFAULT FALSE,
    sort_order  INTEGER NOT NULL DEFAULT 100,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (space_id, name, direction)
);

CREATE TABLE transactions (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    space_id        UUID NOT NULL REFERENCES spaces(id) ON DELETE CASCADE,
    user_id         UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    amount_cents    BIGINT NOT NULL CHECK (amount_cents > 0),
    currency        VARCHAR(3) NOT NULL DEFAULT 'CNY',
    direction       VARCHAR(16) NOT NULL CHECK (direction IN ('expense', 'income', 'transfer')),
    category_id     UUID REFERENCES categories(id) ON DELETE SET NULL,
    merchant        VARCHAR(120),
    account_name    VARCHAR(80),
    card_last4      VARCHAR(8),
    source_channels JSONB NOT NULL DEFAULT '[]'::jsonb,
    classify_source VARCHAR(16) CHECK (classify_source IN ('rule', 'ai', 'manual')),
    visibility      VARCHAR(16) NOT NULL DEFAULT 'shared' CHECK (visibility IN ('shared', 'private')),
    note            TEXT,
    is_manual       BOOLEAN NOT NULL DEFAULT FALSE,
    is_ignored      BOOLEAN NOT NULL DEFAULT FALSE,
    occurred_at     TIMESTAMPTZ NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- 用于 30 秒跨渠道去重查询与时间范围统计的高频索引
CREATE INDEX idx_tx_dedup_lookup
    ON transactions (user_id, amount_cents, direction, occurred_at)
    WHERE is_ignored = FALSE;

CREATE INDEX idx_tx_space_occurred
    ON transactions (space_id, occurred_at DESC);

CREATE INDEX idx_tx_space_user_occurred
    ON transactions (space_id, user_id, occurred_at DESC);

CREATE INDEX idx_tx_category
    ON transactions (category_id);

-- 原始通知与短信留痕表（保障幂等性与后续规则升级重跑）
CREATE TABLE raw_events (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    space_id        UUID NOT NULL REFERENCES spaces(id) ON DELETE CASCADE,
    user_id         UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    client_event_id UUID NOT NULL,
    source_type     VARCHAR(16) NOT NULL CHECK (source_type IN ('notification', 'sms')),
    source_channel  VARCHAR(32),
    package_name    VARCHAR(120),
    sender          VARCHAR(120),
    raw_text        TEXT NOT NULL,
    parse_status    VARCHAR(16) NOT NULL CHECK (parse_status IN ('parsed', 'merged', 'ignored', 'failed')),
    parse_error     TEXT,
    transaction_id  UUID REFERENCES transactions(id) ON DELETE SET NULL,
    captured_at     TIMESTAMPTZ NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (user_id, client_event_id)
);

CREATE INDEX idx_raw_events_tx ON raw_events (transaction_id);
CREATE INDEX idx_raw_events_status ON raw_events (parse_status, created_at DESC);

-- 关键词自动分类规则表（后端可在不重启的情况下扩充商户映射）
CREATE TABLE category_rules (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    space_id     UUID NOT NULL REFERENCES spaces(id) ON DELETE CASCADE,
    keyword      VARCHAR(80) NOT NULL,
    category_id  UUID NOT NULL REFERENCES categories(id) ON DELETE CASCADE,
    priority     INTEGER NOT NULL DEFAULT 100,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (space_id, keyword)
);

-- ============================================================
-- 3. 初始化默认空间与系统分类（后端启动引导脚本可复用此逻辑）
-- ============================================================
DO $$
DECLARE
    v_space_id UUID;
BEGIN
    INSERT INTO spaces (name) VALUES ('双人共享账本') RETURNING id INTO v_space_id;

    INSERT INTO categories (space_id, name, direction, icon, color, is_system, sort_order) VALUES
        (v_space_id, '餐饮',     'expense',  'utensils',    '#EF4444', TRUE, 10),
        (v_space_id, '日用',     'expense',  'shopping-bag','#F59E0B', TRUE, 20),
        (v_space_id, '交通',     'expense',  'car',         '#3B82F6', TRUE, 30),
        (v_space_id, '购物',     'expense',  'tag',         '#EC4899', TRUE, 40),
        (v_space_id, '居家水电', 'expense',  'home',        '#10B981', TRUE, 50),
        (v_space_id, '医疗健康', 'expense',  'heart-pulse', '#14B8A6', TRUE, 60),
        (v_space_id, '娱乐休闲', 'expense',  'gamepad',     '#8B5CF6', TRUE, 70),
        (v_space_id, '人情往来', 'expense',  'gift',        '#F97316', TRUE, 80),
        (v_space_id, '其他',     'expense',  'more',        '#64748B', TRUE, 99),
        (v_space_id, '工资收入', 'income',   'wallet',      '#16A34A', TRUE, 10),
        (v_space_id, '其他收入', 'income',   'plus-circle', '#22C55E', TRUE, 99),
        (v_space_id, '转账还款', 'transfer', 'repeat',      '#6366F1', TRUE, 10);
END $$;
