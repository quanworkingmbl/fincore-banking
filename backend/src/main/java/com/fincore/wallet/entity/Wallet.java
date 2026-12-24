package com.fincore.wallet.entity;

import com.fincore.common.exception.AppException;
import com.fincore.common.exception.ErrorCode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "wallets")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Wallet {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "ledger_account_id", nullable = false, updatable = false)
    private UUID ledgerAccountId;

    @Column(name = "account_number", nullable = false, updatable = false, length = 10)
    private String accountNumber;

    @Column(nullable = false, precision = 19, scale = 0)
    private BigDecimal balance = BigDecimal.ZERO;

    @Column(nullable = false, length = 3)
    private String currency = "VND";

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private WalletStatus status = WalletStatus.ACTIVE;

    @Version
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public Wallet(UUID userId, UUID ledgerAccountId, String accountNumber) {
        this.userId = userId;
        this.ledgerAccountId = ledgerAccountId;
        this.accountNumber = accountNumber;
    }

    public boolean isActive() {
        return status == WalletStatus.ACTIVE;
    }

    public void ensureActive() {
        ensureActive(ErrorCode.WALLET_FROZEN.getDefaultMessage());
    }

    public void ensureActive(String message) {
        if (!isActive()) {
            throw new AppException(ErrorCode.WALLET_FROZEN, message);
        }
    }

    public void credit(BigDecimal amount) {
        BigDecimal normalized = normalizePositiveVnd(amount);
        this.balance = this.balance.add(normalized);
    }

    public void debit(BigDecimal amount) {
        BigDecimal normalized = normalizePositiveVnd(amount);
        if (this.balance.compareTo(normalized) < 0) {
            throw new AppException(ErrorCode.INSUFFICIENT_BALANCE);
        }
        this.balance = this.balance.subtract(normalized);
    }

    private BigDecimal normalizePositiveVnd(BigDecimal amount) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0
                || amount.stripTrailingZeros().scale() > 0) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Số tiền phải là số nguyên dương (VND)");
        }
        return amount.setScale(0, RoundingMode.UNNECESSARY);
    }

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
        updatedAt = createdAt;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }
}
