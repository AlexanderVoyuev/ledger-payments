package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`in`.web

import java.util.UUID

/** No such transfer, or someone else sent it: the caller cannot tell the two apart (send-transfer.md Rule 7). */
internal class TransferNotFoundException(
    id: UUID,
) : RuntimeException("Transfer $id was not found")
