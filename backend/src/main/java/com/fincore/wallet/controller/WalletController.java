package com.fincore.wallet.controller;

import com.fincore.auth.security.AuthUser;
import com.fincore.common.dto.ApiResponse;
import com.fincore.common.ratelimit.RateLimitService;
import com.fincore.wallet.dto.WalletLookupResponse;
import com.fincore.wallet.dto.WalletResponse;
import com.fincore.wallet.service.WalletService;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api/v1/wallets")
@RequiredArgsConstructor
public class WalletController {

    private final WalletService walletService;
    private final RateLimitService rateLimitService;

    @GetMapping("/me")
    public ApiResponse<WalletResponse> me(@AuthenticationPrincipal AuthUser user) {
        return ApiResponse.ok(walletService.getMyWallet(user.userId()));
    }

    @GetMapping("/lookup")
    public ApiResponse<WalletLookupResponse> lookup(
            @AuthenticationPrincipal AuthUser user,
            @RequestParam @Pattern(regexp = "\\d{10}", message = "Số tài khoản gồm 10 chữ số") String accountNumber) {
        rateLimitService.checkLimit("wallet-lookup", user.userId());
        return ApiResponse.ok(walletService.lookup(accountNumber));
    }
}
