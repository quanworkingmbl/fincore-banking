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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest
class SchemaMigrationIT {

    static final UUID CLEARING = UUID.fromString("00000000-0000-0000-0000-0000000000c1");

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
    void externalClearingSeeded() {
        String type = jdbc.queryForObject(
                "SELECT account_type FROM ledger_accounts WHERE id = ?", String.class, CLEARING);
        assertThat(type).isEqualTo("EXTERNAL_CLEARING");
    }

    private UUID[] createUserWallet(String email, String phone, String accNo) {
        UUID userId = UUID.randomUUID();
        UUID ledgerId = UUID.randomUUID();
        UUID walletId = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id,email,phone,password_hash,full_name) VALUES (?,?,?,?,?)",
                userId, email, phone, "h", "A");
        jdbc.update("INSERT INTO ledger_accounts(id,account_type,name) VALUES (?,'USER_WALLET','w')", ledgerId);
        jdbc.update("INSERT INTO wallets(id,user_id,ledger_account_id,account_number) VALUES (?,?,?,?)",
                walletId, userId, ledgerId, accNo);
        return new UUID[] {userId, walletId, ledgerId};
    }

    @Test
    void ledgerIsAppendOnlyAndConstraintsHold() {
        UUID[] a = createUserWallet("a@x.com", "0900000001", "1234567890");
        UUID txId = UUID.randomUUID();
        jdbc.update("INSERT INTO transactions(id,reference_code,type,to_wallet_id,amount)"
                + " VALUES (?,?,'DEPOSIT',?,?)", txId, "REF1", a[1], new BigDecimal("10"));
        jdbc.update("INSERT INTO ledger_entries(transaction_id,ledger_account_id,side,amount)"
                + " VALUES (?,?,'DEBIT',10)", txId, CLEARING);
        jdbc.update("INSERT INTO ledger_entries(transaction_id,ledger_account_id,side,amount,balance_after)"
                + " VALUES (?,?,'CREDIT',10,10)", txId, a[2]);

        BigDecimal net = jdbc.queryForObject(
                "SELECT SUM(CASE side WHEN 'DEBIT' THEN amount ELSE -amount END) FROM ledger_entries",
                BigDecimal.class);
        assertThat(net).isEqualByComparingTo("0");

        assertThatThrownBy(() -> jdbc.update("UPDATE ledger_entries SET amount = 1"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM ledger_entries"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE wallets SET balance = -1 WHERE id = ?", a[1]))
                .isInstanceOf(DataAccessException.class);
        // TRANSFER phải có đủ 2 ví và khác nhau
        assertThatThrownBy(() -> jdbc.update("INSERT INTO transactions(reference_code,type,from_wallet_id,to_wallet_id,amount)"
                + " VALUES ('REF2','TRANSFER',?,?,5)", a[1], a[1]))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void idempotencyKeyUniquePerUserOperation() {
        UUID[] b = createUserWallet("b@x.com", "0900000002", "1234567891");
        String sql = "INSERT INTO idempotency_records(user_id,operation,idempotency_key,request_hash)"
                + " VALUES (?,?,?,?)";
        jdbc.update(sql, b[0], "TRANSFER", "k1", "h");
        jdbc.update(sql, b[0], "DEPOSIT", "k1", "h"); // operation khác: được
        assertThatThrownBy(() -> jdbc.update(sql, b[0], "TRANSFER", "k1", "h2"))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void processedEventsUniquePerConsumer() {
        UUID eventId = UUID.randomUUID();
        String sql = "INSERT INTO processed_events(consumer_name,event_id) VALUES (?,?)";
        jdbc.update(sql, "notification-group", eventId);
        jdbc.update(sql, "fraud-audit-group", eventId);
        assertThatThrownBy(() -> jdbc.update(sql, "notification-group", eventId))
                .isInstanceOf(DataAccessException.class);
    }
}
