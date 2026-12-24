package com.fincore.wallet.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fincore.auth.service.UserQueryService;
import com.fincore.common.exception.AppException;
import com.fincore.common.exception.ErrorCode;
import com.fincore.ledger.service.LedgerAccountService;
import com.fincore.wallet.entity.Wallet;
import com.fincore.wallet.entity.WalletStatus;
import com.fincore.wallet.repository.WalletRepository;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class WalletLockingTest {

    private final WalletRepository walletRepository = mock(WalletRepository.class);
    private final LedgerAccountService ledgerAccountService = mock(LedgerAccountService.class);
    private final UserQueryService userQueryService = mock(UserQueryService.class);
    private final WalletService walletService = new WalletService(walletRepository, ledgerAccountService, userQueryService);

    @Test
    void locksInAscendingUuidOrderWhenFirstIsHigher() {
        // 0... < f... (also tests unsigned ordering vs Java signed UUID.compareTo)
        UUID lower = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID higher = UUID.fromString("f0000000-0000-0000-0000-000000000001");
        Wallet wLower = new Wallet(UUID.randomUUID(), UUID.randomUUID(), "1000000001");
        Wallet wHigher = new Wallet(UUID.randomUUID(), UUID.randomUUID(), "1000000002");

        when(walletRepository.findByIdForUpdate(lower)).thenReturn(Optional.of(wLower));
        when(walletRepository.findByIdForUpdate(higher)).thenReturn(Optional.of(wHigher));

        LockedWalletPair pair = walletService.lockTwoWalletsInOrder(higher, lower);

        InOrder order = inOrder(walletRepository);
        order.verify(walletRepository).findByIdForUpdate(lower);
        order.verify(walletRepository).findByIdForUpdate(higher);

        assertThat(pair.first()).isSameAs(wHigher);
        assertThat(pair.second()).isSameAs(wLower);
    }

    @Test
    void locksInAscendingUuidOrderWhenFirstIsLower() {
        UUID lower = UUID.fromString("10000000-0000-0000-0000-000000000001");
        UUID higher = UUID.fromString("20000000-0000-0000-0000-000000000001");
        Wallet wLower = new Wallet(UUID.randomUUID(), UUID.randomUUID(), "1000000001");
        Wallet wHigher = new Wallet(UUID.randomUUID(), UUID.randomUUID(), "1000000002");

        when(walletRepository.findByIdForUpdate(lower)).thenReturn(Optional.of(wLower));
        when(walletRepository.findByIdForUpdate(higher)).thenReturn(Optional.of(wHigher));

        LockedWalletPair pair = walletService.lockTwoWalletsInOrder(lower, higher);

        InOrder order = inOrder(walletRepository);
        order.verify(walletRepository).findByIdForUpdate(lower);
        order.verify(walletRepository).findByIdForUpdate(higher);

        assertThat(pair.first()).isSameAs(wLower);
        assertThat(pair.second()).isSameAs(wHigher);
    }

    @Test
    void lockingSameWalletTwiceRejected() {
        UUID id = UUID.randomUUID();
        assertThatThrownBy(() -> walletService.lockTwoWalletsInOrder(id, id))
                .isInstanceOf(AppException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.SELF_TRANSFER_NOT_ALLOWED);
    }

    @Test
    void walletDomainRulesForCreditDebitAndFrozenStatus() throws Exception {
        Wallet wallet = new Wallet(UUID.randomUUID(), UUID.randomUUID(), "1000000003");
        wallet.ensureActive();

        wallet.credit(new BigDecimal("100000"));
        assertThat(wallet.getBalance()).isEqualByComparingTo("100000");

        wallet.debit(new BigDecimal("40000"));
        assertThat(wallet.getBalance()).isEqualByComparingTo("60000");

        assertThatThrownBy(() -> wallet.debit(new BigDecimal("60001")))
                .isInstanceOf(AppException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.INSUFFICIENT_BALANCE);

        assertThatThrownBy(() -> wallet.credit(new BigDecimal("10.5")))
                .isInstanceOf(AppException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.VALIDATION_ERROR);

        Field statusField = Wallet.class.getDeclaredField("status");
        statusField.setAccessible(true);
        statusField.set(wallet, WalletStatus.FROZEN);

        assertThatThrownBy(() -> wallet.ensureActive("Ví bị khóa"))
                .isInstanceOf(AppException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.WALLET_FROZEN);
    }
}
