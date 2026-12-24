package com.fincore.transaction.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "transactions")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Transaction {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "reference_code", nullable = false, updatable = false, length = 30)
    private String referenceCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 20)
    private TransactionType type;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private TransactionStatus status = TransactionStatus.COMPLETED;

    @Column(name = "from_wallet_id", updatable = false)
    private UUID fromWalletId;

    @Column(name = "to_wallet_id", updatable = false)
    private UUID toWalletId;

    @Column(nullable = false, updatable = false, precision = 19, scale = 0)
    private BigDecimal amount;

    @Column(nullable = false, updatable = false, length = 3)
    private String currency = "VND";

    @Column(length = 255)
    private String description;

    @Column(name = "reversal_of_id", updatable = false)
    private UUID reversalOfId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    private Transaction(String referenceCode, TransactionType type, UUID fromWalletId, UUID toWalletId,
                        BigDecimal amount, String currency, String description) {
        this.referenceCode = referenceCode;
        this.type = type;
        this.status = TransactionStatus.COMPLETED;
        this.fromWalletId = fromWalletId;
        this.toWalletId = toWalletId;
        this.amount = amount;
        this.currency = currency;
        this.description = description;
    }

    public static Transaction deposit(String referenceCode, UUID toWalletId, BigDecimal amount,
                                      String currency, String description) {
        return new Transaction(referenceCode, TransactionType.DEPOSIT, null, toWalletId,
                amount, currency, description);
    }

    public static Transaction withdraw(String referenceCode, UUID fromWalletId, BigDecimal amount,
                                       String currency, String description) {
        return new Transaction(referenceCode, TransactionType.WITHDRAW, fromWalletId, null,
                amount, currency, description);
    }

    public static Transaction transfer(String referenceCode, UUID fromWalletId, UUID toWalletId,
                                       BigDecimal amount, String currency, String description) {
        return new Transaction(referenceCode, TransactionType.TRANSFER, fromWalletId, toWalletId,
                amount, currency, description);
    }

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
    }
}
