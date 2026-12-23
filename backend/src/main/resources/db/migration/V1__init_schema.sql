-- V1: schema khởi tạo (xem docs/02-database-schema.md)
-- Tiền VND lưu NUMERIC(19,0) (đơn vị đồng). Ledger append-only, double-entry.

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

-- Tài khoản kế toán tham gia hạch toán (ví user hoặc tài khoản nội bộ)
CREATE TABLE ledger_accounts (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    account_type VARCHAR(30) NOT NULL CHECK (account_type IN ('USER_WALLET', 'EXTERNAL_CLEARING', 'FEE')),
    currency     VARCHAR(3)  NOT NULL DEFAULT 'VND',
    name         VARCHAR(100) NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE wallets (
    id                UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id           UUID          NOT NULL UNIQUE REFERENCES users (id),
    ledger_account_id UUID          NOT NULL UNIQUE REFERENCES ledger_accounts (id),
    account_number    VARCHAR(10)   NOT NULL UNIQUE,
    balance           NUMERIC(19, 0) NOT NULL DEFAULT 0 CHECK (balance >= 0),
    currency          VARCHAR(3)    NOT NULL DEFAULT 'VND',
    status            VARCHAR(20)   NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'FROZEN')),
    version           BIGINT        NOT NULL DEFAULT 0,
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ   NOT NULL DEFAULT now()
);

-- Header giao dịch. DEPOSIT: from NULL; WITHDRAW: to NULL (phía kia là EXTERNAL_CLEARING)
CREATE TABLE transactions (
    id                UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    reference_code    VARCHAR(30)    NOT NULL UNIQUE,
    type              VARCHAR(20)    NOT NULL CHECK (type IN ('TRANSFER', 'DEPOSIT', 'WITHDRAW', 'REVERSE')),
    status            VARCHAR(20)    NOT NULL DEFAULT 'COMPLETED'
                          CHECK (status IN ('PENDING', 'COMPLETED', 'FAILED', 'REVERSED')),
    from_wallet_id    UUID           REFERENCES wallets (id),
    to_wallet_id      UUID           REFERENCES wallets (id),
    amount            NUMERIC(19, 0) NOT NULL CHECK (amount > 0),
    currency          VARCHAR(3)     NOT NULL DEFAULT 'VND',
    description       VARCHAR(255),
    reversal_of_id    UUID           REFERENCES transactions (id),
    created_at        TIMESTAMPTZ    NOT NULL DEFAULT now(),
    CONSTRAINT ck_tx_wallets_by_type CHECK (
        (type = 'TRANSFER' AND from_wallet_id IS NOT NULL AND to_wallet_id IS NOT NULL
                           AND from_wallet_id <> to_wallet_id)
     OR (type = 'DEPOSIT'  AND from_wallet_id IS NULL AND to_wallet_id IS NOT NULL)
     OR (type = 'WITHDRAW' AND from_wallet_id IS NOT NULL AND to_wallet_id IS NULL)
     OR (type = 'REVERSE')
    )
);

CREATE TABLE ledger_entries (
    id                UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    transaction_id    UUID           NOT NULL REFERENCES transactions (id),
    ledger_account_id UUID           NOT NULL REFERENCES ledger_accounts (id),
    side              VARCHAR(6)     NOT NULL CHECK (side IN ('DEBIT', 'CREDIT')),
    amount            NUMERIC(19, 0) NOT NULL CHECK (amount > 0),
    currency          VARCHAR(3)     NOT NULL DEFAULT 'VND',
    balance_after     NUMERIC(19, 0) CHECK (balance_after >= 0), -- NULL với tài khoản nội bộ
    created_at        TIMESTAMPTZ    NOT NULL DEFAULT now()
);

-- Chống thực hiện trùng: phạm vi user + operation + key (DB là nguồn bảo vệ cuối, Redis chỉ là fast path)
CREATE TABLE idempotency_records (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id         UUID         NOT NULL REFERENCES users (id),
    operation       VARCHAR(30)  NOT NULL,
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash    VARCHAR(64)  NOT NULL,
    status          VARCHAR(20)  NOT NULL DEFAULT 'PROCESSING' CHECK (status IN ('PROCESSING', 'COMPLETED')),
    transaction_id  UUID         REFERENCES transactions (id),
    response_status INT,
    response_body   JSONB,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_idem_user_op_key UNIQUE (user_id, operation, idempotency_key)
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
    resolved_at    TIMESTAMPTZ,
    CONSTRAINT uq_fraud_tx_rule UNIQUE (transaction_id, rule_code)
);

-- Index
CREATE INDEX idx_tx_from_created   ON transactions (from_wallet_id, created_at DESC);
CREATE INDEX idx_tx_to_created     ON transactions (to_wallet_id, created_at DESC);
CREATE INDEX idx_tx_created        ON transactions (created_at DESC);
CREATE INDEX idx_ledger_account    ON ledger_entries (ledger_account_id, created_at);
CREATE INDEX idx_ledger_tx         ON ledger_entries (transaction_id);
CREATE INDEX idx_fraud_status      ON fraud_alerts (status, created_at DESC);
CREATE INDEX idx_fraud_user        ON fraud_alerts (user_id);

-- Ledger append-only (ADR-003)
CREATE FUNCTION fn_ledger_immutable() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'ledger_entries là append-only: không cho phép % ', TG_OP;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_ledger_immutable
    BEFORE UPDATE OR DELETE ON ledger_entries
    FOR EACH ROW EXECUTE FUNCTION fn_ledger_immutable();

-- Tài khoản kế toán nguồn tiền bên ngoài (mô phỏng). Không phải ví user, không có số dư.
INSERT INTO ledger_accounts (id, account_type, name)
VALUES ('00000000-0000-0000-0000-0000000000c1', 'EXTERNAL_CLEARING', 'External Clearing (sandbox)');
