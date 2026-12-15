package com.example.paymentsledger.idempotency;

import com.example.paymentsledger.error.BusinessRuleException;
import com.example.paymentsledger.ledger.TransactionResult;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HexFormat;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Service
public class IdempotencyService {

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;

    public IdempotencyService(
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate,
            ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
    }

    public TransactionResult execute(
            String endpoint,
            String key,
            Object request,
            Supplier<TransactionResult> operation) {
        validateKey(key);
        String requestHash = hash(request);

        return transactionTemplate.execute(status -> {
            acquireKeyLock(endpoint, key);

            StoredResponse storedResponse = findStoredResponse(endpoint, key);
            if (storedResponse != null) {
                if (!storedResponse.requestHash().equals(requestHash)) {
                    throw new BusinessRuleException(
                            "IDEMPOTENCY_KEY_REUSED",
                            "The idempotency key was already used with a different request");
                }
                return deserialize(storedResponse.responseJson());
            }

            jdbcTemplate.update(
                    """
                    INSERT INTO idempotency_keys (endpoint, key, request_hash)
                    VALUES (?, ?, ?)
                    """,
                    endpoint,
                    key,
                    requestHash);

            TransactionResult result = operation.get();
            String responseJson = serialize(result);
            jdbcTemplate.update(
                    """
                    UPDATE idempotency_keys
                    SET response = ?::jsonb
                    WHERE endpoint = ? AND key = ?
                    """,
                    responseJson,
                    endpoint,
                    key);
            return result;
        });
    }

    private void validateKey(String key) {
        if (key == null || key.isBlank()) {
            throw new BusinessRuleException(
                    "IDEMPOTENCY_KEY_REQUIRED",
                    "Idempotency-Key is required");
        }
        if (key.length() > 200 || key.chars().anyMatch(Character::isISOControl)) {
            throw new BusinessRuleException(
                    "INVALID_IDEMPOTENCY_KEY",
                    "Idempotency-Key must be 1-200 printable characters");
        }
    }

    private void acquireKeyLock(String endpoint, String key) {
        jdbcTemplate.execute((Connection connection) -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
                statement.setString(1, endpoint + ":" + key);
                try (ResultSet ignored = statement.executeQuery()) {
                    ignored.next();
                }
            }
            return null;
        });
    }

    private StoredResponse findStoredResponse(String endpoint, String key) {
        return jdbcTemplate.query(
                        """
                        SELECT request_hash, response
                        FROM idempotency_keys
                        WHERE endpoint = ? AND key = ?
                        """,
                        (resultSet, rowNumber) -> new StoredResponse(
                                resultSet.getString("request_hash"),
                                resultSet.getString("response")),
                        endpoint,
                        key)
                .stream()
                .findFirst()
                .orElse(null);
    }

    private String hash(Object request) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(serialize(request).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private String serialize(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("Could not serialize idempotency payload", exception);
        }
    }

    private TransactionResult deserialize(String responseJson) {
        try {
            return objectMapper.readValue(responseJson, TransactionResult.class);
        } catch (JacksonException exception) {
            throw new IllegalStateException("Could not deserialize stored response", exception);
        }
    }

    private record StoredResponse(String requestHash, String responseJson) {
    }
}
