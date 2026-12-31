package io.github.alexandervoyuev.ledgerpayments.transfers.adapter.`in`.web

import org.springframework.core.MethodParameter
import org.springframework.http.MediaType
import org.springframework.http.ProblemDetail
import org.springframework.http.converter.HttpMessageConverter
import org.springframework.http.server.ServerHttpRequest
import org.springframework.http.server.ServerHttpResponse
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice
import java.net.URI

/** Every error of [ApiExceptionHandler] names the address that was asked for, without its query. */
@RestControllerAdvice
internal class ProblemAddressAdvice : ResponseBodyAdvice<ProblemDetail> {
    override fun supports(
        returnType: MethodParameter,
        converterType: Class<out HttpMessageConverter<*>>,
    ) = returnType.parameterType == ProblemDetail::class.java

    override fun beforeBodyWrite(
        body: ProblemDetail?,
        returnType: MethodParameter,
        selectedContentType: MediaType,
        selectedConverterType: Class<out HttpMessageConverter<*>>,
        request: ServerHttpRequest,
        response: ServerHttpResponse,
    ) = body?.apply { instance = URI.create(request.uri.rawPath) }
}
