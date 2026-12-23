# ADR-003: Double-Entry Ledger với ledger_accounts

- Trạng thái: Chấp nhận
- Quyết định: mỗi giao dịch có ≥ 2 `ledger_entries` (DEBIT/CREDIT, amount dương), ΣDEBIT = ΣCREDIT. Tài khoản hạch toán nằm ở `ledger_accounts`; nguồn tiền ngoài dùng `EXTERNAL_CLEARING`, không dùng ví user có số dư giả.
- `ledger_entries` append-only (trigger). Sửa sai bằng giao dịch `REVERSE`.
- `wallets.balance` là projection, cập nhật cùng transaction; có reconciliation.
- Đánh đổi: nhiều bảng/join hơn, đổi lại tính audit và đúng nghiệp vụ kế toán.
