package io.github.alexandervoyuev.ledgerpayments.ledger.domain.model;

/**
 * Who asked for a booking, their own id for it, such as the transfer id, and its kind. A booking is unique by all three
 * (book-journal-entry.md Rule 5, Q9), and they are kept with the entry for as long as it exists.
 */
public record BookingSource(String caller, String callerId, BookingKind kind) {
}
