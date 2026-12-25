package com.fincore.transaction.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;

public record OtpChallengeRequest(
        @NotBlank(message = "Số tài khoản người nhận không được để trống")
        @Pattern(regexp = "\\d{10}", message = "Số tài khoản gồm 10 chữ số")
        String toAccountNumber,

        @NotNull(message = "Số tiền không được để trống")
        @DecimalMin(value = "1", message = "Số tiền phải lớn hơn 0")
        @Digits(integer = 15, fraction = 0, message = "Số tiền VND phải là số nguyên")
        BigDecimal amount) {
}
