package com.fincore.transaction.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

public record TransferRequest(
        @NotBlank(message = "Số tài khoản người nhận không được để trống")
        @Pattern(regexp = "\\d{10}", message = "Số tài khoản gồm 10 chữ số")
        String toAccountNumber,

        @NotNull(message = "Số tiền không được để trống")
        @DecimalMin(value = "1", message = "Số tiền phải lớn hơn 0")
        @Digits(integer = 15, fraction = 0, message = "Số tiền VND phải là số nguyên")
        BigDecimal amount,

        @Size(max = 255, message = "Nội dung tối đa 255 ký tự")
        String description,

        @NotBlank(message = "challengeId không được để trống")
        String challengeId,

        @NotBlank(message = "OTP không được để trống")
        @Pattern(regexp = "\\d{6}", message = "OTP gồm 6 chữ số")
        String otp) {
}
