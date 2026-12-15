package com.example.paymentsledger.ledger;

import com.example.paymentsledger.account.Account;
import com.example.paymentsledger.account.AccountType;
import com.example.paymentsledger.account.CreateAccountRequest;
import com.example.paymentsledger.error.AccountNotFoundException;
import com.example.paymentsledger.error.BusinessRuleException;
import com.example.paymentsledger.error.OptimisticLockException;
import com.example.paymentsledger.error.RetryExhaustedException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class LedgerService {

    private static final int PAGE_SIZE = 20;
    private static final int MAX_RETRY_ATTEMPTS = 10;
    private static final long INITIAL_BACKOFF_MILLIS = 10;
    private static final long MAX_JITTER_MILLIS = 10;

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    public LedgerService(
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
    }

    @Transactional
    public Account createAccount(CreateAccountRequest request) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO accounts (id, currency, type)
                VALUES (?, ?, ?)
                """,
                id,
                request.currency(),
                request.type().name());
        return findAccount(id);
    }

    @Transactional(readOnly = true)
    public Account findAccount(UUID id) {
        return jdbcTemplate.query(
                        """
                        SELECT id, currency, type, balance, version, created_at
                        FROM accounts
                        WHERE id = ?
                        """,
                        (resultSet, rowNumber) -> new Account(
                                resultSet.getObject("id", UUID.class),
                                resultSet.getString("currency"),
                                AccountType.valueOf(resultSet.getString("type")),
                                resultSet.getLong("balance"),
                                resultSet.getLong("version"),
                                resultSet.getTimestamp("created_at").toInstant()),
                        id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new AccountNotFoundException(id));
    }

    @Transactional(readOnly = true)
    public EntryPage findEntries(UUID accountId, String cursor) {
        findAccount(accountId);
        Cursor decoded = decodeCursor(cursor);

        List<Entry> entries = jdbcTemplate.query(
                """
                SELECT id, transaction_id, account_id, amount, created_at
                FROM entries
                WHERE account_id = ?
                  AND (CAST(? AS TIMESTAMPTZ) IS NULL
                       OR (created_at, id) < (CAST(? AS TIMESTAMPTZ), CAST(? AS UUID)))
                ORDER BY created_at DESC, id DESC
                LIMIT ?
                """,
                (resultSet, rowNumber) -> new Entry(
                        resultSet.getObject("id", UUID.class),
                        resultSet.getObject("transaction_id", UUID.class),
                        resultSet.getObject("account_id", UUID.class),
                        resultSet.getLong("amount"),
                        resultSet.getTimestamp("created_at").toInstant()),
                accountId,
                decoded == null ? null : decoded.createdAt(),
                decoded == null ? null : decoded.createdAt(),
                decoded == null ? null : decoded.id(),
                PAGE_SIZE + 1);

        boolean hasMore = entries.size() > PAGE_SIZE;
        List<Entry> page = entries.stream().limit(PAGE_SIZE).toList();
        String nextCursor = hasMore
                ? encodeCursor(page.getLast().createdAt(), page.getLast().id())
                : null;
        return new EntryPage(page, nextCursor);
    }

    public TransactionResult transfer(TransferRequest request) {
        return executeWithRetry(request);
    }

    private TransactionResult executeWithRetry(TransferRequest request) {
        for (int attempt = 1; attempt <= MAX_RETRY_ATTEMPTS; attempt++) {
            try {
                return transactionTemplate.execute(status -> transferOnce(request));
            } catch (OptimisticLockException exception) {
                if (attempt == MAX_RETRY_ATTEMPTS) {
                    throw new RetryExhaustedException();
                }
                sleepBeforeRetry(attempt);
            }
        }
        throw new RetryExhaustedException();
    }

    private void sleepBeforeRetry(int failedAttempt) {
        long backoffMillis = INITIAL_BACKOFF_MILLIS * (1L << (failedAttempt - 1));
        long jitterMillis = ThreadLocalRandom.current().nextLong(MAX_JITTER_MILLIS + 1);
        try {
            Thread.sleep(backoffMillis + jitterMillis);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new RetryExhaustedException();
        }
    }

    private TransactionResult transferOnce(TransferRequest request) {
        if (request.amount() <= 0) {
            throw new BusinessRuleException(
                    "INVALID_AMOUNT",
                    "The transfer amount must be positive");
        }
        if (request.sourceAccountId().equals(request.destinationAccountId())) {
            throw new BusinessRuleException(
                    "SAME_ACCOUNT",
                    "The source and destination accounts must be different");
        }

        Account source = findAccount(request.sourceAccountId());
        Account destination = findAccount(request.destinationAccountId());

        if (!source.currency().equals(destination.currency())) {
            throw new BusinessRuleException(
                    "CURRENCY_MISMATCH",
                    "Accounts must use the same currency");
        }
        if (source.type() == AccountType.CUSTOMER
                && source.balance() < request.amount()) {
            throw new BusinessRuleException(
                    "INSUFFICIENT_FUNDS",
                    "Insufficient funds");
        }

        UUID transactionId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO transactions (id, type, currency)
                VALUES (?, 'TRANSFER', ?)
                """,
                transactionId,
                source.currency());

        jdbcTemplate.update(
                """
                INSERT INTO entries (transaction_id, account_id, amount)
                VALUES (?, ?, ?), (?, ?, ?)
                """,
                transactionId,
                source.id(),
                -request.amount(),
                transactionId,
                destination.id(),
                request.amount());

        Account first = source.id().compareTo(destination.id()) < 0
                ? source
                : destination;
        Account second = first.id().equals(source.id())
                ? destination
                : source;
        updateAccount(
                first,
                first.id().equals(source.id())
                        ? -request.amount()
                        : request.amount());
        updateAccount(
                second,
                second.id().equals(source.id())
                        ? -request.amount()
                        : request.amount());

        return findTransaction(transactionId);
    }

    private void updateAccount(Account account, long delta) {
        int updated = jdbcTemplate.update(
                """
                UPDATE accounts
                SET balance = balance + ?,
                    version = version + 1
                WHERE id = ? AND version = ?
                """,
                delta,
                account.id(),
                account.version());
        if (updated != 1) {
            throw new OptimisticLockException(account.id());
        }
    }

    @Transactional
    public TransactionResult deposit(DepositRequest request) {
        Account systemAccount = findAccount(request.systemAccountId());
        Account customerAccount = findAccount(request.customerAccountId());
        if (systemAccount.type() != AccountType.SYSTEM) {
            throw new BusinessRuleException(
                    "SYSTEM_ACCOUNT_REQUIRED",
                    "The deposit source account must be a system account");
        }
        if (customerAccount.type() != AccountType.CUSTOMER) {
            throw new BusinessRuleException(
                    "CUSTOMER_ACCOUNT_REQUIRED",
                    "The deposit destination account must be a customer account");
        }
        if (!systemAccount.currency().equals(customerAccount.currency())) {
            throw new BusinessRuleException(
                    "CURRENCY_MISMATCH",
                    "The deposit accounts must use the same currency");
        }
        return transfer(new TransferRequest(
                request.systemAccountId(),
                request.customerAccountId(),
                request.amount()));
    }

    @Transactional
    public TransactionResult reverse(UUID transactionId) {
        TransactionResult original = findTransaction(transactionId);

        UUID reversalId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO transactions (id, type, currency, reversal_of)
                VALUES (?, 'REVERSAL', ?, ?)
                """,
                reversalId,
                original.currency(),
                transactionId);

        jdbcTemplate.update(
                """
                INSERT INTO entries (transaction_id, account_id, amount)
                SELECT ?, account_id, -amount
                FROM entries
                WHERE transaction_id = ?
                ORDER BY created_at, id
                """,
                reversalId,
                transactionId);

        jdbcTemplate.update(
                """
                UPDATE accounts
                SET balance = balance + e.amount,
                    version = version + 1
                FROM (
                    SELECT account_id, SUM(-amount) AS amount
                    FROM entries
                    WHERE transaction_id = ?
                    GROUP BY account_id
                ) e
                WHERE accounts.id = e.account_id
                """,
                transactionId);

        return findTransaction(reversalId);
    }

    private TransactionResult findTransaction(UUID id) {
        return jdbcTemplate.query(
                        """
                        SELECT id, type, currency, created_at
                        FROM transactions
                        WHERE id = ?
                        """,
                        (resultSet, rowNumber) -> new TransactionResult(
                                resultSet.getObject("id", UUID.class),
                                TransactionType.valueOf(resultSet.getString("type")),
                                resultSet.getString("currency"),
                                resultSet.getTimestamp("created_at").toInstant()),
                        id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BusinessRuleException(
                        "TRANSACTION_NOT_FOUND",
                        "Transaction " + id + " does not exist"));
    }

    private static String encodeCursor(Instant createdAt, UUID id) {
        String value = createdAt.toString() + "|" + id;
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static Cursor decodeCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            String value = new String(
                    Base64.getUrlDecoder().decode(cursor),
                    StandardCharsets.UTF_8);
            String[] parts = value.split("\\|", 2);
            return new Cursor(Instant.parse(parts[0]), UUID.fromString(parts[1]));
        } catch (IllegalArgumentException exception) {
            throw new BusinessRuleException(
                    "INVALID_CURSOR",
                    "The entry cursor is invalid");
        }
    }

    private record Cursor(Instant createdAt, UUID id) {
    }
}
