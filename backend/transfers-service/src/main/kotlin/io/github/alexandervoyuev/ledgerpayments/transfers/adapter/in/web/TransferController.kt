package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`in`.web

import com.fasterxml.jackson.annotation.JsonInclude
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.GetTransferUseCase
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.SendTransferCommand
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.SendTransferResult
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.SendTransferUseCase
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Transfer
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferState
import jakarta.servlet.http.HttpServletResponse
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.net.URI
import java.time.Instant
import java.util.UUID

@RestController
@RequestMapping("/api/v1/transfers")
internal class TransferController(
    private val sendTransfer: SendTransferUseCase,
    private val getTransfer: GetTransferUseCase,
) {
    /** The sender is whoever signed in, never someone the request names (send-transfer.md Rule 1). */
    @PostMapping
    fun send(
        @AuthenticationPrincipal customer: Jwt,
        @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 255) key: String,
        @RequestBody request: SendTransferRequest,
        response: HttpServletResponse,
    ): ResponseEntity<TransferResponse> {
        val result = sendTransfer.send(request.from(customerOf(customer), key))
        // Set here, so it also reaches the answer about a rejected transfer, which ApiExceptionHandler writes.
        if (result is SendTransferResult.Replayed) response.setHeader("Idempotent-Replayed", "true")
        val transfer = result.transfer
        return when (val state = transfer.state) {
            TransferState.Completed -> answer(HttpStatus.CREATED, transfer)
            TransferState.Requested, TransferState.Pending -> answer(HttpStatus.ACCEPTED, transfer)
            is TransferState.Rejected -> throw TransferRejectedException(transfer.id, state.reason)
        }
    }

    /** Only its sender sees a transfer (send-transfer.md Rule 7). */
    @GetMapping("/{id}")
    fun get(
        @AuthenticationPrincipal customer: Jwt,
        @PathVariable id: UUID,
    ): TransferResponse =
        getTransfer.get(TransferId(id), customerOf(customer))?.let(TransferResponse::of)
            ?: throw TransferNotFoundException(id)

    private fun customerOf(token: Jwt) = CustomerId(UUID.fromString(token.subject))

    private fun answer(
        status: HttpStatus,
        transfer: Transfer,
    ) = ResponseEntity
        .status(status)
        .location(URI.create("/api/v1/transfers/${transfer.id.value}"))
        .body(TransferResponse.of(transfer))
}

internal data class SendTransferRequest(
    val fromAccountId: UUID,
    val toAccountId: UUID,
    val amountMinor: Long,
    val currency: Currency,
) {
    fun from(
        sender: CustomerId,
        key: String,
    ) = SendTransferCommand(sender, AccountId(fromAccountId), AccountId(toAccountId), Money(amountMinor, currency), key)
}

/** @property rejectionReason only for a rejected transfer; otherwise the field is left out (send-transfer.md Q18) */
@JsonInclude(JsonInclude.Include.NON_NULL)
internal data class TransferResponse(
    val id: UUID,
    val state: String,
    val rejectionReason: String?,
    val fromAccountId: UUID,
    val toAccountId: UUID,
    val amountMinor: Long,
    val feeMinor: Long,
    val currency: String,
    val createdAt: Instant,
) {
    companion object {
        fun of(transfer: Transfer) =
            TransferResponse(
                id = transfer.id.value,
                state = nameOf(transfer.state),
                rejectionReason = (transfer.state as? TransferState.Rejected)?.let { codeOf(it.reason) },
                fromAccountId = transfer.from.value,
                toAccountId = transfer.to.value,
                amountMinor = transfer.amount.minor,
                feeMinor = transfer.fee.minor,
                currency = transfer.amount.currency.name,
                createdAt = transfer.createdAt,
            )

        private fun nameOf(state: TransferState) =
            when (state) {
                TransferState.Requested -> "REQUESTED"
                TransferState.Pending -> "PENDING"
                TransferState.Completed -> "COMPLETED"
                is TransferState.Rejected -> "REJECTED"
            }
    }
}
