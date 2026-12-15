package com.example.paymentsledger.ledger;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.UUID;

public record DepositRequest(
        @NotNull UUID systemAccountId,
        @NotNull UUID customerAccountId,
        @Positive long amount) {
}
