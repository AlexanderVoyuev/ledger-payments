package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`in`.web

/**
 * The transfer is not completed, or another reversal of it is under way (reverse-transfer.md Rules 2 and 6). Or the
 * ledger knows no booking of it, although it is completed (Rule 4).
 */
internal class TransferNotReversibleException :
    RuntimeException("Only a completed transfer can be reversed, and only once")
