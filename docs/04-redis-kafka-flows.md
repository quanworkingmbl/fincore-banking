# 04. Redis & Kafka Flows

## 1. Redis keys
| Key | Kiểu / TTL | Mục đích |
|---|---|---|
| `rl:{operation}:{userId}` | counter, 60s | Rate limit 10 req/phút (INCR + EXPIRE) |
| `idem:{userId}:{operation}:{key}` | string JSON, 24h | Fast path: `PROCESSING` hoặc kết quả đã lưu |
| `otp:challenge:{challengeId}` | hash `{userId, codeHash, ctxHash, attempts, status}`, 60s | OTP gắn hash(user + toAccount + amount + challenge) |
| `fraud:transfer:{userId}` | sorted set, 60s | Sliding window đếm giao dịch |

**Không cache số dư** (ADR-007): số dư luôn đọc từ PostgreSQL.

## 2. Idempotency (DB-first, ADR-005)
Phạm vi `user + operation + key`. `request_hash` = hash các trường chuẩn hóa (receiver, amount, currency, description), không chứa OTP.
1. Redis fast path (tùy chọn): `SET idem:... PROCESSING NX EX 60`.
2. Trong `@Transactional`: INSERT `idempotency_records` (UNIQUE là chốt cuối). Vi phạm unique → đọc record cũ:
   - hash giống + `COMPLETED` → trả response đã lưu, không trừ tiền;
   - hash giống + `PROCESSING` → 409 `DUPLICATE_REQUEST_IN_PROGRESS`;
   - hash khác → 409 `IDEMPOTENCY_KEY_CONFLICT`.
3. Cùng transaction nghiệp vụ: lưu response vào record, `status=COMPLETED`.
4. Redis mất dữ liệu vẫn an toàn nhờ DB. Cần test duplicate đồng thời.

## 3. OTP challenge (ADR-008)
- `POST /transfers/otp-challenges`: sinh 6 số (SecureRandom), lưu hash, trả `challengeId`; không log OTP.
- `POST /transfers`: kiểm tra challenge thuộc user, ctxHash khớp (người nhận + số tiền), consume **nguyên tử** (Lua). Sai quá 3 lần → `LOCKED`. Hết hạn → `EXPIRED`. Dùng 1 lần.
- OTP đã consume mà giao dịch rollback → user phải xin OTP mới (hiển thị rõ cho user).

## 4. Transactional Outbox (ADR-004)
```text
@Transactional: khóa ví (id ASC) → cập nhật ví → transactions → ledger_entries → outbox_events → idempotency_records
Publisher (SELECT ... WHERE published_at IS NULL FOR UPDATE SKIP LOCKED, batch 100) → Kafka.send(key=transactionId) → set published_at sau ack
Lỗi → attempts++, last_error; quá 5 lần → log cảnh báo
```
Publisher có thể phát lại event (chết sau khi Kafka nhận, trước khi set `published_at`) ⇒ **at-least-once**, không phải exactly-once end-to-end. Payload không chứa OTP/token.

## 5. Kafka
- Topic `transaction.events` (3 partition, key = `transactionId`); DLT `transaction.events.DLT`.
- Event: `{eventId, eventType, eventVersion, occurredAt, aggregateId, transactionId, referenceCode, type, amount, fromWalletId, toWalletId, fromUserId, toUserId}`.
- Consumer idempotent: trong 1 DB transaction, INSERT `processed_events(consumer_name, event_id)` + side effect DB; commit offset sau khi xử lý thành công.
- `notification-group`: lưu notification trước, rồi WebSocket tới người gửi/nhận + email biên lai (Mailpit); email/WebSocket có thể trùng, chấp nhận và giảm thiểu.
- `fraud-audit-group` (**Detection** hậu giao dịch, không chặn giao dịch):
  - `amount >= 50.000.000` → `HIGH_AMOUNT` (HIGH).
  - ≥ 5 giao dịch gửi trong 60s (ZADD/ZREMRANGEBYSCORE/ZCARD) → `RAPID_TRANSFERS` (MEDIUM).
  - Lưu `fraud_alerts` (UNIQUE `transaction_id + rule_code`), rồi đẩy WebSocket `/topic/admin/fraud-alerts`.
- Retry consumer: 3 lần backoff, thất bại → DLT.
