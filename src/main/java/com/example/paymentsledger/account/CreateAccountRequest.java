package com.example.paymentsledger.account;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record CreateAccountRequest(
        @NotBlank @Pattern(regexp = "[A-Z]{3}") String currency,
        @NotNull AccountType type) {
}
