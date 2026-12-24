package com.fincore.transaction.controller;

import com.fincore.auth.security.AuthUser;
import com.fincore.common.dto.ApiResponse;
import com.fincore.transaction.dto.DepositRequest;
import com.fincore.transaction.dto.TransactionResponse;
import com.fincore.transaction.dto.TransferRequest;
import com.fincore.transaction.dto.WithdrawRequest;
import com.fincore.transaction.service.TransactionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class TransactionController {

    private final TransactionService transactionService;

    @PostMapping("/wallets/deposits")
    public ApiResponse<TransactionResponse> deposit(
            @AuthenticationPrincipal AuthUser user,
            @Valid @RequestBody DepositRequest request) {
        return ApiResponse.ok(transactionService.deposit(user.userId(), request));
    }

    @PostMapping("/wallets/withdrawals")
    public ApiResponse<TransactionResponse> withdraw(
            @AuthenticationPrincipal AuthUser user,
            @Valid @RequestBody WithdrawRequest request) {
        return ApiResponse.ok(transactionService.withdraw(user.userId(), request));
    }

    @PostMapping("/transfers")
    public ApiResponse<TransactionResponse> transfer(
            @AuthenticationPrincipal AuthUser user,
            @Valid @RequestBody TransferRequest request) {
        return ApiResponse.ok(transactionService.transfer(user.userId(), request));
    }
}
