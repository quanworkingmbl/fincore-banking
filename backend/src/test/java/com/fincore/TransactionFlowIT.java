package com.fincore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fincore.common.exception.AppException;
import com.fincore.common.exception.ErrorCode;
import com.fincore.ledger.service.LedgerAccountService;
import com.fincore.transaction.dto.DepositRequest;
import com.fincore.transaction.dto.TransferRequest;
import com.fincore.transaction.service.TransactionService;
import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(properties = "management.health.mail.enabled=false")
@AutoConfigureMockMvc
class TransactionFlowIT {

    private static final Pattern OTP_PATTERN = Pattern.compile("\\b(\\d{6})\\b");

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", postgres::getJdbcUrl);
        r.add("spring.datasource.username", postgres::getUsername);
        r.add("spring.datasource.password", postgres::getPassword);
        r.add("spring.datasource.hikari.maximum-pool-size", () -> "25");
        r.add("spring.data.redis.host", redis::getHost);
        r.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    static final AtomicInteger PHONE_SEQ = new AtomicInteger(5000);

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    TransactionService transactionService;
    @MockBean
    JavaMailSender mailSender;

    record TestUser(UUID userId, UUID walletId, UUID ledgerAccountId, String accountNumber, String accessToken) {
    }

    record OtpChallenge(String challengeId, String otp) {
    }

    private OtpChallenge requestOtp(String accessToken, String toAccountNumber, long amount) throws Exception {
        reset(mailSender);
        String res = mvc.perform(post("/api/v1/transfers/otp-challenges")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"" + toAccountNumber + "\",\"amount\":" + amount + "}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String challengeId = JsonPath.read(res, "$.data.challengeId");

        ArgumentCaptor<SimpleMailMessage> captor = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(captor.capture());
        String body = captor.getValue().getText();
        Matcher matcher = OTP_PATTERN.matcher(body == null ? "" : body);
        assertThat(matcher.find()).isTrue();
        return new OtpChallenge(challengeId, matcher.group(1));
    }

    private String newKey() {
        return UUID.randomUUID().toString();
    }

    private TestUser registerAndLogin() throws Exception {
        String email = UUID.randomUUID().toString().substring(0, 8) + "@tx.test";
        String phone = "09" + String.format("%08d", PHONE_SEQ.incrementAndGet());
        String regBody = "{\"email\":\"" + email + "\",\"password\":\"Passw0rd!\",\"fullName\":\"Test User\","
                + "\"phone\":\"" + phone + "\"}";
        String regRes = mvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON).content(regBody))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID userId = UUID.fromString(JsonPath.read(regRes, "$.data.userId"));
        String accountNumber = JsonPath.read(regRes, "$.data.accountNumber");

        String loginBody = "{\"email\":\"" + email + "\",\"password\":\"Passw0rd!\"}";
        String loginRes = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON).content(loginBody))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String access = JsonPath.read(loginRes, "$.data.accessToken");

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT id, ledger_account_id FROM wallets WHERE user_id = ?", userId);
        return new TestUser(userId, (UUID) row.get("id"), (UUID) row.get("ledger_account_id"),
                accountNumber, access);
    }

    private void assertLedgerAndWalletsReconciled() {
        BigDecimal net = jdbc.queryForObject(
                "SELECT COALESCE(SUM(CASE side WHEN 'DEBIT' THEN amount ELSE -amount END), 0) FROM ledger_entries",
                BigDecimal.class);
        assertThat(net).isEqualByComparingTo("0");

        Integer mismatched = jdbc.queryForObject(
                "SELECT count(*) FROM wallets w "
                        + "JOIN (SELECT ledger_account_id, SUM(CASE side WHEN 'CREDIT' THEN amount ELSE -amount END) s "
                        + "      FROM ledger_entries GROUP BY 1) l ON l.ledger_account_id = w.ledger_account_id "
                        + "WHERE w.balance <> l.s",
                Integer.class);
        assertThat(mismatched).isZero();
    }

    @Test
    void depositAndWithdrawFlowAndLedgerEntries() throws Exception {
        TestUser u = registerAndLogin();

        // Nạp tiền
        String depRes = mvc.perform(post("/api/v1/wallets/deposits")
                        .header("Authorization", "Bearer " + u.accessToken())
                        .header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":500000,\"description\":\"Nap lan dau\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.type", is("DEPOSIT")))
                .andExpect(jsonPath("$.data.status", is("COMPLETED")))
                .andExpect(jsonPath("$.data.amount", is(500000)))
                .andExpect(jsonPath("$.data.currency", is("VND")))
                .andExpect(jsonPath("$.data.balanceAfter", is(500000)))
                .andExpect(jsonPath("$.data.referenceCode", notNullValue()))
                .andReturn().getResponse().getContentAsString();
        UUID depTxId = UUID.fromString(JsonPath.read(depRes, "$.data.transactionId"));

        // Kiểm tra ledger entries DEPOSIT: DEBIT EXTERNAL_CLEARING (balance_after NULL), CREDIT wallet
        List<Map<String, Object>> depEntries = jdbc.queryForList(
                "SELECT ledger_account_id, side, amount, balance_after FROM ledger_entries "
                        + "WHERE transaction_id = ? ORDER BY side", depTxId);
        assertThat(depEntries).hasSize(2);
        Map<String, Object> credit = depEntries.get(0);
        Map<String, Object> debit = depEntries.get(1);
        assertThat(credit.get("side")).isEqualTo("CREDIT");
        assertThat(credit.get("ledger_account_id")).isEqualTo(u.ledgerAccountId());
        assertThat((BigDecimal) credit.get("balance_after")).isEqualByComparingTo("500000");
        assertThat(debit.get("side")).isEqualTo("DEBIT");
        assertThat(debit.get("ledger_account_id")).isEqualTo(LedgerAccountService.EXTERNAL_CLEARING_ACCOUNT_ID);
        assertThat(debit.get("balance_after")).isNull();

        // Rút tiền
        String wdRes = mvc.perform(post("/api/v1/wallets/withdrawals")
                        .header("Authorization", "Bearer " + u.accessToken())
                        .header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":150000,\"description\":\"Rut tien\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.type", is("WITHDRAW")))
                .andExpect(jsonPath("$.data.status", is("COMPLETED")))
                .andExpect(jsonPath("$.data.balanceAfter", is(350000)))
                .andReturn().getResponse().getContentAsString();
        UUID wdTxId = UUID.fromString(JsonPath.read(wdRes, "$.data.transactionId"));

        List<Map<String, Object>> wdEntries = jdbc.queryForList(
                "SELECT ledger_account_id, side, amount, balance_after FROM ledger_entries "
                        + "WHERE transaction_id = ? ORDER BY side", wdTxId);
        assertThat(wdEntries).hasSize(2);
        assertThat(wdEntries.get(0).get("side")).isEqualTo("CREDIT");
        assertThat(wdEntries.get(0).get("ledger_account_id"))
                .isEqualTo(LedgerAccountService.EXTERNAL_CLEARING_ACCOUNT_ID);
        assertThat(wdEntries.get(0).get("balance_after")).isNull();
        assertThat(wdEntries.get(1).get("side")).isEqualTo("DEBIT");
        assertThat(wdEntries.get(1).get("ledger_account_id")).isEqualTo(u.ledgerAccountId());
        assertThat((BigDecimal) wdEntries.get(1).get("balance_after")).isEqualByComparingTo("350000");

        mvc.perform(get("/api/v1/wallets/me").header("Authorization", "Bearer " + u.accessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.balance", is(350000)));

        assertLedgerAndWalletsReconciled();
    }

    @Test
    void depositAndWithdrawValidationAndErrors() throws Exception {
        TestUser u = registerAndLogin();

        // Số thập phân, 0, âm, vượt hạn mức
        mvc.perform(post("/api/v1/wallets/deposits")
                        .header("Authorization", "Bearer " + u.accessToken())
                        .header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":100.5}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is("VALIDATION_ERROR")));
        mvc.perform(post("/api/v1/wallets/deposits")
                        .header("Authorization", "Bearer " + u.accessToken())
                        .header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is("VALIDATION_ERROR")));
        mvc.perform(post("/api/v1/wallets/deposits")
                        .header("Authorization", "Bearer " + u.accessToken())
                        .header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":-100}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is("VALIDATION_ERROR")));
        mvc.perform(post("/api/v1/wallets/deposits")
                        .header("Authorization", "Bearer " + u.accessToken())
                        .header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":500000001}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is("VALIDATION_ERROR")));

        // Rút quá số dư
        mvc.perform(post("/api/v1/wallets/withdrawals")
                        .header("Authorization", "Bearer " + u.accessToken())
                        .header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":1000}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code", is("INSUFFICIENT_BALANCE")));

        // Khóa ví -> không cho nạp hoặc rút
        jdbc.update("UPDATE wallets SET status = 'FROZEN' WHERE id = ?", u.walletId());
        mvc.perform(post("/api/v1/wallets/deposits")
                        .header("Authorization", "Bearer " + u.accessToken())
                        .header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":1000}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code", is("WALLET_FROZEN")));
        mvc.perform(post("/api/v1/wallets/withdrawals")
                        .header("Authorization", "Bearer " + u.accessToken())
                        .header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":1000}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code", is("WALLET_FROZEN")));
    }

    @Test
    void transferHappyPathAndErrorCases() throws Exception {
        TestUser a = registerAndLogin();
        TestUser b = registerAndLogin();
        transactionService.deposit(a.userId(), new DepositRequest(new BigDecimal("300000"), "seed"));

        // Chuyển tiền thành công A -> B
        OtpChallenge otp1 = requestOtp(a.accessToken(), b.accountNumber(), 120000);
        String txRes = mvc.perform(post("/api/v1/transfers")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"" + b.accountNumber()
                                + "\",\"amount\":120000,\"description\":\"Tra tien\","
                                + "\"challengeId\":\"" + otp1.challengeId() + "\",\"otp\":\"" + otp1.otp() + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.type", is("TRANSFER")))
                .andExpect(jsonPath("$.data.status", is("COMPLETED")))
                .andExpect(jsonPath("$.data.amount", is(120000)))
                .andExpect(jsonPath("$.data.balanceAfter", is(180000)))
                .andReturn().getResponse().getContentAsString();
        UUID txId = UUID.fromString(JsonPath.read(txRes, "$.data.transactionId"));

        List<Map<String, Object>> entries = jdbc.queryForList(
                "SELECT ledger_account_id, side, amount, balance_after FROM ledger_entries "
                        + "WHERE transaction_id = ? ORDER BY side", txId);
        assertThat(entries).hasSize(2);
        assertThat(entries.get(0).get("side")).isEqualTo("CREDIT");
        assertThat(entries.get(0).get("ledger_account_id")).isEqualTo(b.ledgerAccountId());
        assertThat((BigDecimal) entries.get(0).get("balance_after")).isEqualByComparingTo("120000");
        assertThat(entries.get(1).get("side")).isEqualTo("DEBIT");
        assertThat(entries.get(1).get("ledger_account_id")).isEqualTo(a.ledgerAccountId());
        assertThat((BigDecimal) entries.get(1).get("balance_after")).isEqualByComparingTo("180000");

        // Chuyển cho chính mình
        OtpChallenge otpSelf = requestOtp(a.accessToken(), a.accountNumber(), 1000);
        mvc.perform(post("/api/v1/transfers")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"" + a.accountNumber() + "\",\"amount\":1000,"
                                + "\"challengeId\":\"" + otpSelf.challengeId() + "\",\"otp\":\"" + otpSelf.otp() + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code", is("SELF_TRANSFER_NOT_ALLOWED")));

        // Người nhận không tồn tại
        OtpChallenge otpMissing = requestOtp(a.accessToken(), "0000000000", 1000);
        mvc.perform(post("/api/v1/transfers")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"0000000000\",\"amount\":1000,"
                                + "\"challengeId\":\"" + otpMissing.challengeId() + "\",\"otp\":\"" + otpMissing.otp() + "\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code", is("WALLET_NOT_FOUND")));

        // Không đủ số dư
        OtpChallenge otpInsuff = requestOtp(a.accessToken(), b.accountNumber(), 500000);
        mvc.perform(post("/api/v1/transfers")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"" + b.accountNumber() + "\",\"amount\":500000,"
                                + "\"challengeId\":\"" + otpInsuff.challengeId() + "\",\"otp\":\"" + otpInsuff.otp() + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code", is("INSUFFICIENT_BALANCE")));

        // Ví nhận bị khóa
        jdbc.update("UPDATE wallets SET status = 'FROZEN' WHERE id = ?", b.walletId());
        OtpChallenge otpFrozenB = requestOtp(a.accessToken(), b.accountNumber(), 1000);
        mvc.perform(post("/api/v1/transfers")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"" + b.accountNumber() + "\",\"amount\":1000,"
                                + "\"challengeId\":\"" + otpFrozenB.challengeId() + "\",\"otp\":\"" + otpFrozenB.otp() + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code", is("WALLET_FROZEN")));

        // Mở ví nhận, khóa ví gửi
        jdbc.update("UPDATE wallets SET status = 'ACTIVE' WHERE id = ?", b.walletId());
        jdbc.update("UPDATE wallets SET status = 'FROZEN' WHERE id = ?", a.walletId());
        OtpChallenge otpFrozenA = requestOtp(a.accessToken(), b.accountNumber(), 1000);
        mvc.perform(post("/api/v1/transfers")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"" + b.accountNumber() + "\",\"amount\":1000,"
                                + "\"challengeId\":\"" + otpFrozenA.challengeId() + "\",\"otp\":\"" + otpFrozenA.otp() + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code", is("WALLET_FROZEN")));

        assertLedgerAndWalletsReconciled();
    }

    @Test
    void concurrentBidirectionalTransfersNoDeadlock() throws Exception {
        TestUser a = registerAndLogin();
        TestUser b = registerAndLogin();
        transactionService.deposit(a.userId(), new DepositRequest(new BigDecimal("1000000"), "seed A"));
        transactionService.deposit(b.userId(), new DepositRequest(new BigDecimal("1000000"), "seed B"));

        int perDirection = 20;
        int totalTasks = perDirection * 2;
        ExecutorService pool = Executors.newFixedThreadPool(20);
        CountDownLatch ready = new CountDownLatch(20);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(totalTasks);
        AtomicInteger succeeded = new AtomicInteger();
        List<Throwable> errors = new CopyOnWriteArrayList<>();

        for (int i = 0; i < perDirection; i++) {
            pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    transactionService.transfer(a.userId(),
                            new TransferRequest(b.accountNumber(), new BigDecimal("10000"), "A->B", null, null));
                    succeeded.incrementAndGet();
                } catch (Throwable t) {
                    errors.add(t);
                } finally {
                    done.countDown();
                }
            });
            pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    transactionService.transfer(b.userId(),
                            new TransferRequest(a.accountNumber(), new BigDecimal("5000"), "B->A", null, null));
                    succeeded.incrementAndGet();
                } catch (Throwable t) {
                    errors.add(t);
                } finally {
                    done.countDown();
                }
            });
        }

        assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
        start.countDown();
        assertThat(done.await(30, TimeUnit.SECONDS)).isTrue();
        pool.shutdownNow();

        assertThat(errors).isEmpty();
        assertThat(succeeded.get()).isEqualTo(totalTasks);

        BigDecimal balA = jdbc.queryForObject("SELECT balance FROM wallets WHERE id = ?",
                BigDecimal.class, a.walletId());
        BigDecimal balB = jdbc.queryForObject("SELECT balance FROM wallets WHERE id = ?",
                BigDecimal.class, b.walletId());
        // A: 1_000_000 - 20*10_000 + 20*5_000 = 900_000
        // B: 1_000_000 + 20*10_000 - 20*5_000 = 1_100_000
        assertThat(balA).isEqualByComparingTo("900000");
        assertThat(balB).isEqualByComparingTo("1100000");
        assertLedgerAndWalletsReconciled();
    }

    @Test
    void concurrentTransfersPreventDoubleSpend() throws Exception {
        TestUser a = registerAndLogin();
        TestUser b = registerAndLogin();
        transactionService.deposit(a.userId(), new DepositRequest(new BigDecimal("100000"), "seed A"));

        int attempts = 15;
        ExecutorService pool = Executors.newFixedThreadPool(attempts);
        CountDownLatch ready = new CountDownLatch(attempts);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(attempts);
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger insufficient = new AtomicInteger();
        List<Throwable> unexpected = new CopyOnWriteArrayList<>();

        for (int i = 0; i < attempts; i++) {
            pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    transactionService.transfer(a.userId(),
                            new TransferRequest(b.accountNumber(), new BigDecimal("30000"), "race", null, null));
                    succeeded.incrementAndGet();
                } catch (AppException ex) {
                    if (ex.getErrorCode() == ErrorCode.INSUFFICIENT_BALANCE) {
                        insufficient.incrementAndGet();
                    } else {
                        unexpected.add(ex);
                    }
                } catch (Throwable t) {
                    unexpected.add(t);
                } finally {
                    done.countDown();
                }
            });
        }

        assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
        start.countDown();
        assertThat(done.await(30, TimeUnit.SECONDS)).isTrue();
        pool.shutdownNow();

        assertThat(unexpected).isEmpty();
        assertThat(succeeded.get()).isEqualTo(3);
        assertThat(insufficient.get()).isEqualTo(12);

        BigDecimal balA = jdbc.queryForObject("SELECT balance FROM wallets WHERE id = ?",
                BigDecimal.class, a.walletId());
        BigDecimal balB = jdbc.queryForObject("SELECT balance FROM wallets WHERE id = ?",
                BigDecimal.class, b.walletId());
        assertThat(balA).isEqualByComparingTo("10000");
        assertThat(balB).isEqualByComparingTo("90000");
        assertLedgerAndWalletsReconciled();
    }
}
