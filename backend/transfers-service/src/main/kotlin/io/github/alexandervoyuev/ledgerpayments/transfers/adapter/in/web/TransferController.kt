package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`in`.web

import com.fasterxml.jackson.annotation.JsonInclude
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.GetTransferAsOfficerUseCase
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.GetTransferUseCase
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.ReverseTransferCommand
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.ReverseTransferResult
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.ReverseTransferUseCase
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.SendTransferCommand
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.SendTransferResult
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.SendTransferUseCase
import io.github.alexandervoyuev.ledgerpayments.transfers.application.port.`in`.TransferWithReversals
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Currency
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.CustomerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Money
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.OfficerId
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.Reversal
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.ReversalState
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
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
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
    private val getTransferAsOfficer: GetTransferAsOfficerUseCase,
    private val reverseTransfer: ReverseTransferUseCase,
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
        if (result is SendTransferResult.Replayed) markAsRepeat(response)
        val transfer = result.transfer
        // Only a repeat can find it reversed, and gets the transfer as it is now (reverse-transfer.md Rule 3).
        return when (val state = transfer.state) {
            TransferState.Completed, is TransferState.Reversed -> answer(HttpStatus.CREATED, transfer)
            TransferState.Requested, TransferState.Pending -> answer(HttpStatus.ACCEPTED, transfer)
            is TransferState.Rejected -> throw TransferRejectedException(transfer.id, state.reason)
        }
    }

    /**
     * Of all customers, only its sender sees a transfer (send-transfer.md Rule 7). A bank officer sees every transfer,
     * and its reversals too (reverse-transfer.md Rule 1).
     */
    @GetMapping("/{id}")
    fun get(
        signIn: JwtAuthenticationToken,
        @PathVariable id: UUID,
    ): TransferResponse {
        val shown =
            if (isOnlyABankOfficer(signIn)) {
                getTransferAsOfficer.get(TransferId(id))?.let(TransferResponse::forOfficer)
            } else {
                getTransfer.get(TransferId(id), customerOf(signIn.token))?.let(TransferResponse::of)
            }
        return shown ?: throw TransferNotFoundException(id)
    }

    /** The officer is whoever signed in, never someone the request names (reverse-transfer.md Rule 7). */
    @PostMapping("/{id}/reversal")
    fun reverse(
        @AuthenticationPrincipal officer: Jwt,
        @PathVariable id: UUID,
        @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 255) key: String,
        @RequestBody request: ReverseTransferRequest,
        response: HttpServletResponse,
    ): ResponseEntity<TransferResponse> {
        val command = request.from(OfficerId(UUID.fromString(officer.subject)), id, key)
        val result = reverseTransfer.reverse(command)
        if (result.repeated) markAsRepeat(response)
        val problem =
            when (result) {
                is ReverseTransferResult.Asked -> return answer(statusOf(result.transfer), result.transfer)
                is ReverseTransferResult.Refused -> problemOf(result.reason)
                ReverseTransferResult.NotReversible -> TransferNotReversibleException()
                ReverseTransferResult.NotFound -> TransferNotFoundException(id)
            }
        throw problem
    }

    /** Until the ledger confirms the reversal, nobody knows whether the money is back (reverse-transfer.md Rule 6). */
    private fun statusOf(asked: Transfer) =
        if (asked.state is TransferState.Reversed) HttpStatus.CREATED else HttpStatus.ACCEPTED

    /** Set at once, so it also reaches the answer about a refusal, which [ApiExceptionHandler] writes. */
    private fun markAsRepeat(response: HttpServletResponse) = response.setHeader("Idempotent-Replayed", "true")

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

internal data class ReverseTransferRequest(
    val reason: String,
) {
    fun from(
        officer: OfficerId,
        transfer: UUID,
        key: String,
    ) = ReverseTransferCommand(TransferId(transfer), officer, reason, key)
}

/**
 * @property rejectionReason only for a rejected transfer; otherwise the field is left out (send-transfer.md Q18)
 * @property reversedAt only for a reversed transfer; otherwise the field is left out (reverse-transfer.md Rule 7, Q13)
 * @property reversals only for a bank officer, even when there are none; a customer never gets the field
 * (reverse-transfer.md Q8)
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
internal data class TransferResponse(
    val id: UUID,
    val state: String,
    val rejectionReason: String?,
    val reversedAt: Instant?,
    val fromAccountId: UUID,
    val toAccountId: UUID,
    val amountMinor: Long,
    val feeMinor: Long,
    val currency: String,
    val createdAt: Instant,
    val reversals: List<ReversalResponse>? = null,
) {
    companion object {
        fun of(transfer: Transfer) =
            TransferResponse(
                id = transfer.id.value,
                state = nameOf(transfer.state),
                rejectionReason = (transfer.state as? TransferState.Rejected)?.let { codeOf(it.reason) },
                reversedAt = (transfer.state as? TransferState.Reversed)?.at,
                fromAccountId = transfer.from.value,
                toAccountId = transfer.to.value,
                amountMinor = transfer.amount.minor,
                feeMinor = transfer.fee.minor,
                currency = transfer.amount.currency.name,
                createdAt = transfer.createdAt,
            )

        fun forOfficer(shown: TransferWithReversals) =
            of(shown.transfer).copy(reversals = shown.reversals.map(ReversalResponse::of))

        private fun nameOf(state: TransferState) =
            when (state) {
                TransferState.Requested -> "REQUESTED"
                TransferState.Pending -> "PENDING"
                TransferState.Completed -> "COMPLETED"
                is TransferState.Rejected -> "REJECTED"
                is TransferState.Reversed -> "REVERSED"
            }
    }
}

/** @property refusalReason only for a refused reversal; otherwise the field is left out */
@JsonInclude(JsonInclude.Include.NON_NULL)
internal data class ReversalResponse(
    val state: String,
    val refusalReason: String?,
    val officerId: UUID,
    val requestedAt: Instant,
    val reason: String,
) {
    companion object {
        fun of(reversal: Reversal) =
            ReversalResponse(
                state = nameOf(reversal.state),
                refusalReason = (reversal.state as? ReversalState.Refused)?.let { codeOf(it.reason) },
                officerId = reversal.officer.value,
                requestedAt = reversal.requestedAt,
                reason = reversal.reason,
            )

        private fun nameOf(state: ReversalState) =
            when (state) {
                ReversalState.Pending -> "PENDING"
                ReversalState.Done -> "DONE"
                is ReversalState.Refused -> "REFUSED"
            }
    }
}
