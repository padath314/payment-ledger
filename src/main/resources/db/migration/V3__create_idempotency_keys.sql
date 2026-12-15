CREATE TABLE idempotency_keys (
    endpoint VARCHAR(64) NOT NULL,
    key VARCHAR(200) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    response JSONB,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (endpoint, key),
    CONSTRAINT idempotency_request_hash_check
        CHECK (request_hash ~ '^[0-9a-f]{64}$')
);
