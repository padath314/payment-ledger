# Architecture decisions

## Maven and the Maven Wrapper

- **Context:** The project needs reproducible builds on a developer laptop and in CI.
- **Choice:** Use Maven 3.9.12 with the Maven Wrapper, and pin Spring Boot 4.2.0.
- **Trade-off:** Maven is more verbose than Gradle, but it is already installed here and has a straightforward dependency and plugin model.

## PostgreSQL 18.1

- **Context:** The ledger needs a transactional relational database, and tests must exercise a real database.
- **Choice:** Use PostgreSQL 18.1 on Alpine, pinned to an immutable image digest, with native `arm64` and `amd64` support.
- **Trade-off:** Alpine can have subtle libc differences from production distributions, while its smaller image improves local setup and CI startup.

## Testcontainers

- **Context:** The test suite must not rely on H2 or mocks for database behavior.
- **Choice:** Use Testcontainers 2.0.5 with the PostgreSQL module and a real PostgreSQL container.
- **Trade-off:** Tests require a Docker daemon and start more slowly than in-memory tests, but they validate the actual database engine and migration behavior.

## Flyway

- **Context:** Database schema changes must be repeatable and safe across application replicas.
- **Choice:** Use Flyway migrations from the start, with schema changes added in later phases.
- **Trade-off:** Migrations introduce an explicit schema-management step, but prevent ad hoc database drift.

## Database-enforced ledger invariants

- **Context:** A ledger must reject invalid or partial writes even if a caller bypasses the application.
- **Choice:** Store signed amounts in `BIGINT`, validate transactions with deferred PostgreSQL constraint triggers, and prevent entry updates or deletes with triggers.
- **Trade-off:** Trigger-based integrity is harder to read than application code, but it provides a final database boundary for every writer.

## One transaction for entries and balances

- **Context:** Entries and cached balances must change atomically.
- **Choice:** Use one Spring `@Transactional` database transaction for all writes in a transfer.
- **Trade-off:** The transaction holds database resources for the complete operation, but avoids a durable mismatch between the ledger and its cache.

## Optimistic locking for account updates

- **Context:** Concurrent transfers can read the same account version and overwrite one another's cached balance.
- **Choice:** Read account versions, update each account with a `WHERE id = ? AND version = ?` predicate, and retry the entire transaction with bounded exponential backoff and jitter when a version changes.
- **Trade-off:** Hot accounts produce conflicts and retries, but the transaction never waits on a row lock and each retry starts from fresh account state.

## Alternatives rejected for account concurrency

- **Context:** The service needs to prevent lost updates without making every transfer block on the same account.
- **Choice:** Reject `SELECT ... FOR UPDATE` for the normal path because it serializes all writes to a hot account and holds locks across entry insertion.
- **Choice:** Reject serializable isolation because it detects broader conflicts and requires application retries, while adding more transaction-abort overhead than the account-version predicate.

## Idempotency keys

- **Context:** A client can retry a money-moving request after an ambiguous network failure.
- **Choice:** Require an `Idempotency-Key`, hash a canonical JSON request, and store the response in the same transaction as the ledger writes. Serialize each key with a PostgreSQL advisory lock and enforce uniqueness with a database primary key.
- **Trade-off:** The advisory lock adds a database round trip and serializes duplicate requests, but prevents a race between checking and inserting a key.

## Idempotency failure policy

- **Context:** Retrying a request must not accidentally replay a failed transfer or permanently cache a transient failure.
- **Choice:** Store only successful responses. Validation failures, insufficient funds, optimistic-lock exhaustion, and database failures remain retryable and are not remembered against the key.
- **Trade-off:** A client may retry a business failure safely, but it must retain the original key and request until it receives a successful response.
