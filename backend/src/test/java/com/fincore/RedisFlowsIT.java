package com.fincore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fincore.transaction.dto.DepositRequest;
import com.fincore.transaction.dto.TransactionResponse;
import com.fincore.transaction.idempotency.IdempotencyOperation;
import com.fincore.transaction.idempotency.IdempotencyService;
import com.fincore.transaction.service.TransactionService;
import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(properties = "management.health.mail.enabled=false")
@AutoConfigureMockMvc
class RedisFlowsIT {

    private static final Pattern OTP_PATTERN = Pattern.compile("\\b(\\d{6})\\b");
    private static final AtomicInteger PHONE_SEQ = new AtomicInteger(8000);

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

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    StringRedisTemplate redisTemplate;
    @Autowired
    IdempotencyService idempotencyService;
    @Autowired
    TransactionService transactionService;
    @MockBean
    JavaMailSender mailSender;

    record TestUser(UUID userId, UUID walletId, String accountNumber, String accessToken) {
    }

    record OtpChallenge(String challengeId, String otp) {
    }

    @BeforeEach
    void clearRedis() {
        flushRedis();
        reset(mailSender);
    }

    private void flushRedis() {
        redisTemplate.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
    }

    private TestUser registerAndLogin() throws Exception {
        String email = UUID.randomUUID().toString().substring(0, 8) + "@redis.test";
        String phone = "09" + String.format("%08d", PHONE_SEQ.incrementAndGet());
        String regRes = mvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"Passw0rd!\","
                                + "\"fullName\":\"Redis User\",\"phone\":\"" + phone + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID userId = UUID.fromString(JsonPath.read(regRes, "$.data.userId"));
        String accountNumber = JsonPath.read(regRes, "$.data.accountNumber");

        String loginRes = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"Passw0rd!\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String access = JsonPath.read(loginRes, "$.data.accessToken");

        UUID walletId = jdbc.queryForObject("SELECT id FROM wallets WHERE user_id = ?", UUID.class, userId);
        return new TestUser(userId, walletId, accountNumber, access);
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

    private String wrongOtp(String realOtp) {
        return realOtp.equals("000000") ? "111111" : "000000";
    }

    @Test
    void idempotencyReplayConflictAndHeaderValidation() throws Exception {
        TestUser a = registerAndLogin();
        TestUser b = registerAndLogin();

        // Missing or blank Idempotency-Key -> 400
        mvc.perform(post("/api/v1/wallets/deposits")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":10000}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is("VALIDATION_ERROR")));
        mvc.perform(post("/api/v1/wallets/deposits")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", "   ")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":10000}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is("VALIDATION_ERROR")));

        // Deposit replay
        String sharedKey = "shared-key-" + UUID.randomUUID();
        String dep1 = mvc.perform(post("/api/v1/wallets/deposits")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", sharedKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":500000,\"description\":\"nap\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String dep2 = mvc.perform(post("/api/v1/wallets/deposits")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", sharedKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":500000,\"description\":\"nap\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat((String) JsonPath.read(dep2, "$.data.transactionId"))
                .isEqualTo(JsonPath.read(dep1, "$.data.transactionId"));
        assertThat((String) JsonPath.read(dep2, "$.data.referenceCode"))
                .isEqualTo(JsonPath.read(dep1, "$.data.referenceCode"));
        assertThat((Integer) JsonPath.read(dep2, "$.data.balanceAfter"))
                .isEqualTo(JsonPath.read(dep1, "$.data.balanceAfter"));

        // Same key with different payload -> 409 IDEMPOTENCY_KEY_CONFLICT
        mvc.perform(post("/api/v1/wallets/deposits")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", sharedKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":600000,\"description\":\"nap\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code", is("IDEMPOTENCY_KEY_CONFLICT")));

        // Same key for different operation (WITHDRAW) succeeds
        String wd1 = mvc.perform(post("/api/v1/wallets/withdrawals")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", sharedKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":100000,\"description\":\"rut\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String wd2 = mvc.perform(post("/api/v1/wallets/withdrawals")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", sharedKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":100000,\"description\":\"rut\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat((String) JsonPath.read(wd2, "$.data.transactionId"))
                .isEqualTo(JsonPath.read(wd1, "$.data.transactionId"));

        // Same key for different user succeeds
        mvc.perform(post("/api/v1/wallets/deposits")
                        .header("Authorization", "Bearer " + b.accessToken())
                        .header("Idempotency-Key", sharedKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":50000,\"description\":\"nap\"}"))
                .andExpect(status().isOk());

        // Transfer replay (after OTP consumed) and conflicts on receiver/description/amount
        OtpChallenge otp = requestOtp(a.accessToken(), b.accountNumber(), 100000);
        String tx1 = mvc.perform(post("/api/v1/transfers")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", sharedKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"" + b.accountNumber()
                                + "\",\"amount\":100000,\"description\":\"chuyen\","
                                + "\"challengeId\":\"" + otp.challengeId() + "\",\"otp\":\"" + otp.otp() + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String tx2 = mvc.perform(post("/api/v1/transfers")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", sharedKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"" + b.accountNumber()
                                + "\",\"amount\":100000,\"description\":\"chuyen\","
                                + "\"challengeId\":\"" + otp.challengeId() + "\",\"otp\":\"" + otp.otp() + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat((String) JsonPath.read(tx2, "$.data.transactionId"))
                .isEqualTo(JsonPath.read(tx1, "$.data.transactionId"));

        // Conflict when receiver or description changes with same key
        mvc.perform(post("/api/v1/transfers")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", sharedKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"0000000000\",\"amount\":100000,\"description\":\"chuyen\","
                                + "\"challengeId\":\"" + otp.challengeId() + "\",\"otp\":\"" + otp.otp() + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code", is("IDEMPOTENCY_KEY_CONFLICT")));
        mvc.perform(post("/api/v1/transfers")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", sharedKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"" + b.accountNumber()
                                + "\",\"amount\":100000,\"description\":\"khac\","
                                + "\"challengeId\":\"" + otp.challengeId() + "\",\"otp\":\"" + otp.otp() + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code", is("IDEMPOTENCY_KEY_CONFLICT")));

        BigDecimal balA = jdbc.queryForObject("SELECT balance FROM wallets WHERE id = ?",
                BigDecimal.class, a.walletId());
        BigDecimal balB = jdbc.queryForObject("SELECT balance FROM wallets WHERE id = ?",
                BigDecimal.class, b.walletId());
        // A: 500k - 100k - 100k = 300k; B: 50k + 100k = 150k
        assertThat(balA).isEqualByComparingTo("300000");
        assertThat(balB).isEqualByComparingTo("150000");
        assertLedgerAndWalletsReconciled();
    }

    @Test
    void idempotencySurvivesRedisFlush() throws Exception {
        TestUser a = registerAndLogin();
        TestUser b = registerAndLogin();
        transactionService.deposit(a.userId(), new DepositRequest(new BigDecimal("200000"), "seed"));

        String key = "flush-key-" + UUID.randomUUID();
        OtpChallenge otp = requestOtp(a.accessToken(), b.accountNumber(), 75000);
        String tx1 = mvc.perform(post("/api/v1/transfers")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"" + b.accountNumber()
                                + "\",\"amount\":75000,\"description\":\"db-first\","
                                + "\"challengeId\":\"" + otp.challengeId() + "\",\"otp\":\"" + otp.otp() + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        flushRedis();

        // Retry with same key & payload returns cached DB response (no double deduction, no OTP error)
        String tx2 = mvc.perform(post("/api/v1/transfers")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"" + b.accountNumber()
                                + "\",\"amount\":75000,\"description\":\"db-first\","
                                + "\"challengeId\":\"" + otp.challengeId() + "\",\"otp\":\"" + otp.otp() + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat((String) JsonPath.read(tx2, "$.data.transactionId"))
                .isEqualTo(JsonPath.read(tx1, "$.data.transactionId"));

        // Retry with different payload after flush still returns 409 IDEMPOTENCY_KEY_CONFLICT
        mvc.perform(post("/api/v1/transfers")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"" + b.accountNumber()
                                + "\",\"amount\":80000,\"description\":\"db-first\","
                                + "\"challengeId\":\"" + otp.challengeId() + "\",\"otp\":\"" + otp.otp() + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code", is("IDEMPOTENCY_KEY_CONFLICT")));

        BigDecimal balA = jdbc.queryForObject("SELECT balance FROM wallets WHERE id = ?",
                BigDecimal.class, a.walletId());
        assertThat(balA).isEqualByComparingTo("125000");
        assertLedgerAndWalletsReconciled();
    }

    @Test
    void idempotencyConcurrentDuplicatesHttpAndDbRace() throws Exception {
        TestUser a = registerAndLogin();
        transactionService.deposit(a.userId(), new DepositRequest(new BigDecimal("500000"), "seed"));

        // 1) 8 concurrent HTTP withdrawals with same Idempotency-Key
        String httpKey = "http-race-" + UUID.randomUUID();
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        List<MvcResult> results = new CopyOnWriteArrayList<>();
        List<Throwable> errors = new CopyOnWriteArrayList<>();

        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    MvcResult r = mvc.perform(post("/api/v1/wallets/withdrawals")
                                    .header("Authorization", "Bearer " + a.accessToken())
                                    .header("Idempotency-Key", httpKey)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("{\"amount\":100000,\"description\":\"race\"}"))
                            .andReturn();
                    results.add(r);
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

        assertThat(errors).isEmpty();
        int okCount = 0;
        String txId = null;
        for (MvcResult r : results) {
            int st = r.getResponse().getStatus();
            String body = r.getResponse().getContentAsString();
            if (st == 200) {
                okCount++;
                String currentTxId = JsonPath.read(body, "$.data.transactionId");
                if (txId == null) {
                    txId = currentTxId;
                } else {
                    assertThat(currentTxId).isEqualTo(txId);
                }
            } else {
                assertThat(st).isEqualTo(409);
                assertThat((String) JsonPath.read(body, "$.code"))
                        .isEqualTo("DUPLICATE_REQUEST_IN_PROGRESS");
            }
        }
        assertThat(okCount).isGreaterThanOrEqualTo(1);

        // 2) 8 concurrent direct DB calls bypassing Redis
        String dbKey = "db-race-" + UUID.randomUUID();
        String hash = idempotencyService.computeRequestHash(
                IdempotencyOperation.DEPOSIT, null, new BigDecimal("50000"), "VND", "db-race");
        CountDownLatch ready2 = new CountDownLatch(threads);
        CountDownLatch start2 = new CountDownLatch(1);
        CountDownLatch done2 = new CountDownLatch(threads);
        List<TransactionResponse> dbResponses = new CopyOnWriteArrayList<>();
        List<Throwable> dbErrors = new CopyOnWriteArrayList<>();

        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                ready2.countDown();
                try {
                    start2.await();
                    TransactionResponse res = idempotencyService.executeInTransaction(
                            a.userId(),
                            IdempotencyOperation.DEPOSIT,
                            dbKey,
                            hash,
                            () -> transactionService.deposit(
                                    a.userId(), new DepositRequest(new BigDecimal("50000"), "db-race")));
                    dbResponses.add(res);
                } catch (Throwable t) {
                    dbErrors.add(t);
                } finally {
                    done2.countDown();
                }
            });
        }
        assertThat(ready2.await(10, TimeUnit.SECONDS)).isTrue();
        start2.countDown();
        assertThat(done2.await(30, TimeUnit.SECONDS)).isTrue();
        pool.shutdownNow();

        assertThat(dbErrors).isEmpty();
        assertThat(dbResponses).hasSize(threads);
        UUID firstDbTxId = dbResponses.get(0).transactionId();
        assertThat(dbResponses).allMatch(r -> r.transactionId().equals(firstDbTxId));

        BigDecimal balA = jdbc.queryForObject("SELECT balance FROM wallets WHERE id = ?",
                BigDecimal.class, a.walletId());
        // 500k - 100k + 50k = 450k
        assertThat(balA).isEqualByComparingTo("450000");
        assertLedgerAndWalletsReconciled();
    }

    @Test
    void idempotencyRollbackReleasesLockAndDbRow() throws Exception {
        TestUser a = registerAndLogin();
        String key = "rollback-key-" + UUID.randomUUID();

        mvc.perform(post("/api/v1/wallets/withdrawals")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":100000,\"description\":\"fail\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code", is("INSUFFICIENT_BALANCE")));

        Integer dbRows = jdbc.queryForObject(
                "SELECT count(*) FROM idempotency_records WHERE user_id = ? AND idempotency_key = ?",
                Integer.class, a.userId(), key);
        assertThat(dbRows).isZero();
        String redisKey = "idem:" + a.userId() + ":WITHDRAW:" + key;
        assertThat(redisTemplate.hasKey(redisKey)).isFalse();

        // Deposit funds then retry with the exact same key -> succeeds
        transactionService.deposit(a.userId(), new DepositRequest(new BigDecimal("200000"), "seed"));
        mvc.perform(post("/api/v1/wallets/withdrawals")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":100000,\"description\":\"fail\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.balanceAfter", is(100000)));
        assertLedgerAndWalletsReconciled();
    }

    @Test
    void otpContextBindingAndLockout() throws Exception {
        TestUser a = registerAndLogin();
        TestUser b = registerAndLogin();
        TestUser c = registerAndLogin();
        transactionService.deposit(a.userId(), new DepositRequest(new BigDecimal("500000"), "seed"));

        // Stored hashed with TTL > 0 (plaintext OTP not stored in Redis)
        OtpChallenge otp = requestOtp(a.accessToken(), b.accountNumber(), 50000);
        String otpKey = "otp:challenge:" + otp.challengeId();
        Long ttl = redisTemplate.getExpire(otpKey);
        assertThat(ttl).isNotNull().isPositive();
        Map<Object, Object> hashEntries = redisTemplate.opsForHash().entries(otpKey);
        assertThat(hashEntries.values().stream().map(Object::toString))
                .noneMatch(v -> v.equals(otp.otp()));

        // Context mismatch: wrong amount, wrong receiver, wrong user
        mvc.perform(post("/api/v1/transfers")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"" + b.accountNumber() + "\",\"amount\":60000,"
                                + "\"challengeId\":\"" + otp.challengeId() + "\",\"otp\":\"" + otp.otp() + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code", is("INVALID_OTP")));
        mvc.perform(post("/api/v1/transfers")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"" + c.accountNumber() + "\",\"amount\":50000,"
                                + "\"challengeId\":\"" + otp.challengeId() + "\",\"otp\":\"" + otp.otp() + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code", is("INVALID_OTP")));
        mvc.perform(post("/api/v1/transfers")
                        .header("Authorization", "Bearer " + c.accessToken())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"" + b.accountNumber() + "\",\"amount\":50000,"
                                + "\"challengeId\":\"" + otp.challengeId() + "\",\"otp\":\"" + otp.otp() + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code", is("INVALID_OTP")));

        // 1st and 2nd wrong OTP -> INVALID_OTP; 3rd -> OTP_LOCKED; 4th with right OTP -> OTP_LOCKED
        String bad = wrongOtp(otp.otp());
        for (int attempt = 1; attempt <= 2; attempt++) {
            mvc.perform(post("/api/v1/transfers")
                            .header("Authorization", "Bearer " + a.accessToken())
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"toAccountNumber\":\"" + b.accountNumber() + "\",\"amount\":50000,"
                                    + "\"challengeId\":\"" + otp.challengeId() + "\",\"otp\":\"" + bad + "\"}"))
                    .andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.code", is("INVALID_OTP")));
        }
        mvc.perform(post("/api/v1/transfers")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"" + b.accountNumber() + "\",\"amount\":50000,"
                                + "\"challengeId\":\"" + otp.challengeId() + "\",\"otp\":\"" + bad + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code", is("OTP_LOCKED")));
        mvc.perform(post("/api/v1/transfers")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"" + b.accountNumber() + "\",\"amount\":50000,"
                                + "\"challengeId\":\"" + otp.challengeId() + "\",\"otp\":\"" + otp.otp() + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code", is("OTP_LOCKED")));

        assertLedgerAndWalletsReconciled();
    }

    @Test
    void otpExpirySingleUseAndRollback() throws Exception {
        TestUser a = registerAndLogin();
        TestUser b = registerAndLogin();
        transactionService.deposit(a.userId(), new DepositRequest(new BigDecimal("500000"), "seed"));

        // Expired OTP (remove key from Redis) -> OTP_EXPIRED
        OtpChallenge otpExpired = requestOtp(a.accessToken(), b.accountNumber(), 50000);
        redisTemplate.delete("otp:challenge:" + otpExpired.challengeId());
        mvc.perform(post("/api/v1/transfers")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"" + b.accountNumber() + "\",\"amount\":50000,"
                                + "\"challengeId\":\"" + otpExpired.challengeId() + "\",\"otp\":\""
                                + otpExpired.otp() + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code", is("OTP_EXPIRED")));

        // Consumed OTP cannot be reused with a new Idempotency-Key
        OtpChallenge otpOnce = requestOtp(a.accessToken(), b.accountNumber(), 50000);
        mvc.perform(post("/api/v1/transfers")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"" + b.accountNumber() + "\",\"amount\":50000,"
                                + "\"challengeId\":\"" + otpOnce.challengeId() + "\",\"otp\":\"" + otpOnce.otp() + "\"}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/transfers")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"" + b.accountNumber() + "\",\"amount\":50000,"
                                + "\"challengeId\":\"" + otpOnce.challengeId() + "\",\"otp\":\"" + otpOnce.otp() + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code", is("INVALID_OTP")));

        // Valid OTP + DB rollback (insufficient balance) -> OTP already consumed, must request new OTP
        OtpChallenge otpRollback = requestOtp(a.accessToken(), b.accountNumber(), 1_000_000);
        mvc.perform(post("/api/v1/transfers")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"" + b.accountNumber() + "\",\"amount\":1000000,"
                                + "\"challengeId\":\"" + otpRollback.challengeId() + "\",\"otp\":\""
                                + otpRollback.otp() + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code", is("INSUFFICIENT_BALANCE")));
        transactionService.deposit(a.userId(), new DepositRequest(new BigDecimal("1000000"), "topup"));
        mvc.perform(post("/api/v1/transfers")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"" + b.accountNumber() + "\",\"amount\":1000000,"
                                + "\"challengeId\":\"" + otpRollback.challengeId() + "\",\"otp\":\""
                                + otpRollback.otp() + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code", is("INVALID_OTP")));

        assertLedgerAndWalletsReconciled();
    }

    @Test
    void otpConcurrentConsumeAllowsOnlyOneTransfer() throws Exception {
        TestUser a = registerAndLogin();
        TestUser b = registerAndLogin();
        transactionService.deposit(a.userId(), new DepositRequest(new BigDecimal("1000000"), "seed"));
        OtpChallenge otp = requestOtp(a.accessToken(), b.accountNumber(), 100000);

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger invalidOtp = new AtomicInteger();
        List<Throwable> errors = new CopyOnWriteArrayList<>();

        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    MvcResult r = mvc.perform(post("/api/v1/transfers")
                                    .header("Authorization", "Bearer " + a.accessToken())
                                    .header("Idempotency-Key", UUID.randomUUID().toString())
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("{\"toAccountNumber\":\"" + b.accountNumber() + "\",\"amount\":100000,"
                                            + "\"challengeId\":\"" + otp.challengeId() + "\",\"otp\":\""
                                            + otp.otp() + "\"}"))
                            .andReturn();
                    int st = r.getResponse().getStatus();
                    if (st == 200) {
                        succeeded.incrementAndGet();
                    } else if (st == 422
                            && "INVALID_OTP".equals(JsonPath.read(r.getResponse().getContentAsString(), "$.code"))) {
                        invalidOtp.incrementAndGet();
                    } else {
                        errors.add(new AssertionError("Unexpected response: " + st + " "
                                + r.getResponse().getContentAsString()));
                    }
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
        assertThat(succeeded.get()).isEqualTo(1);
        assertThat(invalidOtp.get()).isEqualTo(7);

        BigDecimal balA = jdbc.queryForObject("SELECT balance FROM wallets WHERE id = ?",
                BigDecimal.class, a.walletId());
        BigDecimal balB = jdbc.queryForObject("SELECT balance FROM wallets WHERE id = ?",
                BigDecimal.class, b.walletId());
        assertThat(balA).isEqualByComparingTo("900000");
        assertThat(balB).isEqualByComparingTo("100000");
        assertLedgerAndWalletsReconciled();
    }

    @Test
    void rateLimitPerOperationAndUserAndNoBalanceCache() throws Exception {
        TestUser a = registerAndLogin();
        TestUser b = registerAndLogin();

        // 10 wallet lookups succeed, 11th returns 429
        for (int i = 0; i < 10; i++) {
            mvc.perform(get("/api/v1/wallets/lookup")
                            .param("accountNumber", b.accountNumber())
                            .header("Authorization", "Bearer " + a.accessToken()))
                    .andExpect(status().isOk());
        }
        mvc.perform(get("/api/v1/wallets/lookup")
                        .param("accountNumber", b.accountNumber())
                        .header("Authorization", "Bearer " + a.accessToken()))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code", is("RATE_LIMIT_EXCEEDED")));

        // Another operation for same user still succeeds
        mvc.perform(post("/api/v1/wallets/deposits")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":10000}"))
                .andExpect(status().isOk());

        // Another user's lookup still succeeds
        mvc.perform(get("/api/v1/wallets/lookup")
                        .param("accountNumber", a.accountNumber())
                        .header("Authorization", "Bearer " + b.accessToken()))
                .andExpect(status().isOk());

        // 10 otp-challenges succeed, 11th returns 429
        for (int i = 0; i < 10; i++) {
            mvc.perform(post("/api/v1/transfers/otp-challenges")
                            .header("Authorization", "Bearer " + a.accessToken())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"toAccountNumber\":\"" + b.accountNumber() + "\",\"amount\":10000}"))
                    .andExpect(status().isOk());
        }
        mvc.perform(post("/api/v1/transfers/otp-challenges")
                        .header("Authorization", "Bearer " + a.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toAccountNumber\":\"" + b.accountNumber() + "\",\"amount\":10000}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code", is("RATE_LIMIT_EXCEEDED")));

        // No balance caching in Redis
        mvc.perform(get("/api/v1/wallets/me").header("Authorization", "Bearer " + a.accessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.balance", is(10000)));
        Set<String> keys = redisTemplate.keys("*");
        assertThat(keys).isNotNull().isNotEmpty();
        assertThat(keys).allMatch(k ->
                k.startsWith("rl:") || k.startsWith("idem:") || k.startsWith("otp:challenge:"));
    }
}
