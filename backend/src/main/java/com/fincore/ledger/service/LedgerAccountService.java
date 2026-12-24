package com.fincore.ledger.service;

import com.fincore.ledger.entity.LedgerAccount;
import com.fincore.ledger.entity.LedgerAccountType;
import com.fincore.ledger.repository.LedgerAccountRepository;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class LedgerAccountService {

    public static final UUID EXTERNAL_CLEARING_ACCOUNT_ID =
            UUID.fromString("00000000-0000-0000-0000-0000000000c1");

    private final LedgerAccountRepository repository;

    /** Tạo tài khoản kế toán cho ví user; tham gia transaction của caller. */
    @Transactional
    public UUID createUserWalletAccount(String name) {
        return repository.save(new LedgerAccount(LedgerAccountType.USER_WALLET, name)).getId();
    }

    public UUID getExternalClearingAccountId() {
        return EXTERNAL_CLEARING_ACCOUNT_ID;
    }
}
