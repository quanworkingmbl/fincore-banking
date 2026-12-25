package com.fincore.transaction.idempotency;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;

class IdempotencyHashTest {

    private final IdempotencyService service = new IdempotencyService(
            Mockito.mock(IdempotencyRecordRepository.class),
            Mockito.mock(StringRedisTemplate.class),
            new IdempotencyProperties(60, 86400),
            new ObjectMapper());

    @Test
    void hashIsDeterministicAndNormalizesFields() {
        String h1 = service.computeRequestHash(
                IdempotencyOperation.TRANSFER, "1234567890", new BigDecimal("100000"), "VND", "Tra tien");
        String h2 = service.computeRequestHash(
                IdempotencyOperation.TRANSFER, " 1234567890 ", new BigDecimal("100000"), "VND", "Tra tien");
        assertThat(h1).isEqualTo(h2).hasSize(64);

        String hNull1 = service.computeRequestHash(
                IdempotencyOperation.DEPOSIT, null, new BigDecimal("50000"), "VND", null);
        String hNull2 = service.computeRequestHash(
                IdempotencyOperation.DEPOSIT, "", new BigDecimal("50000"), "VND", "");
        assertThat(hNull1).isEqualTo(hNull2);
    }

    @Test
    void hashDiffersWhenKeyFieldsChange() {
        String base = service.computeRequestHash(
                IdempotencyOperation.TRANSFER, "1234567890", new BigDecimal("100000"), "VND", "note");

        String diffOp = service.computeRequestHash(
                IdempotencyOperation.WITHDRAW, "1234567890", new BigDecimal("100000"), "VND", "note");
        String diffReceiver = service.computeRequestHash(
                IdempotencyOperation.TRANSFER, "9876543210", new BigDecimal("100000"), "VND", "note");
        String diffAmount = service.computeRequestHash(
                IdempotencyOperation.TRANSFER, "1234567890", new BigDecimal("100001"), "VND", "note");
        String diffDesc = service.computeRequestHash(
                IdempotencyOperation.TRANSFER, "1234567890", new BigDecimal("100000"), "VND", "other");
        String diffCurrency = service.computeRequestHash(
                IdempotencyOperation.TRANSFER, "1234567890", new BigDecimal("100000"), "USD", "note");

        assertThat(diffOp).isNotEqualTo(base);
        assertThat(diffReceiver).isNotEqualTo(base);
        assertThat(diffAmount).isNotEqualTo(base);
        assertThat(diffDesc).isNotEqualTo(base);
        assertThat(diffCurrency).isNotEqualTo(base);
    }
}
