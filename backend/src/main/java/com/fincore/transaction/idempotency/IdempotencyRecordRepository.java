package com.fincore.transaction.idempotency;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface IdempotencyRecordRepository extends JpaRepository<IdempotencyRecord, UUID> {

    Optional<IdempotencyRecord> findByUserIdAndOperationAndIdempotencyKey(
            UUID userId, IdempotencyOperation operation, String idempotencyKey);

    @Modifying
    @Query(value = """
            INSERT INTO idempotency_records
                (id, user_id, operation, idempotency_key, request_hash, status, created_at, updated_at)
            VALUES
                (:id, :userId, :operation, :key, :requestHash, 'PROCESSING', now(), now())
            ON CONFLICT (user_id, operation, idempotency_key) DO NOTHING
            """, nativeQuery = true)
    int insertProcessingIfAbsent(
            @Param("id") UUID id,
            @Param("userId") UUID userId,
            @Param("operation") String operation,
            @Param("key") String key,
            @Param("requestHash") String requestHash);

    @Modifying
    @Query(value = """
            UPDATE idempotency_records
            SET status = 'COMPLETED',
                transaction_id = :txId,
                response_status = :responseStatus,
                response_body = CAST(:responseBody AS jsonb),
                updated_at = now()
            WHERE id = :id
            """, nativeQuery = true)
    int markCompleted(
            @Param("id") UUID id,
            @Param("txId") UUID txId,
            @Param("responseStatus") int responseStatus,
            @Param("responseBody") String responseBody);
}
