# PROGRESS — Trạng thái dự án

> Mỗi phiên làm việc: chỉ đọc file này + doc liên quan tới phase. Cập nhật file sau khi xong.

| Phase | Phạm vi | Doc cần đọc | Trạng thái |
|---|---|---|---|
| 0 | Tài liệu đặc tả, quyết định kiến trúc | PROJECT_SPEC | ✅ Hoàn thành |
| 1a | docker-compose (Postgres, Redis, Mailpit), khung Spring Boot, Flyway V1+V2 | 01, 02 | ✅ Hoàn thành (đã căn chỉnh theo spec v1.0) |
| 1b | Auth (JWT, refresh, RBAC), tạo ledger account + ví khi đăng ký, wallets/me, lookup | 01, 03 | ✅ Hoàn thành (12 test IT pass) |
| 2a | Deposit/Withdraw (EXTERNAL_CLEARING), Transfer + Pessimistic Lock + Ledger, ApiResponse/ApiError | 02, 03 | ✅ Hoàn thành (9 unit + 17 IT pass) |
| 2b | Redis: Idempotency (DB-first), Rate limit, OTP challenge (không cache số dư) | 04 | ✅ Hoàn thành (11 unit + 25 IT pass) |
| 3a | Kafka (KRaft) + Outbox + inbox + Notification (WebSocket, email) | 04 | ⬜ |
| 3b | Fraud consumer, lịch sử, summary, Admin API | 03, 04 | ⬜ |
| 4a | Frontend: khung, Auth, Dashboard | 03 | ⬜ |
| 4b | Frontend: Transfer wizard, lịch sử, Admin, WebSocket | 03 | ⬜ |
| 4c | Load test k6 (200 request đồng thời), README | 02, 04 | ⬜ |

## Môi trường đã kiểm tra
Java 22 (target 21), Docker, Maven, Node 22, Git 2.45 đều có sẵn.

## Thay đổi căn chỉnh theo spec v1.0 (sau Phase 1a)
- V1 viết lại: thêm `ledger_accounts`, `idempotency_records`; `NUMERIC(19,0)`; status `COMPLETED`; bỏ ví hệ thống, dùng `EXTERNAL_CLEARING`.
- V2: `refresh_tokens`, `outbox_events`, `processed_events`.
- Bỏ cache số dư; OTP theo challenge; format lỗi `ApiError`.
- Thêm `adr/` (001, 003, 005). Giữ Spring Boot 3.x.
- **Cần chạy `docker compose down -v` một lần** vì V1 đã đổi (tránh lỗi checksum Flyway).

## Phase 1b — ghi chú
- Module `auth` (JWT HS256 15m, refresh 7d lưu hash SHA-256, rotate + phát hiện reuse thì revoke toàn bộ), `wallet`, `ledger`; `common` đã có `ApiResponse/ApiError/ErrorCode/AppException/GlobalExceptionHandler` (làm sớm từ 2a).
- Wallet lấy tên user qua `UserQueryService` (không inject repo chéo module). Lookup che tên; **rate limit lookup làm ở 2b**.
- Thêm ErrorCode: `INVALID_REFRESH_TOKEN`, `USER_ALREADY_EXISTS`, `CONFLICT` (chưa ghi vào docs/03).
- Bảo mật: `JWT_SECRET` env (≥32 byte), có default dev. `/api/v1/admin/**` yêu cầu ROLE_ADMIN (chưa có cách tạo admin — seed ở 3b).
- Chạy IT: `mvnw test -Dtest=*IT` (surefire không tự chạy `*IT`; cân nhắc thêm failsafe).

## Phase 2a — ghi chú
- `ledger`: thêm `LedgerSide`, `LedgerEntry`, `LedgerEntryRepository`, `LedgerPosting`, `LedgerService` (`MANDATORY` propagation, kiểm tra tối thiểu 2 bút toán, cùng currency, amount nguyên dương, `ΣDEBIT = ΣCREDIT`). `LedgerAccountService` thêm `EXTERNAL_CLEARING_ACCOUNT_ID` (`00000000-0000-0000-0000-0000000000c1`).
- `wallet`: thêm domain method (`isActive`, `ensureActive`, `credit`, `debit`), scalar query `findIdByUserId`/`findIdByAccountNumber` (tránh nạp entity cũ vào Hibernate L1 cache trước khi khóa), `findByIdForUpdate` (`PESSIMISTIC_WRITE`), `lockTwoWalletsInOrder` khóa từng ví một theo thứ tự `id.toString()` tăng dần (khớp PostgreSQL unsigned `id ASC`).
- `transaction`: thêm `Transaction`, `TransactionType`, `TransactionStatus`, `TransactionRepository`, `TransactionProperties` (hạn mức sandbox 500.000.000 VND trong `application.yml`), `TransactionService`, `TransactionController` (`POST /api/v1/wallets/deposits`, `POST /api/v1/wallets/withdrawals`, `POST /api/v1/transfers`). `TransferRequest` đã có sẵn `challengeId`/`otp` nullable cho Phase 2b.
- `common`: `GlobalExceptionHandler` bắt thêm `MissingRequestHeaderException` → 400 `VALIDATION_ERROR`.
- Build: đã thêm `maven-failsafe-plugin` vào `backend/pom.xml`, giờ `mvnw verify` chạy cả unit test (9) và `*IT` (17, gồm test đồng thời A→B / B→A chống deadlock và double-spend + SQL đối soát sổ cái/số dư).
- Còn cho Phase 2b: `Idempotency-Key` (DB-first + Redis fast path), rate limit (10 req/phút + lookup), OTP challenge.

## Phase 2b — ghi chú
- `common.ratelimit`: `RateLimitProperties`, `RateLimitService` dùng Lua atomic `INCR` + `EXPIRE` (`rl:{operation}:{userId}`, mặc định 10 req/60s); áp dụng cho `wallet-lookup`, `otp-challenge`, `deposit`, `withdraw`, `transfer`. Không cache số dư (`GET /api/v1/wallets/me` luôn đọc PostgreSQL).
- `auth`: thêm `UserQueryService.getEmail(UUID)` để module `transaction` gửi email OTP mà không inject repo chéo module.
- `transaction.otp`: thêm `spring-boot-starter-mail`, `OtpProperties`, `OtpDeliveryChannel`, `EmailOtpDeliveryChannel` (không log OTP), `OtpService` (hash code + context `userId+toAccountNumber+amount+challengeId`, Lua consume nguyên tử, TTL 60s, sai 3 lần khóa `OTP_LOCKED`, dùng 1 lần, đã consume mà DB rollback phải xin OTP mới). Thêm `POST /api/v1/transfers/otp-challenges`, bắt buộc `challengeId`/`otp` trong `TransferRequest`.
- `transaction.idempotency`: `IdempotencyProperties`, `IdempotencyOperation`, `IdempotencyStatus`, `IdempotencyRecord` (`JsonNode` + `@JdbcTypeCode(SqlTypes.JSON)` khớp `jsonb`), `IdempotencyRecordRepository` (`ON CONFLICT DO NOTHING` + `markCompleted`), `IdempotencyService` (DB-first, Redis fast path `idem:{userId}:{operation}:{key}` TTL 60s/24h, release lock `PROCESSING` bằng Lua theo `lockToken`, `request_hash` không chứa OTP).
- `transaction.service`: thêm `TransactionOrchestrator` điều phối rate limit → idempotency → OTP → `@Transactional TransactionService` (không đặt `@Transactional` ở lớp ngoài). `TransactionController` bắt buộc header `Idempotency-Key` (1–100 ký tự) cho deposit/withdraw/transfer.
- Test: thêm unit test `IdempotencyHashTest` (2), thêm Redis Testcontainer vào `AuthFlowIT` & `TransactionFlowIT` (kèm `@MockBean JavaMailSender` + `management.health.mail.enabled=false` do `MailHealthContributorAutoConfiguration`), thêm `RedisFlowsIT` (8 IT: replay/conflict/flush/đồng thời HTTP & DB/rollback, OTP binding/lockout/expiry/single-use/rollback/đồng thời, rate limit & xác nhận không cache số dư). `mvnw verify`: **11 unit + 25 IT pass**.

## Việc còn mở
- Hoãn: `notifications`, `audit_logs`, `transfer_attempts` (Phase 3), Kafka/Kafka UI trong compose (3a), cấu trúc api/application/domain/infrastructure.
- Test: `mvn verify` trong backend/ (Testcontainers, cần Docker chạy).
