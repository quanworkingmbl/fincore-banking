# ADR-005: Idempotency DB-first

- Trạng thái: Chấp nhận
- Quyết định: bảng `idempotency_records` với `UNIQUE(user_id, operation, idempotency_key)`, lưu `request_hash` và response. Cùng key + cùng hash → trả response cũ; khác hash → 409. Redis chỉ là fast path.
- Đánh đổi: thêm một lần ghi DB mỗi request, đổi lại an toàn khi Redis mất dữ liệu.
