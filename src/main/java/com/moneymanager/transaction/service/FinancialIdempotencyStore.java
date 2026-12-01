package com.moneymanager.transaction.service;

import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.transaction.entity.FinancialWriteRequest;
import com.moneymanager.transaction.repository.FinancialWriteRequestRepository;
import com.moneymanager.user.entity.User;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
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
    private final FinancialWriteRequestRepository writeRequests;
    private final ObjectMapper mapper;

    public FinancialIdempotencyStore(FinancialWriteRequestRepository writeRequests, ObjectMapper mapper) {
        this.writeRequests = writeRequests;
        this.mapper = mapper;
    }

    public record StoredResponse(int status, String body) {}

    public static void validateKey(String key) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{1,128}"))
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "A valid Idempotency-Key is required");
    }

    public String fingerprint(Object canonicalPayload) {
        return sha256(mapper.writeValueAsString(canonicalPayload));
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
