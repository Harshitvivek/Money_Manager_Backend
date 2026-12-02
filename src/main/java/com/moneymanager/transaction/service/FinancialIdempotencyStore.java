package com.moneymanager.transaction.service;

import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.transaction.entity.FinancialWriteRequest;
import com.moneymanager.transaction.repository.FinancialWriteRequestRepository;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * Format-1 idempotency records share the legacy {@code (user_id, key_hash)} namespace but store the operation name,
 * the original HTTP status and the complete response envelope, so a replay is byte-for-byte identical.
 * Legacy (format 0) rows are never reinterpreted by this store.
 */
@Component
public class FinancialIdempotencyStore {
    public static final int FORMAT_VERSION = 1;
    private static final String ABANDONED_OPERATION = "financial.recovery.abandoned.v1";
    private final FinancialWriteRequestRepository writeRequests;
    private final ObjectMapper mapper;
    private final UserRepository users;

    public FinancialIdempotencyStore(FinancialWriteRequestRepository writeRequests, ObjectMapper mapper,
                                     UserRepository users) {
        this.writeRequests = writeRequests;
        this.mapper = mapper;
        this.users = users;
    }

    public record StoredResponse(int status, String body) {}

    public record RecoveryResult(String outcome) {}

    /**
     * The marker prevents a request still waiting to acquire the user's lock from committing after recovery.
     * An occupied key is not enough to prove that it belongs to the caller's saved payload: retry must verify that.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RecoveryResult resolve(Long userId, String key) {
        validateKey(key);
        User user = users.findByIdForUpdate(userId).orElseThrow(() ->
                new ApiException(HttpStatus.FORBIDDEN, ErrorCode.TRANSACTION_ACCESS_DENIED, "Access denied"));
        FinancialWriteRequest previous = writeRequests.findByUserIdAndKeyHash(userId, sha256(key)).orElse(null);
        if (previous != null) {
            return new RecoveryResult(ABANDONED_OPERATION.equals(previous.getOperationName())
                    ? "NOT_APPLIED" : "RECORDED");
        }
        FinancialWriteRequest marker = new FinancialWriteRequest();
        marker.setUser(user);
        marker.setKeyHash(sha256(key));
        marker.setPayloadHash(sha256(ABANDONED_OPERATION));
        marker.setFormatVersion(FORMAT_VERSION);
        marker.setOperationName(ABANDONED_OPERATION);
        marker.setResponseStatus(HttpStatus.OK.value());
        marker.setResponseBody("{}");
        marker.setCreatedAt(Instant.now());
        writeRequests.saveAndFlush(marker);
        return new RecoveryResult("NOT_APPLIED");
    }

    public static void validateKey(String key) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{1,128}"))
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "A valid Idempotency-Key is required");
    }

    public String fingerprint(Object canonicalPayload) {
        return sha256(mapper.writeValueAsString(canonicalPayload));
    }

    public boolean hasRecord(Long userId, String key) {
        return userId != null && key != null && key.matches("[A-Za-z0-9._:-]{1,128}")
                && writeRequests.findByUserIdAndKeyHash(userId, sha256(key)).isPresent();
    }

    /** Must run after the user's row lock is held so concurrent same-key requests are serialized. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<StoredResponse> replay(Long userId, String key, String operationName, String payloadHash) {
        FinancialWriteRequest previous = writeRequests.findByUserIdAndKeyHash(userId, sha256(key)).orElse(null);
        if (previous == null) return Optional.empty();
        if (previous.getFormatVersion() != FORMAT_VERSION || !operationName.equals(previous.getOperationName())
                || !previous.getPayloadHash().equals(payloadHash))
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.IDEMPOTENCY_PAYLOAD_MISMATCH,
                    "Idempotency key was already used for a different request");
        return Optional.of(new StoredResponse(previous.getResponseStatus(), previous.getResponseBody()));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public StoredResponse record(User user, String key, String operationName, String payloadHash, int status,
                                 Object envelope, Instant now) {
        String body = mapper.writeValueAsString(envelope);
        FinancialWriteRequest record = new FinancialWriteRequest();
        record.setUser(user);
        record.setKeyHash(sha256(key));
        record.setPayloadHash(payloadHash);
        record.setFormatVersion(FORMAT_VERSION);
        record.setOperationName(operationName);
        record.setResponseStatus(status);
        record.setResponseBody(body);
        record.setCreatedAt(now);
        writeRequests.saveAndFlush(record);
        return new StoredResponse(status, body);
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }
}
