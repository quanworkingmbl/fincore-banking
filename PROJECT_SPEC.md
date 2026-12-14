# FinCore — Mini Digital Banking & E-Wallet (Đặc tả dự án)

## 1. Tổng quan
- Hệ thống ví điện tử: chuyển tiền nội bộ, sổ cái kép (Double-Entry Ledger), chống tranh chấp đồng thời, xử lý bất đồng bộ qua Kafka.
- Kiến trúc: **Modular Monolith + Event-Driven**, đóng gói bằng Docker Compose.

| Thành phần | Công nghệ |
|---|---|
| Backend | Java 21, Spring Boot 3.x, Spring Security (JWT, RBAC), Spring Data JPA, **Maven** |
| Database | PostgreSQL 16, Flyway |
| Cache/Lock | Redis 7 (Idempotency, Rate limit, OTP, cache số dư) |
| Broker | Apache Kafka (KRaft) + **Transactional Outbox** |
| Realtime | WebSocket (STOMP/SockJS) |
| Frontend | React 18, TypeScript, Vite, Tailwind, Shadcn UI, TanStack Query, RHF + Zod, Recharts |
| Test/Infra | JUnit 5, Mockito, Testcontainers, k6, Docker Compose, Mailpit |

## 2. Quyết định kiến trúc đã chốt (ADR)
| # | Quyết định | Lý do |
|---|---|---|
| D1 | Build tool: Maven | Cấu hình tường minh, ít lỗi |
| D2 | Kafka + Transactional Outbox (bảng `outbox_events`) | Không mất event khi app chết sau commit |
| D3 | 1 ví/user + 1 **system wallet** cho DEPOSIT/WITHDRAW; mọi giao dịch luôn 2 dòng ledger | Sổ cái luôn cân: ΣDEBIT = ΣCREDIT |
| D4 | System wallet nạp sẵn số dư rất lớn (giữ `CHECK balance >= 0` cho mọi ví) | Không phá ràng buộc chung |
| D5 | Idempotency: Redis là lớp nhanh, `UNIQUE(user_id, idempotency_key)` ở DB là nguồn sự thật | Redis mất dữ liệu vẫn an toàn |
| D6 | OTP gắn hash(số TK nhận + số tiền), tối đa 3 lần sai, TTL 60s | Chống dùng lại OTP cho giao dịch khác |
| D7 | Cache số dư chỉ để hiển thị, không dùng để kiểm tra số dư | Tránh sai lệch |
| D8 | Ledger append-only, chặn UPDATE/DELETE bằng trigger | Bất biến |
| D9 | Khóa ví theo `id ASC` (khóa từng ví lần lượt nếu truy vấn IN không đảm bảo thứ tự) | Chống deadlock |
| D10 | Backend (Phase 1–3) làm trước, Frontend (Phase 4) sau cùng | Tiết kiệm token |

## 3. Tài liệu chi tiết
- [docs/01-architecture-and-conventions.md](docs/01-architecture-and-conventions.md)
- [docs/02-database-schema.md](docs/02-database-schema.md)
- [docs/03-api-contract.md](docs/03-api-contract.md)
- [docs/04-redis-kafka-flows.md](docs/04-redis-kafka-flows.md)
- [PROGRESS.md](PROGRESS.md) — trạng thái & lộ trình các phase

## 4. Luồng chuyển tiền (tóm tắt)
1. Rate limit (10 req/phút/user) → 2. Idempotency check → 3. Xác thực OTP → 4. `@Transactional`: khóa 2 ví theo `id ASC`, kiểm tra ACTIVE + số dư, cập nhật số dư, ghi `transactions` + 2 `ledger_entries` + `outbox_events` → 5. Xóa cache, trả 200. Scheduler đọc outbox và publish Kafka `transaction.events`.

## 5. Consumer
- `notification-group`: WebSocket tới người gửi/nhận, email biên lai (Mailpit).
- `fraud-audit-group`: `amount >= 50.000.000` → `HIGH_AMOUNT`; ≥ 5 giao dịch/1 phút (Redis sliding window) → `RAPID_TRANSFERS`; đẩy WebSocket tới Admin.

## 6. Cấu trúc repo
```text
fincore-banking/
├── PROJECT_SPEC.md, PROGRESS.md, docker-compose.yml
├── docs/
├── backend/   (com.fincore: common, auth, wallet, transaction, notification, fraud)
└── frontend/  (api, components, hooks, pages, types)
```

## 7. Màn hình Frontend
Auth; Dashboard (số dư ẩn/hiện, copy STK, biểu đồ thu/chi, 5 GD gần nhất); Transfer Wizard (lookup debounce, OTP đếm ngược 60s, Idempotency-Key theo phiên); Lịch sử (filter, phân trang server-side, modal biên lai); Admin Portal (khóa/mở ví, cảnh báo gian lận realtime).
