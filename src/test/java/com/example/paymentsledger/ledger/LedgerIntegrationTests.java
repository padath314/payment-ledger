package com.example.paymentsledger.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.paymentsledger.AbstractPostgresIntegrationTest;
import com.example.paymentsledger.account.Account;
import com.example.paymentsledger.account.AccountType;
import com.example.paymentsledger.account.CreateAccountRequest;
import com.example.paymentsledger.error.BusinessRuleException;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
class LedgerIntegrationTests extends AbstractPostgresIntegrationTest {

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @BeforeEach
    void cleanLedger() {
        jdbcTemplate.execute("TRUNCATE TABLE entries, transactions, accounts CASCADE");
    }

    @Test
    void createsBalancedEntriesAndUpdatesBothBalances() {
        Account system = createAccount("USD", AccountType.SYSTEM);
        Account customer = createAccount("USD", AccountType.CUSTOMER);

        TransactionResult result = ledgerService.transfer(
                new TransferRequest(system.id(), customer.id(), 500));

        assertThat(result.type()).isEqualTo(TransactionType.TRANSFER);
        assertThat(ledgerService.findAccount(system.id()).balance()).isEqualTo(-500);
        assertThat(ledgerService.findAccount(customer.id()).balance()).isEqualTo(500);
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT SUM(amount) FROM entries WHERE transaction_id = ?",
                        Long.class,
                        result.id()))
                .isZero();
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM entries WHERE transaction_id = ?",
                        Integer.class,
                        result.id()))
                .isEqualTo(2);
    }

    @Test
    void rejectsCustomerOverdraftWithoutChangingAnyData() {
        Account customer = createAccount("USD", AccountType.CUSTOMER);
        Account destination = createAccount("USD", AccountType.CUSTOMER);

        assertThatThrownBy(() -> ledgerService.transfer(
                new TransferRequest(customer.id(), destination.id(), 1)))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("Insufficient funds");

        assertThat(ledgerService.findAccount(customer.id()).balance()).isZero();
        assertThat(ledgerService.findAccount(destination.id()).balance()).isZero();
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM transactions",
                        Integer.class))
                .isZero();
    }

    @Test
    void rejectsCurrencyMismatch() {
        Account source = createAccount("USD", AccountType.SYSTEM);
        Account destination = createAccount("EUR", AccountType.CUSTOMER);

        assertThatThrownBy(() -> ledgerService.transfer(
                new TransferRequest(source.id(), destination.id(), 1)))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("same currency");

        assertThat(jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM transactions",
                        Integer.class))
                .isZero();
    }

    @Test
    void rollsBackWhenALaterEntryInsertFails() {
        Account source = createAccount("USD", AccountType.SYSTEM);
        Account destination = createAccount("USD", AccountType.CUSTOMER);
        jdbcTemplate.execute(
                """
                CREATE OR REPLACE FUNCTION fail_second_entry()
                RETURNS TRIGGER
                LANGUAGE plpgsql
                AS $$
                BEGIN
                    IF (SELECT COUNT(*) FROM entries WHERE transaction_id = NEW.transaction_id) = 1 THEN
                        RAISE EXCEPTION USING
                            ERRCODE = '23514',
                            MESSAGE = 'forced entry failure';
                    END IF;
                    RETURN NEW;
                END;
                $$;
                """);
        jdbcTemplate.execute(
                """
                CREATE TRIGGER fail_second_entry_trigger
                BEFORE INSERT ON entries
                FOR EACH ROW
                EXECUTE FUNCTION fail_second_entry()
                """);

        try {
            assertThatThrownBy(() -> ledgerService.transfer(
                    new TransferRequest(source.id(), destination.id(), 25)))
                    .isInstanceOf(DataIntegrityViolationException.class);

            assertThat(ledgerService.findAccount(source.id()).balance()).isZero();
            assertThat(ledgerService.findAccount(destination.id()).balance()).isZero();
            assertThat(jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM transactions",
                            Integer.class))
                    .isZero();
            assertThat(jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM entries",
                            Integer.class))
                    .isZero();
        } finally {
            jdbcTemplate.execute("DROP TRIGGER fail_second_entry_trigger ON entries");
            jdbcTemplate.execute("DROP FUNCTION fail_second_entry()");
        }
    }

    @Test
    void databaseRejectsImbalancedOrIncompleteTransactions() {
        Account account = createAccount("USD", AccountType.SYSTEM);

        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(status -> {
            UUID transactionId = UUID.randomUUID();
            jdbcTemplate.update(
                    """
                    INSERT INTO transactions (id, type, currency)
                    VALUES (?, 'TRANSFER', 'USD')
                    """,
                    transactionId);
            jdbcTemplate.update(
                    """
                    INSERT INTO entries (transaction_id, account_id, amount)
                    VALUES (?, ?, 1)
                    """,
                    transactionId,
                    account.id());
        }))
                .isInstanceOf(TransactionSystemException.class)
                .rootCause()
                .hasMessageContaining("must contain at least two entries");

        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(status -> {
            UUID transactionId = UUID.randomUUID();
            jdbcTemplate.update(
                    """
                    INSERT INTO transactions (id, type, currency)
                    VALUES (?, 'TRANSFER', 'USD')
                    """,
                    transactionId);
            jdbcTemplate.update(
                    """
                    INSERT INTO entries (transaction_id, account_id, amount)
                    VALUES (?, ?, 1), (?, ?, 2)
                    """,
                    transactionId,
                    account.id(),
                    transactionId,
                    account.id());
        }))
                .isInstanceOf(TransactionSystemException.class)
                .rootCause()
                .hasMessageContaining("entries must sum to zero");
    }

    @Test
    void databaseRejectsCurrencyMismatch() {
        Account usd = createAccount("USD", AccountType.SYSTEM);
        Account eur = createAccount("EUR", AccountType.CUSTOMER);

        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(status -> {
            UUID transactionId = UUID.randomUUID();
            jdbcTemplate.update(
                    """
                    INSERT INTO transactions (id, type, currency)
                    VALUES (?, 'TRANSFER', 'USD')
                    """,
                    transactionId);
            jdbcTemplate.update(
                    """
                    INSERT INTO entries (transaction_id, account_id, amount)
                    VALUES (?, ?, -1), (?, ?, 1)
                    """,
                    transactionId,
                    usd.id(),
                    transactionId,
                    eur.id());
        }))
                .isInstanceOf(TransactionSystemException.class)
                .rootCause()
                .hasMessageContaining("different currency");
    }

    @Test
    void entriesAreAppendOnly() {
        Account source = createAccount("USD", AccountType.SYSTEM);
        Account destination = createAccount("USD", AccountType.CUSTOMER);
        TransactionResult result = transactionTemplate.execute(status -> {
            UUID transactionId = UUID.randomUUID();
            jdbcTemplate.update(
                    """
                    INSERT INTO transactions (id, type, currency)
                    VALUES (?, 'TRANSFER', 'USD')
                    """,
                    transactionId);
            jdbcTemplate.update(
                    """
                    INSERT INTO entries (transaction_id, account_id, amount)
                    VALUES (?, ?, -10), (?, ?, 10)
                    """,
                    transactionId,
                    source.id(),
                    transactionId,
                    destination.id());
            return new TransactionResult(
                    transactionId,
                    TransactionType.TRANSFER,
                    "USD",
                    java.time.Instant.now());
        });

        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE entries SET amount = amount + 1 WHERE transaction_id = ?",
                result.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbcTemplate.update(
                "DELETE FROM entries WHERE transaction_id = ?",
                result.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void reversalSucceedsOnlyOnce() {
        Account source = createAccount("USD", AccountType.SYSTEM);
        Account destination = createAccount("USD", AccountType.CUSTOMER);
        TransactionResult original = ledgerService.transfer(
                new TransferRequest(source.id(), destination.id(), 75));

        TransactionResult reversal = ledgerService.reverse(original.id());

        assertThat(reversal.type()).isEqualTo(TransactionType.REVERSAL);
        assertThat(ledgerService.findAccount(source.id()).balance()).isZero();
        assertThat(ledgerService.findAccount(destination.id()).balance()).isZero();
        assertThatThrownBy(() -> ledgerService.reverse(original.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private Account createAccount(String currency, AccountType type) {
        return ledgerService.createAccount(new CreateAccountRequest(currency, type));
    }
}
