-- V1: schema khởi tạo (xem docs/02-database-schema.md)

CREATE TABLE users (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    email         VARCHAR(255) NOT NULL UNIQUE,
    phone         VARCHAR(20)  NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    full_name     VARCHAR(150) NOT NULL,
    role          VARCHAR(20)  NOT NULL DEFAULT 'USER' CHECK (role IN ('USER', 'ADMIN')),
    status        VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'LOCKED')),
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE wallets (
    id             UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id        UUID           NOT NULL UNIQUE REFERENCES users (id),
    account_number VARCHAR(10)    NOT NULL UNIQUE,
    balance        NUMERIC(19, 4) NOT NULL DEFAULT 0 CHECK (balance >= 0),
    currency       VARCHAR(3)     NOT NULL DEFAULT 'VND',
    status         VARCHAR(20)    NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'FROZEN')),
    is_system      BOOLEAN        NOT NULL DEFAULT FALSE,
    version        BIGINT         NOT NULL DEFAULT 0,
    created_at     TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_at     TIMESTAMPTZ    NOT NULL DEFAULT now()
);

CREATE TABLE transactions (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    reference_code  VARCHAR(30)    NOT NULL UNIQUE,
    from_wallet_id  UUID           NOT NULL REFERENCES wallets (id),
    to_wallet_id    UUID           NOT NULL REFERENCES wallets (id),
    amount          NUMERIC(19, 4) NOT NULL CHECK (amount > 0),
    type            VARCHAR(20)    NOT NULL CHECK (type IN ('TRANSFER', 'DEPOSIT', 'WITHDRAW')),
    status          VARCHAR(20)    NOT NULL DEFAULT 'SUCCESS' CHECK (status IN ('PENDING', 'SUCCESS', 'FAILED')),
    description     VARCHAR(255),
    idempotency_key VARCHAR(100)   NOT NULL,
    created_at      TIMESTAMPTZ    NOT NULL DEFAULT now(),
    CONSTRAINT uq_tx_from_wallet_idem UNIQUE (from_wallet_id, idempotency_key),
    CONSTRAINT ck_tx_wallets_differ CHECK (from_wallet_id <> to_wallet_id)
);

CREATE TABLE ledger_entries (
    id             UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    transaction_id UUID           NOT NULL REFERENCES transactions (id),
    wallet_id      UUID           NOT NULL REFERENCES wallets (id),
    entry_type     VARCHAR(10)    NOT NULL CHECK (entry_type IN ('DEBIT', 'CREDIT')),
    amount         NUMERIC(19, 4) NOT NULL CHECK (amount > 0),
    balance_after  NUMERIC(19, 4) NOT NULL CHECK (balance_after >= 0),
    created_at     TIMESTAMPTZ    NOT NULL DEFAULT now()
);

CREATE TABLE fraud_alerts (
    id             UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    transaction_id UUID         REFERENCES transactions (id),
    user_id        UUID         NOT NULL REFERENCES users (id),
    rule_code      VARCHAR(30)  NOT NULL CHECK (rule_code IN ('HIGH_AMOUNT', 'RAPID_TRANSFERS')),
    severity       VARCHAR(10)  NOT NULL CHECK (severity IN ('LOW', 'MEDIUM', 'HIGH')),
    status         VARCHAR(20)  NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'RESOLVED', 'IGNORED')),
    details        TEXT,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    resolved_at    TIMESTAMPTZ
);

-- Index
CREATE INDEX idx_tx_from_created   ON transactions (from_wallet_id, created_at DESC);
CREATE INDEX idx_tx_to_created     ON transactions (to_wallet_id, created_at DESC);
CREATE INDEX idx_tx_created        ON transactions (created_at DESC);
CREATE INDEX idx_ledger_wallet     ON ledger_entries (wallet_id, created_at DESC);
CREATE INDEX idx_ledger_tx         ON ledger_entries (transaction_id);
CREATE INDEX idx_fraud_status      ON fraud_alerts (status, created_at DESC);
CREATE INDEX idx_fraud_user        ON fraud_alerts (user_id);

-- Ledger append-only (D8)
CREATE FUNCTION fn_ledger_immutable() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'ledger_entries là append-only: không cho phép % ', TG_OP;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_ledger_immutable
    BEFORE UPDATE OR DELETE ON ledger_entries
    FOR EACH ROW EXECUTE FUNCTION fn_ledger_immutable();

-- Seed system wallet (D3, D4): user ADMIN riêng, không thể đăng nhập (hash không hợp lệ)
INSERT INTO users (id, email, phone, password_hash, full_name, role, status)
VALUES ('00000000-0000-0000-0000-000000000001', 'system@fincore.internal', '0000000000',
        '!DISABLED!', 'FinCore System', 'ADMIN', 'ACTIVE');

INSERT INTO wallets (id, user_id, account_number, balance, is_system)
VALUES ('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000001',
        '0000000000', 100000000000000.0000, TRUE);
