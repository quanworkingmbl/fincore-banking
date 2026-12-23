package com.fincore.common.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public enum ErrorCode {
    VALIDATION_ERROR(HttpStatus.BAD_REQUEST, "Dữ liệu không hợp lệ"),
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "Chưa đăng nhập hoặc token không hợp lệ"),
    FORBIDDEN(HttpStatus.FORBIDDEN, "Không đủ quyền truy cập"),
    INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "Email hoặc mật khẩu không đúng"),
    INVALID_REFRESH_TOKEN(HttpStatus.UNAUTHORIZED, "Refresh token không hợp lệ hoặc đã hết hạn"),
    USER_ALREADY_EXISTS(HttpStatus.CONFLICT, "Email hoặc số điện thoại đã được đăng ký"),
    CONFLICT(HttpStatus.CONFLICT, "Dữ liệu xung đột"),
    WALLET_NOT_FOUND(HttpStatus.NOT_FOUND, "Không tìm thấy ví"),
    TRANSACTION_NOT_FOUND(HttpStatus.NOT_FOUND, "Không tìm thấy giao dịch"),
    WALLET_FROZEN(HttpStatus.UNPROCESSABLE_ENTITY, "Ví không ở trạng thái hoạt động"),
    INSUFFICIENT_BALANCE(HttpStatus.UNPROCESSABLE_ENTITY, "Số dư không đủ"),
    INVALID_OTP(HttpStatus.UNPROCESSABLE_ENTITY, "OTP không đúng"),
    OTP_EXPIRED(HttpStatus.UNPROCESSABLE_ENTITY, "OTP đã hết hạn"),
    OTP_LOCKED(HttpStatus.UNPROCESSABLE_ENTITY, "OTP bị khóa do nhập sai quá nhiều lần"),
    SELF_TRANSFER_NOT_ALLOWED(HttpStatus.UNPROCESSABLE_ENTITY, "Không thể chuyển cho chính mình"),
    IDEMPOTENCY_KEY_CONFLICT(HttpStatus.CONFLICT, "Idempotency-Key đã dùng với payload khác"),
    DUPLICATE_REQUEST_IN_PROGRESS(HttpStatus.CONFLICT, "Yêu cầu đang được xử lý"),
    RATE_LIMIT_EXCEEDED(HttpStatus.TOO_MANY_REQUESTS, "Vượt quá giới hạn request"),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "Lỗi hệ thống");

    private final HttpStatus status;
    private final String defaultMessage;

    ErrorCode(HttpStatus status, String defaultMessage) {
        this.status = status;
        this.defaultMessage = defaultMessage;
    }
}
