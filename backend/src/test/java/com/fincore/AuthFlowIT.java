package com.fincore;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class AuthFlowIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", postgres::getJdbcUrl);
        r.add("spring.datasource.username", postgres::getUsername);
        r.add("spring.datasource.password", postgres::getPassword);
        r.add("spring.data.redis.host", redis::getHost);
        r.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    static final java.util.concurrent.atomic.AtomicInteger PHONE_SEQ = new java.util.concurrent.atomic.AtomicInteger(1000);

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    private ResultActions json(String url, String body) throws Exception {
        return mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private String registerBody(String email, String phone) {
        return "{\"email\":\"" + email + "\",\"password\":\"Passw0rd!\",\"fullName\":\"Nguyen Van An\","
                + "\"phone\":\"" + phone + "\"}";
    }

    private String loginBody(String email, String password) {
        return "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}";
    }

    private String uniqueEmail() {
        return UUID.randomUUID().toString().substring(0, 8) + "@fincore.test";
    }

    private String uniquePhone() {
        return "09" + String.format("%08d", PHONE_SEQ.incrementAndGet());
    }

    @Test
    void registerCreatesLedgerAccountAndWallet() throws Exception {
        String email = uniqueEmail();
        String res = json("/api/v1/auth/register", registerBody(email, uniquePhone()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.accountNumber", notNullValue()))
                .andReturn().getResponse().getContentAsString();
        String acc = JsonPath.read(res, "$.data.accountNumber");

        Integer n = jdbc.queryForObject("SELECT count(*) FROM wallets w JOIN ledger_accounts l "
                + "ON l.id = w.ledger_account_id WHERE w.account_number = ? AND l.account_type = 'USER_WALLET' "
                + "AND w.balance = 0", Integer.class, acc);
        org.assertj.core.api.Assertions.assertThat(n).isEqualTo(1);
        org.assertj.core.api.Assertions.assertThat(acc).matches("\\d{10}");
    }

    @Test
    void duplicateEmailRejected() throws Exception {
        String email = uniqueEmail();
        json("/api/v1/auth/register", registerBody(email, uniquePhone())).andExpect(status().isCreated());
        json("/api/v1/auth/register", registerBody(email, uniquePhone()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code", is("USER_ALREADY_EXISTS")));
    }

    @Test
    void validationErrorsReturnApiError() throws Exception {
        json("/api/v1/auth/register", "{\"email\":\"bad\",\"password\":\"1\",\"fullName\":\"\",\"phone\":\"1\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is("VALIDATION_ERROR")))
                .andExpect(jsonPath("$.errors", hasSize(4)))
                .andExpect(jsonPath("$.traceId", notNullValue()));
    }

    @Test
    void loginFailsWithWrongPassword() throws Exception {
        String email = uniqueEmail();
        json("/api/v1/auth/register", registerBody(email, uniquePhone())).andExpect(status().isCreated());
        json("/api/v1/auth/login", loginBody(email, "wrong-password"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code", is("INVALID_CREDENTIALS")));
    }

    @Test
    void walletMeAndLookupRequireAuthAndWork() throws Exception {
        mvc.perform(get("/api/v1/wallets/me")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code", is("UNAUTHORIZED")));
        mvc.perform(get("/api/v1/wallets/me").header("Authorization", "Bearer garbage"))
                .andExpect(status().isUnauthorized());

        String email = uniqueEmail();
        String reg = json("/api/v1/auth/register", registerBody(email, uniquePhone()))
                .andReturn().getResponse().getContentAsString();
        String acc = JsonPath.read(reg, "$.data.accountNumber");
        String login = json("/api/v1/auth/login", loginBody(email, "Passw0rd!"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String access = JsonPath.read(login, "$.data.accessToken");

        mvc.perform(get("/api/v1/wallets/me").header("Authorization", "Bearer " + access))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accountNumber", is(acc)))
                .andExpect(jsonPath("$.data.balance", is(0)))
                .andExpect(jsonPath("$.data.currency", is("VND")))
                .andExpect(jsonPath("$.data.status", is("ACTIVE")));

        mvc.perform(get("/api/v1/wallets/lookup").param("accountNumber", acc)
                        .header("Authorization", "Bearer " + access))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fullName", is("N***** V** A*")));
        mvc.perform(get("/api/v1/wallets/lookup").param("accountNumber", "0000000000")
                        .header("Authorization", "Bearer " + access))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code", is("WALLET_NOT_FOUND")));
        mvc.perform(get("/api/v1/wallets/lookup").param("accountNumber", "abc")
                        .header("Authorization", "Bearer " + access))
                .andExpect(status().isBadRequest());
    }

    @Test
    void userCannotAccessAdminEndpoints() throws Exception {
        String email = uniqueEmail();
        json("/api/v1/auth/register", registerBody(email, uniquePhone()));
        String login = json("/api/v1/auth/login", loginBody(email, "Passw0rd!"))
                .andReturn().getResponse().getContentAsString();
        String access = JsonPath.read(login, "$.data.accessToken");
        mvc.perform(get("/api/v1/admin/users").header("Authorization", "Bearer " + access))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code", is("FORBIDDEN")));
    }

    @Test
    void refreshRotatesAndReuseRevokesAll() throws Exception {
        String email = uniqueEmail();
        json("/api/v1/auth/register", registerBody(email, uniquePhone()));
        String login = json("/api/v1/auth/login", loginBody(email, "Passw0rd!"))
                .andReturn().getResponse().getContentAsString();
        String rt1 = JsonPath.read(login, "$.data.refreshToken");

        String r2 = json("/api/v1/auth/refresh", "{\"refreshToken\":\"" + rt1 + "\"}")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String rt2 = JsonPath.read(r2, "$.data.refreshToken");
        org.assertj.core.api.Assertions.assertThat(rt2).isNotEqualTo(rt1);

        // dùng lại token cũ => bị từ chối và toàn bộ token của user bị thu hồi
        json("/api/v1/auth/refresh", "{\"refreshToken\":\"" + rt1 + "\"}")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code", is("INVALID_REFRESH_TOKEN")));
        json("/api/v1/auth/refresh", "{\"refreshToken\":\"" + rt2 + "\"}")
                .andExpect(status().isUnauthorized());
    }

    @Test
    void logoutRevokesRefreshToken() throws Exception {
        String email = uniqueEmail();
        json("/api/v1/auth/register", registerBody(email, uniquePhone()));
        String login = json("/api/v1/auth/login", loginBody(email, "Passw0rd!"))
                .andReturn().getResponse().getContentAsString();
        String rt = JsonPath.read(login, "$.data.refreshToken");
        json("/api/v1/auth/logout", "{\"refreshToken\":\"" + rt + "\"}").andExpect(status().isOk());
        json("/api/v1/auth/refresh", "{\"refreshToken\":\"" + rt + "\"}").andExpect(status().isUnauthorized());
    }
}
