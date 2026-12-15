package com.example.paymentsledger.account;

import java.time.Instant;
import java.util.UUID;

public record Account(
        UUID id,
        String currency,
        AccountType type,
        long balance,
        long version,
        Instant createdAt) {
}
