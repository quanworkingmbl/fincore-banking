# PROGRESS — Trạng thái dự án

> Mỗi phiên làm việc: chỉ đọc file này + doc liên quan tới phase. Cập nhật file sau khi xong.

| Phase | Phạm vi | Doc cần đọc | Trạng thái |
|---|---|---|---|
| 0 | Tài liệu đặc tả, quyết định kiến trúc | PROJECT_SPEC | ✅ Hoàn thành |
| 1a | docker-compose (Postgres, Redis, Mailpit), khung Spring Boot, Flyway V1 | 01, 02 | ⬜ |
| 1b | Auth (JWT, refresh, RBAC), tạo ví khi đăng ký, wallets/me, lookup | 01, 03 | ⬜ |
| 2a | Deposit, Transfer + Pessimistic Lock + Ledger, ApiResponse/Exception | 02, 03 | ⬜ |
| 2b | Redis: Idempotency, Rate limit, OTP, cache số dư | 04 | ⬜ |
| 3a | Kafka (KRaft) + Outbox + Notification (WebSocket, email) | 04 | ⬜ |
| 3b | Fraud consumer, lịch sử, summary, Admin API | 03, 04 | ⬜ |
| 4a | Frontend: khung, Auth, Dashboard | 03 | ⬜ |
| 4b | Frontend: Transfer wizard, lịch sử, Admin, WebSocket | 03 | ⬜ |
| 4c | Load test k6 (200 request đồng thời), README | 02, 04 | ⬜ |

## Môi trường đã kiểm tra
Java 22 (target 21), Docker, Maven, Node 22, Git 2.45 đều có sẵn.

## Việc còn mở
- Seed system wallet: số dư lớn (vd. 1e15), tạo trong V1.
- Xác nhận thứ tự khóa của truy vấn `IN ... ORDER BY` bằng test đồng thời ở Phase 2a.
