# 04. Redis & Kafka Flows

## 1. Redis keys
| Key | Kiểu / TTL | Mục đích |
|---|---|---|
| `rl:transfer:{userId}` | counter, 60s | Rate limit 10 req/phút (INCR + EXPIRE) |
| `idem:{userId}:{key}` | string JSON, 24h | `PROCESSING` hoặc kết quả đã lưu |
| `otp:transfer:{userId}` | hash `{codeHash, ctxHash, attempts}`, 60s | OTP gắn hash(toAccount+amount) |
| `bal:{walletId}` | string, 30s | Cache số dư (chỉ hiển thị) |
| `fraud:rapid:{userId}` | sorted set, 60s | Sliding window đếm giao dịch |

## 2. Idempotency
1. `SET idem:{u}:{k} PROCESSING NX EX 60`. Thất bại và giá trị là `PROCESSING` → 409.
2. Giá trị đã là kết quả → trả lại kết quả cũ, không trừ tiền.
3. Sau khi commit DB thành công → ghi kết quả (TTL 24h). Lỗi nghiệp vụ → xóa key.
4. Redis mất dữ liệu: `UNIQUE(from_wallet_id, idempotency_key)` ở DB chặn trùng; bắt lỗi vi phạm unique và trả kết quả giao dịch cũ.

## 3. OTP
- `request-otp`: sinh 6 số (SecureRandom), lưu hash (không lưu plaintext), gửi Email/console, không log OTP.
- `transfers`: so khớp codeHash và ctxHash; sai quá 3 lần → xóa key; thành công → xóa key.

## 4. Transactional Outbox
```text
@Transactional: cập nhật ví → transactions → ledger_entries → INSERT outbox_events(PENDING)
Scheduler (1s, SELECT ... FOR UPDATE SKIP LOCKED, batch 100) → Kafka.send(key=transactionId) → SENT
Lỗi → retry_count++, quá 5 lần → FAILED (cảnh báo log)
```
Đảm bảo at-least-once, nên consumer phải **idempotent** (kiểm tra `transactionId` đã xử lý).

## 5. Kafka
- Topic `transaction.events` (3 partition, key = `transactionId`); DLT `transaction.events.DLT`.
- Event `TransactionCompletedEvent`: `{eventId, transactionId, referenceCode, type, amount, fromWalletId, toWalletId, fromUserId, toUserId, occurredAt}`.
- `notification-group`: WebSocket tới người gửi/nhận + email biên lai (Mailpit).
- `fraud-audit-group`:
  - `amount >= 50.000.000` → alert `HIGH_AMOUNT` (HIGH).
  - ≥ 5 giao dịch trong 60s (ZADD/ZREMRANGEBYSCORE/ZCARD) → `RAPID_TRANSFERS` (MEDIUM).
  - Lưu `fraud_alerts` (unique theo `transaction_id + rule`), rồi đẩy WebSocket `/topic/admin/fraud-alerts`.
- Retry consumer: 3 lần backoff, thất bại → DLT.
