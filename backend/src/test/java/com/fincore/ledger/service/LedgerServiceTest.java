package com.fincore.ledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fincore.common.exception.AppException;
import com.fincore.common.exception.ErrorCode;
import com.fincore.ledger.entity.LedgerEntry;
import com.fincore.ledger.entity.LedgerSide;
import com.fincore.ledger.repository.LedgerEntryRepository;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LedgerServiceTest {

    private final LedgerEntryRepository repository = mock(LedgerEntryRepository.class);
    private final LedgerService service = new LedgerService(repository);

    @Test
    void postBalancedEntriesPersistsNormalizedEntries() {
        UUID txId = UUID.randomUUID();
        UUID acc1 = UUID.randomUUID();
        UUID acc2 = UUID.randomUUID();
        when(repository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));

        List<LedgerEntry> saved = service.postEntries(txId, List.of(
                new LedgerPosting(acc1, LedgerSide.DEBIT, new BigDecimal("50000"), "VND", null),
                new LedgerPosting(acc2, LedgerSide.CREDIT, new BigDecimal("50000.00"), "VND", new BigDecimal("150000"))
        ));

        assertThat(saved).hasSize(2);
        assertThat(saved.get(0).getSide()).isEqualTo(LedgerSide.DEBIT);
        assertThat(saved.get(0).getAmount()).isEqualByComparingTo("50000");
        assertThat(saved.get(0).getAmount().scale()).isZero();
        assertThat(saved.get(0).getBalanceAfter()).isNull();
        assertThat(saved.get(1).getSide()).isEqualTo(LedgerSide.CREDIT);
        assertThat(saved.get(1).getBalanceAfter()).isEqualByComparingTo("150000");
        verify(repository).saveAll(anyList());
    }

    @Test
    void unbalancedEntriesRejectedWithoutSaving() {
        UUID txId = UUID.randomUUID();
        List<LedgerPosting> postings = List.of(
                new LedgerPosting(UUID.randomUUID(), LedgerSide.DEBIT, new BigDecimal("1000"), "VND", null),
                new LedgerPosting(UUID.randomUUID(), LedgerSide.CREDIT, new BigDecimal("999"), "VND", null)
        );

        assertThatThrownBy(() -> service.postEntries(txId, postings))
                .isInstanceOf(AppException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.INTERNAL_ERROR);
        verify(repository, never()).saveAll(anyList());
    }

    @Test
    void singleEntryRejected() {
        List<LedgerPosting> postings = List.of(
                new LedgerPosting(UUID.randomUUID(), LedgerSide.DEBIT, new BigDecimal("1000"), "VND", null)
        );

        assertThatThrownBy(() -> service.postEntries(UUID.randomUUID(), postings))
                .isInstanceOf(AppException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.INTERNAL_ERROR);
        verify(repository, never()).saveAll(anyList());
    }

    @Test
    void mismatchedCurrencyRejected() {
        List<LedgerPosting> postings = List.of(
                new LedgerPosting(UUID.randomUUID(), LedgerSide.DEBIT, new BigDecimal("1000"), "VND", null),
                new LedgerPosting(UUID.randomUUID(), LedgerSide.CREDIT, new BigDecimal("1000"), "USD", null)
        );

        assertThatThrownBy(() -> service.postEntries(UUID.randomUUID(), postings))
                .isInstanceOf(AppException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.INTERNAL_ERROR);
        verify(repository, never()).saveAll(anyList());
    }

    @Test
    void nonPositiveOrFractionalAmountRejected() {
        UUID acc1 = UUID.randomUUID();
        UUID acc2 = UUID.randomUUID();

        assertThatThrownBy(() -> service.postEntries(UUID.randomUUID(), List.of(
                new LedgerPosting(acc1, LedgerSide.DEBIT, BigDecimal.ZERO, "VND", null),
                new LedgerPosting(acc2, LedgerSide.CREDIT, BigDecimal.ZERO, "VND", null))))
                .isInstanceOf(AppException.class);

        assertThatThrownBy(() -> service.postEntries(UUID.randomUUID(), List.of(
                new LedgerPosting(acc1, LedgerSide.DEBIT, new BigDecimal("100.5"), "VND", null),
                new LedgerPosting(acc2, LedgerSide.CREDIT, new BigDecimal("100.5"), "VND", null))))
                .isInstanceOf(AppException.class);

        verify(repository, never()).saveAll(anyList());
    }
}
