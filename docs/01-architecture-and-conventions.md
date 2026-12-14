# 01. Kiến trúc & Quy ước code

## 1. Modular Monolith + Event-Driven
- Mỗi nghiệp vụ là một package độc lập: `auth`, `wallet`, `transaction`, `notification`, `fraud`.
- Đồng bộ: module chỉ gọi `Service`/Interface của module khác, **không inject Repository** của module khác.
- Bất đồng bộ (thông báo, email, audit, fraud): bắt buộc qua **Kafka**, phát event bằng **Transactional Outbox**.
- Mọi thay đổi số dư chạy trong `@Transactional`, có Locking và ghi sổ cái kép.

## 2. Cấu trúc backend
```text
backend/src/main/java/com/fincore/
├── FinCoreApplication.java
├── common/ (config, dto: ApiResponse/PageResponse, exception: AppException/ErrorCode/GlobalExceptionHandler, util)
├── auth/        controller, service, repository, entity, dto, security
├── wallet/      controller, service, repository, entity, dto
├── transaction/ controller, service, repository, entity, dto, event, outbox
├── notification/ consumer, service (Email, WebSocket)
└── fraud/       consumer, service, repository, entity, controller, dto
```

## 3. Quy tắc bắt buộc — Backend
1. **Tiền tệ**: `BigDecimal` (scale 4, `HALF_UP`), cấm `double/float`. **Thời gian**: `Instant`/`OffsetDateTime` UTC, cột `TIMESTAMPTZ`.
2. **DI**: constructor injection (`@RequiredArgsConstructor`, `private final`), cấm `@Autowired` field.
3. **DTO**: dùng `record`; không trả Entity ra Controller; validate bằng `@Valid` + `jakarta.validation`.
4. **Response**: mọi API trả `ApiResponse<T>` `{success, code, message, data, timestamp}`; lỗi nghiệp vụ ném `AppException(ErrorCode)` và bắt tại `GlobalExceptionHandler`.
5. **Transaction**: `@Transactional` chỉ ở tầng Service, phạm vi ngắn nhất; không gọi API ngoài/gửi email bên trong. Event ghi vào bảng outbox **cùng transaction** với nghiệp vụ.
6. **Logging**: `@Slf4j`; không log `password`, `OTP`, `JWT`.
7. **Test**: tích hợp bằng Testcontainers (Postgres, Redis, Kafka); luồng tiền bắt buộc có test đồng thời.

## 4. Quy tắc bắt buộc — Frontend
1. TypeScript `strict: true`, hạn chế `any`; type khớp DTO backend.
2. TanStack Query cho server state; Axios interceptor gắn Bearer và tự refresh khi 401.
3. React Hook Form + Zod cho mọi form.
4. Mọi thao tác API có trạng thái loading (disable nút, spinner/skeleton) và toast kết quả.

## 5. Quy ước Git
- Commit tiếng Việt, theo Conventional Commits: `<type>(<scope>): <mô tả ngắn>`.
- `type`: `feat`, `fix`, `docs`, `refactor`, `test`, `chore`, `build`, `ci`.
- Ví dụ: `docs(spec): bổ sung đặc tả dự án và tài liệu kiến trúc`.
- Nhánh: `main` (ổn định), `feature/<phase>-<tên>`.
