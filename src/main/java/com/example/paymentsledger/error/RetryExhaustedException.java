package com.example.paymentsledger.error;

public class RetryExhaustedException extends RuntimeException {

    public RetryExhaustedException() {
        super("The transfer conflicted with concurrent updates; retry the request");
    }
}
