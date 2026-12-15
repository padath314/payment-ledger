package com.example.paymentsledger.error;

import java.util.UUID;

public class OptimisticLockException extends RuntimeException {

    public OptimisticLockException(UUID accountId) {
        super("Account " + accountId + " changed during the transfer");
    }
}
