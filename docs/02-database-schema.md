# 02. Database Schema (PostgreSQL 16 + Flyway)

## 1. Nguyên tắc
- Tiền: `NUMERIC(19,4)`. Cấm FLOAT/DOUBLE.
- `ledger_entries` là nguồn sự thật, **append-only** (trigger chặn UPDATE/DELETE).
- **Mọi giao dịch sinh đúng 2 dòng ledger** (D3): 
  - `TRANSFER`: DEBIT ví gửi, CREDIT ví nhận.
  - `DEPOSIT`: DEBIT system wallet, CREDIT ví user.
  - `WITHDRAW`: DEBIT ví user, CREDIT system wallet.
- `wallets.balance` có `CHECK (balance >= 0)`. System wallet được seed số dư lớn (D4), nên `from_wallet_id`/`to_wallet_id` luôn NOT NULL.
- `spring.jpa.hibernate.ddl-auto=validate`; schema chỉ đổi qua Flyway.

## 2. Migration V1 (`V1__init_schema.sql`)
Gồm 5 bảng, giữ nguyên thiết kế đã duyệt, với các điều chỉnh sau:

| Bảng | Điều chỉnh so với bản gốc |
|---|---|
| `users` | Như bản gốc (`email`, `phone` UNIQUE, `role`, `status`) |
| `wallets` | Thêm cờ `is_system BOOLEAN NOT NULL DEFAULT FALSE`; seed 1 ví hệ thống (user riêng role `ADMIN`) |
| `transactions` | `from_wallet_id`, `to_wallet_id` **NOT NULL**; `UNIQUE(idempotency_key)` thay bằng `UNIQUE(from_wallet_id, idempotency_key)`; thêm `CHECK (from_wallet_id <> to_wallet_id)` |
| `ledger_entries` | Thêm trigger `trg_ledger_immutable` (BEFORE UPDATE OR DELETE → RAISE EXCEPTION) |
| `fraud_alerts` | Thêm `details TEXT`, `resolved_at` |

Thêm bảng ở migration **V2** (Phase 1b/3a):
- `refresh_tokens(id, user_id, token_hash UNIQUE, expires_at, revoked, created_at)`.
- `outbox_events(id UUID, aggregate_type, aggregate_id, event_type, payload JSONB, status ('PENDING','SENT','FAILED'), retry_count, created_at, sent_at)` + index `(status, created_at)`.

## 3. Index
- `wallets(account_number)` (đã UNIQUE).
- `transactions(from_wallet_id, created_at DESC)`, `transactions(to_wallet_id, created_at DESC)`, `transactions(created_at DESC)`.
- `ledger_entries(wallet_id, created_at DESC)`, `ledger_entries(transaction_id)`.
- `fraud_alerts(status, created_at DESC)`, `fraud_alerts(user_id)`.
- `outbox_events(status, created_at)`.

## 4. Chống Deadlock
Khóa ví luôn theo thứ tự `id ASC`. Phương án chính:
```java
@Lock(LockModeType.PESSIMISTIC_WRITE)
@Query("SELECT w FROM Wallet w WHERE w.id IN :ids ORDER BY w.id ASC")
List<Wallet> lockAllByIdInOrderByIdAsc(@Param("ids") List<UUID> ids);
```
Phương án dự phòng (nếu test cho thấy thứ tự khóa không đảm bảo): khóa từng ví bằng `findByIdForUpdate(id)` theo thứ tự `id` tăng dần.

## 5. Kiểm tra tính cân bằng sổ cái (dùng trong test/ops)
```sql
SELECT SUM(CASE entry_type WHEN 'DEBIT' THEN amount ELSE -amount END) FROM ledger_entries; -- phải = 0
```
