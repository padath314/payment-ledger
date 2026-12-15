package com.example.paymentsledger.ledger;

import java.util.List;

public record EntryPage(List<Entry> entries, String nextCursor) {
}
