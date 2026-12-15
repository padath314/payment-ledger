package com.example.paymentsledger.ledger;

import java.time.Instant;
import java.util.UUID;

public record TransactionResult(
        UUID id,
        TransactionType type,
        String currency,
        Instant createdAt) {
}
