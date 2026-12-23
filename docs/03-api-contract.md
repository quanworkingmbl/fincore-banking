# 03. API Contract

Base path: `/api/v1`. Thành công: `ApiResponse<T>` = `{ success, code, message, data, timestamp }`. Lỗi: `ApiError` = `{ timestamp, status, code, message, path, traceId }`. Auth: `Authorization: Bearer <accessToken>` (trừ nhóm Auth).

## Auth
| Endpoint | Request | Response `data` |
|---|---|---|
| `POST /auth/register` | `{email, password, fullName, phone}` | `{userId, accountNumber}` (tự tạo ledger account + ví + STK 10 số) |
| `POST /auth/login` | `{email, password}` | `{accessToken, refreshToken, expiresIn}` |
| `POST /auth/refresh` | `{refreshToken}` | `{accessToken, refreshToken}` (rotate, thu hồi token cũ; phát hiện reuse thì revoke) |
| `POST /auth/logout` | `{refreshToken}` | — |

## Wallet
| Endpoint | Mô tả |
|---|---|
| `GET /wallets/me` | `{accountNumber, balance, currency, status}` — luôn đọc từ PostgreSQL, không cache |
| `GET /wallets/lookup?accountNumber=` | `{accountNumber, fullName}` (che bớt tên, rate limit) |
| `POST /wallets/deposits` | `{amount}` + header `Idempotency-Key` → nạp mô phỏng (sandbox, có hạn mức) |
| `POST /wallets/withdrawals` | `{amount}` + header `Idempotency-Key` → rút mô phỏng |

## Transfer
| Endpoint | Mô tả |
|---|---|
| `POST /transfers/otp-challenges` | `{toAccountNumber, amount}` → `{challengeId, expiresIn}`; sinh OTP 6 số (TTL 60s), gửi email/console |
| `POST /transfers` | Header `Idempotency-Key`; body `{toAccountNumber, amount, description, challengeId, otp}` → `{transactionId, referenceCode, status, balanceAfter}` |

## History & Analytics
| Endpoint | Mô tả |
|---|---|
| `GET /transactions` | Query: `page,size,from,to,type(IN/OUT),minAmount,maxAmount,keyword(referenceCode)`; trả `PageResponse`; chỉ giao dịch của user hiện tại |
| `GET /transactions/{id}` | Chi tiết biên lai (404 nếu không thuộc user) |
| `GET /transactions/summary?range=7d\|30d&groupBy=day\|month` | `[{date, totalIn, totalOut}]` |

## Admin (role `ADMIN`)
| Endpoint | Mô tả |
|---|---|
| `GET /admin/users` | Danh sách user + ví (phân trang) |
| `PATCH /admin/wallets/{id}/status` | `{status: ACTIVE\|FROZEN}` |
| `GET /admin/fraud-alerts` | Lọc theo `status`, `severity`, phân trang |
| `PATCH /admin/fraud-alerts/{id}` | `{status: RESOLVED\|IGNORED}` |

## WebSocket
- Endpoint `/ws` (SockJS), xác thực JWT khi CONNECT; userId lấy từ principal, không tin client.
- Subscribe `/user/queue/notifications` (biến động số dư), `/topic/admin/fraud-alerts` (chỉ ADMIN).

## Bảng mã lỗi (ErrorCode)
| Code | HTTP | Ý nghĩa |
|---|---|---|
| `VALIDATION_ERROR` | 400 | Dữ liệu không hợp lệ |
| `UNAUTHORIZED` / `FORBIDDEN` | 401 / 403 | Chưa đăng nhập / không đủ quyền |
| `INVALID_CREDENTIALS` | 401 | Sai email/mật khẩu |
| `WALLET_NOT_FOUND` / `TRANSACTION_NOT_FOUND` | 404 | Không tìm thấy |
| `WALLET_FROZEN` | 422 | Ví gửi hoặc nhận không ACTIVE |
| `INSUFFICIENT_BALANCE` | 422 | Không đủ số dư |
| `INVALID_OTP` / `OTP_EXPIRED` / `OTP_LOCKED` | 422 | OTP sai / hết hạn / sai quá 3 lần |
| `SELF_TRANSFER_NOT_ALLOWED` | 422 | Chuyển cho chính mình |
| `IDEMPOTENCY_KEY_CONFLICT` | 409 | Cùng key nhưng payload khác |
| `DUPLICATE_REQUEST_IN_PROGRESS` | 409 | Key đang xử lý |
| `RATE_LIMIT_EXCEEDED` | 429 | Vượt 10 request/phút |
| `INTERNAL_ERROR` | 500 | Lỗi hệ thống |
