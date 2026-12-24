package com.fincore.wallet.service;

import com.fincore.auth.service.UserQueryService;
import com.fincore.common.exception.AppException;
import com.fincore.common.exception.ErrorCode;
import com.fincore.ledger.service.LedgerAccountService;
import com.fincore.wallet.dto.WalletLookupResponse;
import com.fincore.wallet.dto.WalletResponse;
import com.fincore.wallet.entity.Wallet;
import com.fincore.wallet.repository.WalletRepository;
import java.security.SecureRandom;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class WalletService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final WalletRepository walletRepository;
    private final LedgerAccountService ledgerAccountService;
    private final UserQueryService userQueryService;

    /** Tạo ledger account + ví (số dư 0, STK 10 số) cùng transaction với việc đăng ký. */
    @Transactional
    public Wallet createWalletForUser(UUID userId, String fullName) {
        UUID ledgerAccountId = ledgerAccountService.createUserWalletAccount("Wallet - " + fullName);
        return walletRepository.save(new Wallet(userId, ledgerAccountId, generateAccountNumber()));
    }

    @Transactional(readOnly = true)
    public WalletResponse getMyWallet(UUID userId) {
        Wallet w = walletRepository.findByUserId(userId)
                .orElseThrow(() -> new AppException(ErrorCode.WALLET_NOT_FOUND));
        return new WalletResponse(w.getAccountNumber(), w.getBalance(), w.getCurrency(), w.getStatus().name());
    }

    /** Tra cứu người nhận: chỉ trả tên đã che bớt. */
    @Transactional(readOnly = true)
    public WalletLookupResponse lookup(String accountNumber) {
        Wallet w = findByAccountNumber(accountNumber);
        String fullName = userQueryService.getFullName(w.getUserId());
        return new WalletLookupResponse(w.getAccountNumber(), maskName(fullName));
    }

    static String maskName(String fullName) {
        StringBuilder sb = new StringBuilder();
        for (String part : fullName.trim().split("\\s+")) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(part.charAt(0));
            sb.append("*".repeat(Math.max(part.length() - 1, 0)));
        }
        return sb.toString();
    }

    @Transactional(readOnly = true)
    public Wallet findByAccountNumber(String accountNumber) {
        return walletRepository.findByAccountNumber(accountNumber)
                .orElseThrow(() -> new AppException(ErrorCode.WALLET_NOT_FOUND));
    }

    /** Truy vấn chỉ trả UUID để tránh nạp entity cũ vào Hibernate L1 cache trước khi khóa FOR UPDATE. */
    @Transactional(readOnly = true)
    public UUID getWalletIdByUserId(UUID userId) {
        return walletRepository.findIdByUserId(userId)
                .orElseThrow(() -> new AppException(ErrorCode.WALLET_NOT_FOUND));
    }

    /** Truy vấn chỉ trả UUID để tránh nạp entity cũ vào Hibernate L1 cache trước khi khóa FOR UPDATE. */
    @Transactional(readOnly = true)
    public UUID getWalletIdByAccountNumber(String accountNumber) {
        return walletRepository.findIdByAccountNumber(accountNumber)
                .orElseThrow(() -> new AppException(ErrorCode.WALLET_NOT_FOUND));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Wallet lockWalletForUpdate(UUID walletId) {
        return walletRepository.findByIdForUpdate(walletId)
                .orElseThrow(() -> new AppException(ErrorCode.WALLET_NOT_FOUND));
    }

    /**
     * Khóa lần lượt 2 ví theo thứ tự UUID tăng dần (khớp PostgreSQL unsigned id ASC) để chống deadlock.
     * Trả về cặp ví đúng theo thứ tự (firstId, secondId) mà caller truyền vào.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public LockedWalletPair lockTwoWalletsInOrder(UUID firstId, UUID secondId) {
        if (firstId.equals(secondId)) {
            throw new AppException(ErrorCode.SELF_TRANSFER_NOT_ALLOWED);
        }
        boolean firstIsSmaller = firstId.toString().compareTo(secondId.toString()) < 0;
        UUID minId = firstIsSmaller ? firstId : secondId;
        UUID maxId = firstIsSmaller ? secondId : firstId;

        Wallet minWallet = lockWalletForUpdate(minId);
        Wallet maxWallet = lockWalletForUpdate(maxId);

        return firstIsSmaller
                ? new LockedWalletPair(minWallet, maxWallet)
                : new LockedWalletPair(maxWallet, minWallet);
    }

    private String generateAccountNumber() {
        for (int i = 0; i < 10; i++) {
            String candidate = String.valueOf(1_000_000_000L + RANDOM.nextLong(9_000_000_000L));
            if (!walletRepository.existsByAccountNumber(candidate)) {
                return candidate;
            }
        }
        throw new AppException(ErrorCode.INTERNAL_ERROR, "Không sinh được số tài khoản");
    }
}
