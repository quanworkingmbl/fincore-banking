# FinCore — Mini Digital Banking & E-Wallet (Đặc tả dự án)

## 1. Tổng quan
- Hệ thống ví điện tử: chuyển tiền nội bộ, sổ cái kép (Double-Entry Ledger), chống tranh chấp đồng thời, xử lý bất đồng bộ qua Kafka.
- Kiến trúc: **Modular Monolith + Event-Driven**, đóng gói bằng Docker Compose.

| Thành phần | Công nghệ |
|---|---|
| Backend | Java 21, Spring Boot 3.x, Spring Security (JWT, RBAC), Spring Data JPA, **Maven** |
| Database | PostgreSQL 16, Flyway |
| Cache/Lock | Redis 7 (OTP, Rate limit, Idempotency fast path; không cache số dư) |
| Broker | Apache Kafka (KRaft) + **Transactional Outbox** |
| Realtime | WebSocket (STOMP/SockJS) |
| Frontend | React 18, TypeScript, Vite, Tailwind, Shadcn UI, TanStack Query, RHF + Zod, Recharts |
| Test/Infra | JUnit 5, Mockito, Testcontainers, k6, Docker Compose, Mailpit |

## 2. Quyết định kiến trúc đã chốt (ADR)
| # | Quyết định | Lý do |
|---|---|---|
| D1 | Build tool: Maven | Cấu hình tường minh, ít lỗi |
| D2 | Kafka + Transactional Outbox (bảng `outbox_events`) | Không mất event khi app chết sau commit |
| D3 | Double-Entry Ledger: bảng `ledger_accounts`; mỗi giao dịch ≥ 2 entries, ΣDEBIT = ΣCREDIT | Sổ cái luôn cân |
| D4 | Nạp/rút dùng ledger account `EXTERNAL_CLEARING` (không phải ví, không số dư giả); ví user vẫn `CHECK balance >= 0` | Không tạo ví hệ thống giả |
| D5 | Idempotency DB-first: bảng `idempotency_records`, `UNIQUE(user_id, operation, key)` + `request_hash`; Redis chỉ là fast path | Redis mất dữ liệu vẫn an toàn |
| D6 | OTP challenge gắn user + người nhận + số tiền, hash, TTL 60s, tối đa 3 lần sai, consume nguyên tử | Chống dùng lại OTP cho giao dịch khác |
| D7 | **Không cache số dư** trong MVP; luôn đọc PostgreSQL | Tránh stale balance |
| D8 | Ledger append-only, chặn UPDATE/DELETE bằng trigger | Bất biến |
| D9 | Khóa ví theo `id ASC` (khóa từng ví lần lượt nếu truy vấn IN không đảm bảo thứ tự) | Chống deadlock |
| D10 | Backend (Phase 1–3) làm trước, Frontend (Phase 4) sau cùng | Tiết kiệm token |
| D11 | Tiền VND `NUMERIC(19,0)`; giao dịch status `COMPLETED` | Khớp spec v1.0 |
| D12 | Consumer có inbox `processed_events`; outbox at-least-once | Chống xử lý trùng khi redelivery |
| D13 | Giữ Spring Boot 3.x, không trộn API với 4.x (xem adr/) | Ổn định khi học |

## 3. Tài liệu chi tiết
- [docs/01-architecture-and-conventions.md](docs/01-architecture-and-conventions.md)
- [docs/02-database-schema.md](docs/02-database-schema.md)
- [docs/03-api-contract.md](docs/03-api-contract.md)
- [docs/04-redis-kafka-flows.md](docs/04-redis-kafka-flows.md)
- [PROGRESS.md](PROGRESS.md) — trạng thái & lộ trình các phase

## 4. Luồng chuyển tiền (tóm tắt)
1. Rate limit (10 req/phút/user) → 2. Idempotency check → 3. Xác thực OTP → 4. `@Transactional`: khóa 2 ví theo `id ASC`, kiểm tra ACTIVE + số dư, cập nhật số dư, ghi `transactions` + 2 `ledger_entries` + `outbox_events` → 5. Lưu response idempotency, trả 200. Scheduler đọc outbox và publish Kafka `transaction.events`.

## 5. Consumer
- `notification-group`: WebSocket tới người gửi/nhận, email biên lai (Mailpit).
- `fraud-audit-group`: `amount >= 50.000.000` → `HIGH_AMOUNT`; ≥ 5 giao dịch/1 phút (Redis sliding window) → `RAPID_TRANSFERS`; đẩy WebSocket tới Admin.

## 6. Cấu trúc repo
```text
fincore-banking/
├── PROJECT_SPEC.md, PROGRESS.md, docker-compose.yml
├── docs/, adr/
├── backend/   (com.fincore: common, auth, wallet, ledger, transaction, notification, fraud, admin)
└── frontend/  (api, components, hooks, pages, types)
```

## 7. Màn hình Frontend
Auth; Dashboard (số dư ẩn/hiện, copy STK, biểu đồ thu/chi, 5 GD gần nhất); Transfer Wizard (lookup debounce, OTP đếm ngược 60s, Idempotency-Key theo phiên); Lịch sử (filter, phân trang server-side, modal biên lai); Admin Portal (khóa/mở ví, cảnh báo gian lận realtime).
