package com.example.paymentsledger.ledger;

import java.time.Instant;
import java.util.UUID;

public record Entry(
        UUID id,
        UUID transactionId,
        UUID accountId,
        long amount,
        Instant createdAt) {
}
