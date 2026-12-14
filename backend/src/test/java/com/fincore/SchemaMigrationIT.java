package com.fincore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@Testcontainers
@SpringBootTest
class SchemaMigrationIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", postgres::getJdbcUrl);
        r.add("spring.datasource.username", postgres::getUsername);
        r.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void systemWalletSeeded() {
        BigDecimal balance = jdbc.queryForObject(
                "SELECT balance FROM wallets WHERE is_system = TRUE", BigDecimal.class);
        assertThat(balance).isEqualByComparingTo("100000000000000");
    }

    @Test
    void ledgerIsAppendOnly() {
        UUID sys = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID userId = UUID.randomUUID();
        UUID walletId = UUID.randomUUID();
        UUID txId = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id,email,phone,password_hash,full_name) VALUES (?,?,?,?,?)",
                userId, "a@x.com", "0900000001", "h", "A");
        jdbc.update("INSERT INTO wallets(id,user_id,account_number) VALUES (?,?,?)", walletId, userId, "1234567890");
        jdbc.update("INSERT INTO transactions(id,reference_code,from_wallet_id,to_wallet_id,amount,type,idempotency_key)"
                + " VALUES (?,?,?,?,?,?,?)", txId, "REF1", sys, walletId, new BigDecimal("10"), "DEPOSIT", "k1");
        jdbc.update("INSERT INTO ledger_entries(transaction_id,wallet_id,entry_type,amount,balance_after)"
                + " VALUES (?,?,'CREDIT',10,10)", txId, walletId);

        assertThatThrownBy(() -> jdbc.update("UPDATE ledger_entries SET amount = 1"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM ledger_entries"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE wallets SET balance = -1 WHERE id = ?", walletId))
                .isInstanceOf(DataAccessException.class);
    }
}
