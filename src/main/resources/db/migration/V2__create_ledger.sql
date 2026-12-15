CREATE TABLE accounts (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    currency CHAR(3) NOT NULL,
    type VARCHAR(16) NOT NULL,
    balance BIGINT NOT NULL DEFAULT 0,
    version BIGINT NOT NULL DEFAULT 1,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT accounts_currency_check CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT accounts_type_check CHECK (type IN ('CUSTOMER', 'SYSTEM')),
    CONSTRAINT accounts_customer_nonnegative_check
        CHECK (type <> 'CUSTOMER' OR balance >= 0),
    CONSTRAINT accounts_version_positive_check CHECK (version > 0)
);

CREATE TABLE transactions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    type VARCHAR(16) NOT NULL,
    currency CHAR(3) NOT NULL,
    reversal_of UUID UNIQUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT transactions_type_check CHECK (type IN ('DEPOSIT', 'TRANSFER', 'REVERSAL')),
    CONSTRAINT transactions_currency_check CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT transactions_reversal_of_fk
        FOREIGN KEY (reversal_of) REFERENCES transactions (id),
    CONSTRAINT transactions_reversal_not_self_check CHECK (reversal_of IS NULL OR reversal_of <> id)
);

CREATE TABLE entries (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    transaction_id UUID NOT NULL,
    account_id UUID NOT NULL,
    amount BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT entries_transaction_fk
        FOREIGN KEY (transaction_id) REFERENCES transactions (id),
    CONSTRAINT entries_account_fk
        FOREIGN KEY (account_id) REFERENCES accounts (id),
    CONSTRAINT entries_amount_nonzero_check CHECK (amount <> 0)
);

CREATE INDEX entries_transaction_id_idx ON entries (transaction_id);
CREATE INDEX entries_account_created_idx ON entries (account_id, created_at, id);

CREATE OR REPLACE FUNCTION enforce_transaction_integrity(transaction_uuid UUID)
RETURNS VOID
LANGUAGE plpgsql
AS $$
BEGIN
    IF (
        SELECT COUNT(*)
        FROM entries
        WHERE transaction_id = transaction_uuid
    ) < 2 THEN
        RAISE EXCEPTION 'transaction % must contain at least two entries', transaction_uuid;
    END IF;

    IF EXISTS (
        SELECT 1
        FROM entries e
        JOIN accounts a ON a.id = e.account_id
        JOIN transactions t ON t.id = e.transaction_id
        WHERE e.transaction_id = transaction_uuid
          AND a.currency <> t.currency
    ) THEN
        RAISE EXCEPTION 'transaction % contains entries in a different currency', transaction_uuid;
    END IF;

    IF (
        SELECT COALESCE(SUM(e.amount), 0)
        FROM entries e
        WHERE e.transaction_id = transaction_uuid
    ) <> 0 THEN
        RAISE EXCEPTION 'transaction % entries must sum to zero', transaction_uuid;
    END IF;
END;
$$;

CREATE OR REPLACE FUNCTION check_transaction_integrity()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    PERFORM enforce_transaction_integrity(NEW.id);
    RETURN NEW;
END;
$$;

CREATE OR REPLACE FUNCTION check_entry_transaction_integrity()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    PERFORM enforce_transaction_integrity(NEW.transaction_id);
    RETURN NEW;
END;
$$;

CREATE CONSTRAINT TRIGGER transactions_integrity_check
AFTER INSERT OR UPDATE ON transactions
DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW
EXECUTE FUNCTION check_transaction_integrity();

CREATE CONSTRAINT TRIGGER entries_integrity_check
AFTER INSERT OR UPDATE ON entries
DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW
EXECUTE FUNCTION check_entry_transaction_integrity();

CREATE OR REPLACE FUNCTION reject_entry_mutation()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    RAISE EXCEPTION USING
        ERRCODE = '23514',
        MESSAGE = 'ledger entries are append-only';
END;
$$;

CREATE TRIGGER entries_reject_update
BEFORE UPDATE ON entries
FOR EACH ROW
EXECUTE FUNCTION reject_entry_mutation();

CREATE TRIGGER entries_reject_delete
BEFORE DELETE ON entries
FOR EACH ROW
EXECUTE FUNCTION reject_entry_mutation();
