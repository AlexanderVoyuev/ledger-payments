package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.in.web;

import jakarta.validation.constraints.NotNull;

record OpenAccountRequest(@NotNull String currency) {
}
