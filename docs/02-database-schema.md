# 02. Database Schema (PostgreSQL 16 + Flyway)

## 1. Nguyên tắc
- Tiền VND: `NUMERIC(19,0)` (đơn vị đồng), Java `BigDecimal` scale 0. Cấm FLOAT/DOUBLE.
- `ledger_entries` là dấu vết hạch toán, **append-only** (trigger chặn UPDATE/DELETE). Sửa sai bằng giao dịch `REVERSE`.
- Mỗi giao dịch có ≥ 2 ledger entries, ΣDEBIT = ΣCREDIT cùng currency (kiểm tra trong service trước commit):
  - `TRANSFER`: DEBIT ví gửi, CREDIT ví nhận.
  - `DEPOSIT`: DEBIT `EXTERNAL_CLEARING`, CREDIT ví user.
  - `WITHDRAW`: DEBIT ví user, CREDIT `EXTERNAL_CLEARING`.
- `EXTERNAL_CLEARING` là **ledger account** nội bộ (seed id `00000000-0000-0000-0000-0000000000c1`), không phải ví user, không có số dư giả.
- `wallets.balance` là balance projection, cập nhật cùng DB transaction với ledger; có `CHECK >= 0`. Chạy reconciliation để đối soát với ledger.
- `ddl-auto=validate`; schema chỉ đổi qua Flyway.

## 2. Bảng
| Migration | Bảng | Ghi chú |
|---|---|---|
| V1 | `users` | email, phone UNIQUE; role USER/ADMIN |
| V1 | `ledger_accounts` | `USER_WALLET`, `EXTERNAL_CLEARING`, `FEE` |
| V1 | `wallets` | `ledger_account_id` UNIQUE FK; `account_number` UNIQUE; `version`; không còn `is_system` |
| V1 | `transactions` | `type` TRANSFER/DEPOSIT/WITHDRAW/REVERSE; `status` PENDING/COMPLETED/FAILED/REVERSED; `from/to_wallet_id` nullable theo `CHECK` theo type; `currency`; `reversal_of_id` |
| V1 | `ledger_entries` | `ledger_account_id`, `side` DEBIT/CREDIT, `amount > 0`, `balance_after` (NULL với tài khoản nội bộ) |
| V1 | `idempotency_records` | `UNIQUE(user_id, operation, idempotency_key)`, `request_hash`, `status`, response đã lưu |
| V1 | `fraud_alerts` | `UNIQUE(transaction_id, rule_code)` |
| V2 | `refresh_tokens` | `token_hash` UNIQUE, `revoked`, `expires_at` |
| V2 | `outbox_events` | `event_id` UNIQUE, `event_version`, `attempts`, `published_at` NULL = chưa gửi |
| V2 | `processed_events` | `UNIQUE(consumer_name, event_id)` (inbox) |
| Sau (V3+) | `notifications`, `audit_logs`, `transfer_attempts` | Thêm khi cần ở Phase 3 |

## 3. Index
- `transactions(from_wallet_id, created_at DESC)`, `(to_wallet_id, created_at DESC)`, `(created_at DESC)`.
- `ledger_entries(ledger_account_id, created_at)`, `(transaction_id)`.
- `fraud_alerts(status, created_at DESC)`, `(user_id)`.
- `outbox_events(created_at) WHERE published_at IS NULL` (partial).

## 4. Chống Deadlock
Khóa ví luôn theo thứ tự `id ASC`. Khóa **từng ví một** bằng `findByIdForUpdate(id)` theo thứ tự đã sắp xếp (không dựa vào `IN ... ORDER BY` để đảm bảo thứ tự khóa). Có test đồng thời A→B và B→A ở Phase 2a.

## 5. Đối soát (test/ops)
```sql
-- Sổ cái cân: phải = 0
SELECT SUM(CASE side WHEN 'DEBIT' THEN amount ELSE -amount END) FROM ledger_entries;
-- Số dư ví khớp ledger: kết quả rỗng
SELECT w.id FROM wallets w
JOIN (SELECT ledger_account_id, SUM(CASE side WHEN 'CREDIT' THEN amount ELSE -amount END) s
      FROM ledger_entries GROUP BY 1) l ON l.ledger_account_id = w.ledger_account_id
WHERE w.balance <> l.s;
```
