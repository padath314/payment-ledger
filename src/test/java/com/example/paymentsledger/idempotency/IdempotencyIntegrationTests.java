package com.example.paymentsledger.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.paymentsledger.AbstractPostgresIntegrationTest;
import com.example.paymentsledger.account.Account;
import com.example.paymentsledger.account.AccountType;
import com.example.paymentsledger.account.CreateAccountRequest;
import com.example.paymentsledger.error.BusinessRuleException;
import com.example.paymentsledger.ledger.LedgerService;
import com.example.paymentsledger.ledger.TransactionResult;
import com.example.paymentsledger.ledger.TransferRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(properties = "spring.application.name=idempotency-tests")
class IdempotencyIntegrationTests extends AbstractPostgresIntegrationTest {

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private IdempotencyService idempotencyService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanLedger() {
        jdbcTemplate.execute(
                "TRUNCATE TABLE idempotency_keys, entries, transactions, accounts CASCADE");
    }

    @Test
    void sameKeyAndRequestReturnsOriginalResponseWithoutMovingMoneyAgain() {
        Account system = createAccount("USD", AccountType.SYSTEM);
        Account customer = createAccount("USD", AccountType.CUSTOMER);
        TransferRequest request = new TransferRequest(system.id(), customer.id(), 25);

        TransactionResult first = execute("key-1", request);
        TransactionResult replay = execute("key-1", request);

        assertThat(replay).isEqualTo(first);
        assertThat(ledgerService.findAccount(system.id()).balance()).isEqualTo(-25);
        assertThat(ledgerService.findAccount(customer.id()).balance()).isEqualTo(25);
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM transactions",
                        Integer.class))
                .isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM idempotency_keys",
                        Integer.class))
                .isEqualTo(1);
    }

    @Test
    void sameKeyWithDifferentRequestIsRejected() {
        Account system = createAccount("USD", AccountType.SYSTEM);
        Account customer = createAccount("USD", AccountType.CUSTOMER);
        TransferRequest firstRequest = new TransferRequest(system.id(), customer.id(), 10);
        TransferRequest changedRequest = new TransferRequest(system.id(), customer.id(), 20);

        execute("key-2", firstRequest);

        assertThatThrownBy(() -> execute("key-2", changedRequest))
                .isInstanceOf(BusinessRuleException.class)
                .extracting("code")
                .isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(ledgerService.findAccount(system.id()).balance()).isEqualTo(-10);
        assertThat(ledgerService.findAccount(customer.id()).balance()).isEqualTo(10);
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM transactions",
                        Integer.class))
                .isEqualTo(1);
    }

    @Test
    void failedTransferDoesNotConsumeKey() {
        Account customer = createAccount("USD", AccountType.CUSTOMER);
        Account destination = createAccount("USD", AccountType.CUSTOMER);
        TransferRequest request = new TransferRequest(customer.id(), destination.id(), 1);

        assertThatThrownBy(() -> execute("key-3", request))
                .isInstanceOf(BusinessRuleException.class)
                .extracting("code")
                .isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM idempotency_keys",
                        Integer.class))
                .isZero();

        Account system = createAccount("USD", AccountType.SYSTEM);
        ledgerService.transfer(new TransferRequest(system.id(), customer.id(), 1));
        TransactionResult result = execute("key-3", request);

        assertThat(result.type()).isEqualTo(com.example.paymentsledger.ledger.TransactionType.TRANSFER);
        assertThat(ledgerService.findAccount(customer.id()).balance()).isZero();
        assertThat(ledgerService.findAccount(destination.id()).balance()).isEqualTo(1);
    }

    private TransactionResult execute(String key, TransferRequest request) {
        return idempotencyService.execute(
                "POST /transfers",
                key,
                request,
                () -> ledgerService.transfer(request));
    }

    private Account createAccount(String currency, AccountType type) {
        return ledgerService.createAccount(new CreateAccountRequest(currency, type));
    }
}
