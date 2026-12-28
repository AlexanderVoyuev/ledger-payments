package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`in`.web

import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.AccountNotFoundException
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.IdempotencyKeyReusedException
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.InvalidTransferException
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.LedgerUnavailableException
import io.github.alexandervoyuev.ledgerpayments.transfers.domain.model.TransferRejection
import org.slf4j.LoggerFactory
import org.springframework.core.MethodParameter
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ProblemDetail
import org.springframework.http.converter.HttpMessageConverter
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.http.server.ServerHttpRequest
import org.springframework.http.server.ServerHttpResponse
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.AuthenticationServiceException
import org.springframework.security.core.AuthenticationException
import org.springframework.web.bind.MissingRequestHeaderException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.method.annotation.HandlerMethodValidationException
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice
import java.net.URI

/** Every error is a problem body with a `code`, as in the other services (`web-rules.md`). */
@RestControllerAdvice
internal class ApiExceptionHandler : ResponseBodyAdvice<ProblemDetail> {
    @ExceptionHandler(AuthenticationException::class)
    fun unauthenticated() = problem(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Sign in to use this API")

    /**
     * Nobody knows whether the token is good, because the identity provider does not answer. Anna may be signed in, so
     * she is not sent to a sign-in that is down as well (sign-in.md Q10).
     */
    @ExceptionHandler
    fun tokenCannotBeChecked(ex: AuthenticationServiceException): ProblemDetail {
        log.warn("No token can be checked: {}", ex.message)
        return problem(
            HttpStatus.SERVICE_UNAVAILABLE,
            "TEMPORARILY_UNAVAILABLE",
            "Your sign-in cannot be checked right now. Try again later",
        )
    }

    @ExceptionHandler(AccessDeniedException::class)
    fun missingPermission() =
        problem(HttpStatus.FORBIDDEN, "MISSING_PERMISSION", "This sign-in lacks the permission this request needs")

    /** The key is the only header a request must have, and the only parameter with constraints. */
    @ExceptionHandler(
        HttpMessageNotReadableException::class,
        InvalidTransferException::class,
        MissingRequestHeaderException::class,
        HandlerMethodValidationException::class,
        MethodArgumentTypeMismatchException::class,
    )
    fun invalidRequest(ex: Exception) =
        problem(
            HttpStatus.BAD_REQUEST,
            "VALIDATION_FAILED",
            when (ex) {
                is HttpMessageNotReadableException -> "The request body is missing or not a valid transfer"
                is InvalidTransferException -> ex.message
                is MethodArgumentTypeMismatchException -> "Parameter ${ex.name} is not valid"
                else -> "The Idempotency-Key header is required: 1 to 255 characters, not only spaces"
            },
        )

    /** 422, so a client never takes it for the 404 of a wrong address (send-transfer.md Q14). */
    @ExceptionHandler
    fun accountNotFound(ex: AccountNotFoundException) =
        problem(HttpStatus.UNPROCESSABLE_CONTENT, "ACCOUNT_NOT_FOUND", ex.message)

    @ExceptionHandler
    fun transferNotFound(ex: TransferNotFoundException) =
        problem(HttpStatus.NOT_FOUND, "TRANSFER_NOT_FOUND", ex.message)

    @ExceptionHandler
    fun idempotencyKeyReused(ex: IdempotencyKeyReusedException) =
        problem(HttpStatus.UNPROCESSABLE_CONTENT, "IDEMPOTENCY_KEY_REUSED", ex.message)

    @ExceptionHandler
    fun transferRejected(ex: TransferRejectedException): ProblemDetail {
        val detail =
            when (ex.reason) {
                TransferRejection.InsufficientFunds -> "The account does not hold enough money"
                TransferRejection.AccountClosed -> "One of the two accounts is closed"
                TransferRejection.CurrencyMismatch -> "An account is in another currency"
            }
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, codeOf(ex.reason), detail)
            .apply { setProperty("transferId", ex.id.value) }
    }

    /** No transfer was stored, so sending it again is safe (send-transfer.md Q13). */
    @ExceptionHandler
    fun ledgerUnavailable(ex: LedgerUnavailableException): ProblemDetail {
        log.warn("No account can be checked: {}", ex.cause?.message)
        return problem(
            HttpStatus.SERVICE_UNAVAILABLE,
            "TEMPORARILY_UNAVAILABLE",
            "Transfers cannot be sent right now. Try again later",
        )
    }

    override fun supports(
        returnType: MethodParameter,
        converterType: Class<out HttpMessageConverter<*>>,
    ) = returnType.parameterType == ProblemDetail::class.java

    /** Every error names the address that was asked for, without its query. */
    override fun beforeBodyWrite(
        body: ProblemDetail?,
        returnType: MethodParameter,
        selectedContentType: MediaType,
        selectedConverterType: Class<out HttpMessageConverter<*>>,
        request: ServerHttpRequest,
        response: ServerHttpResponse,
    ) = body?.apply { instance = URI.create(request.uri.rawPath) }

    private companion object {
        val log = LoggerFactory.getLogger(ApiExceptionHandler::class.java)
    }
}

private fun problem(
    status: HttpStatus,
    code: String,
    detail: String?,
) = ProblemDetail.forStatusAndDetail(status, detail).apply { setProperty("code", code) }
