package com.example.paymentsledger.account;

import com.example.paymentsledger.ledger.EntryPage;
import com.example.paymentsledger.ledger.LedgerService;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AccountController {

    private final LedgerService ledgerService;

    public AccountController(LedgerService ledgerService) {
        this.ledgerService = ledgerService;
    }

    @PostMapping("/accounts")
    @ResponseStatus(HttpStatus.CREATED)
    public Account create(@Valid @RequestBody CreateAccountRequest request) {
        return ledgerService.createAccount(request);
    }

    @GetMapping("/accounts/{id}")
    public Account get(@PathVariable UUID id) {
        return ledgerService.findAccount(id);
    }

    @GetMapping("/accounts/{id}/entries")
    public EntryPage entries(
            @PathVariable UUID id,
            @RequestParam(required = false) String cursor) {
        return ledgerService.findEntries(id, cursor);
    }
}
