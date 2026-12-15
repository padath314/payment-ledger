package com.example.paymentsledger.ledger;

import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class LedgerController {

    private final LedgerService ledgerService;

    public LedgerController(LedgerService ledgerService) {
        this.ledgerService = ledgerService;
    }

    @PostMapping("/deposits")
    @ResponseStatus(HttpStatus.CREATED)
    public TransactionResult deposit(@Valid @RequestBody DepositRequest request) {
        return ledgerService.deposit(request);
    }

    @PostMapping("/transfers")
    @ResponseStatus(HttpStatus.CREATED)
    public TransactionResult transfer(@Valid @RequestBody TransferRequest request) {
        return ledgerService.transfer(request);
    }

    @PostMapping("/transactions/{id}/reversal")
    @ResponseStatus(HttpStatus.CREATED)
    public TransactionResult reverse(@PathVariable UUID id) {
        return ledgerService.reverse(id);
    }
}
