package com.example.paymentsledger.ledger;

import com.example.paymentsledger.idempotency.IdempotencyService;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class LedgerController {

    private final LedgerService ledgerService;
    private final IdempotencyService idempotencyService;

    public LedgerController(
            LedgerService ledgerService,
            IdempotencyService idempotencyService) {
        this.ledgerService = ledgerService;
        this.idempotencyService = idempotencyService;
    }

    @PostMapping("/deposits")
    @ResponseStatus(HttpStatus.CREATED)
    public TransactionResult deposit(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody DepositRequest request) {
        return idempotencyService.execute(
                "POST /deposits",
                idempotencyKey,
                request,
                () -> ledgerService.deposit(request));
    }

    @PostMapping("/transfers")
    @ResponseStatus(HttpStatus.CREATED)
    public TransactionResult transfer(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody TransferRequest request) {
        return idempotencyService.execute(
                "POST /transfers",
                idempotencyKey,
                request,
                () -> ledgerService.transfer(request));
    }

    @PostMapping("/transactions/{id}/reversal")
    @ResponseStatus(HttpStatus.CREATED)
    public TransactionResult reverse(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @PathVariable UUID id) {
        ReversalRequest request = new ReversalRequest(id);
        return idempotencyService.execute(
                "POST /transactions/{id}/reversal",
                idempotencyKey,
                request,
                () -> ledgerService.reverse(id));
    }

    private record ReversalRequest(UUID transactionId) {
    }
}
