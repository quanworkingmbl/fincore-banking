package com.fincore.transaction.controller;

import com.fincore.auth.security.AuthUser;
import com.fincore.common.dto.ApiResponse;
import com.fincore.transaction.dto.DepositRequest;
import com.fincore.transaction.dto.OtpChallengeRequest;
import com.fincore.transaction.dto.OtpChallengeResponse;
import com.fincore.transaction.dto.TransactionResponse;
import com.fincore.transaction.dto.TransferRequest;
import com.fincore.transaction.dto.WithdrawRequest;
import com.fincore.transaction.service.TransactionOrchestrator;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class TransactionController {

    private final TransactionOrchestrator transactionOrchestrator;

    @PostMapping("/wallets/deposits")
    public ApiResponse<TransactionResponse> deposit(
            @AuthenticationPrincipal AuthUser user,
            @RequestHeader("Idempotency-Key")
            @NotBlank(message = "Idempotency-Key không được để trống")
            @Size(max = 100, message = "Idempotency-Key tối đa 100 ký tự")
            String idempotencyKey,
            @Valid @RequestBody DepositRequest request) {
        return ApiResponse.ok(transactionOrchestrator.deposit(user.userId(), idempotencyKey, request));
    }

    @PostMapping("/wallets/withdrawals")
    public ApiResponse<TransactionResponse> withdraw(
            @AuthenticationPrincipal AuthUser user,
            @RequestHeader("Idempotency-Key")
            @NotBlank(message = "Idempotency-Key không được để trống")
            @Size(max = 100, message = "Idempotency-Key tối đa 100 ký tự")
            String idempotencyKey,
            @Valid @RequestBody WithdrawRequest request) {
        return ApiResponse.ok(transactionOrchestrator.withdraw(user.userId(), idempotencyKey, request));
    }

    @PostMapping("/transfers/otp-challenges")
    public ApiResponse<OtpChallengeResponse> createOtpChallenge(
            @AuthenticationPrincipal AuthUser user,
            @Valid @RequestBody OtpChallengeRequest request) {
        return ApiResponse.ok(transactionOrchestrator.createTransferOtpChallenge(user.userId(), request));
    }

    @PostMapping("/transfers")
    public ApiResponse<TransactionResponse> transfer(
            @AuthenticationPrincipal AuthUser user,
            @RequestHeader("Idempotency-Key")
            @NotBlank(message = "Idempotency-Key không được để trống")
            @Size(max = 100, message = "Idempotency-Key tối đa 100 ký tự")
            String idempotencyKey,
            @Valid @RequestBody TransferRequest request) {
        return ApiResponse.ok(transactionOrchestrator.transfer(user.userId(), idempotencyKey, request));
    }
}
