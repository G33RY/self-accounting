package hu.gergoimre.selfaccounting.nav.common

import hu.gergoimre.selfaccounting.nav.xml.ntca.BasicResponseType
import hu.gergoimre.selfaccounting.nav.xml.ntca.FunctionCodeType
import hu.gergoimre.selfaccounting.nav.xml.ntca.GeneralErrorHeaderResponseType
import hu.gergoimre.selfaccounting.nav.xml.ntca.GeneralExceptionResponse
import hu.gergoimre.selfaccounting.nav.xml.ntca.TechnicalValidationResultType
import java.net.URI

/**
 * One NAV XML service (Online Számla `/invoiceService/v3` or eÁFA `/analyticsService/v2`): posts a
 * request, parses the answer and turns every kind of NAV error into a [NavApiException].
 *
 * NAV reports errors three ways, all handled here: a `GeneralErrorResponse` (service-specific type, with
 * technical validation messages), the NTCA `GeneralExceptionResponse`, or a non-XML HTTP error page.
 */
class NavXmlEndpoint(
    baseUrl: URI,
    private val transport: NavHttpTransport,
    private val xml: NavXml,
    /** Reads the technical validation messages of this service's own GeneralErrorResponse type. */
    private val technicalMessages: (GeneralErrorHeaderResponseType) -> List<TechnicalValidationResultType>,
) {
    private val base = baseUrl.toString().trimEnd('/')

    fun <R : BasicResponseType> call(
        operation: String,
        responseType: Class<R>,
        request: () -> Any,
    ): R = callRaw(operation, responseType, request).first

    inline fun <reified R : BasicResponseType> call(
        operation: String,
        noinline request: () -> Any,
    ): R = call(operation, R::class.java, request)

    /** [call] that also returns NAV's raw answer, for elements the published XSD does not declare yet. */
    fun <R : BasicResponseType> callRaw(
        operation: String,
        responseType: Class<R>,
        request: () -> Any,
    ): Pair<R, ByteArray> = exchange(operation, responseType) { uri -> transport.post(uri, xml.marshal(request())) }

    /** A multipart call: the signed request XML and the [file] bytes as the octet-stream part. */
    fun <R : BasicResponseType> callMultipart(
        operation: String,
        responseType: Class<R>,
        file: ByteArray,
        fileName: String,
        request: () -> Any,
    ): R = exchange(operation, responseType) { uri -> transport.postMultipart(uri, xml.marshal(request()), file, fileName) }.first

    private fun <R : BasicResponseType> exchange(
        operation: String,
        responseType: Class<R>,
        send: (URI) -> NavHttpResponse,
    ): Pair<R, ByteArray> {
        val response = send(URI("$base/$operation"))
        val parsed = parseOrNull(response.body)
        if (response.status != HTTP_OK || !responseType.isInstance(parsed)) throw toException(operation, response, parsed)
        val typed = responseType.cast(parsed)
        val result = typed.result
        if (result != null && result.funcCode == FunctionCodeType.ERROR) {
            throw NavApiException(operation, response.status, result.funcCode.name, result.errorCode, result.message)
        }
        return typed to response.body
    }

    private fun parseOrNull(body: ByteArray): Any? =
        if (body.isEmpty()) {
            null
        } else {
            // A non-XML body (e.g. a gateway HTML page) is reported through the HTTP status in toException instead.
            runCatching { xml.unmarshal(body) }.getOrNull()
        }

    private fun toException(
        operation: String,
        response: NavHttpResponse,
        parsed: Any?,
    ): NavApiException =
        when (parsed) {
            is GeneralErrorHeaderResponseType -> {
                NavApiException(
                    operation = operation,
                    httpStatus = response.status,
                    funcCode = parsed.result?.funcCode?.name,
                    errorCode = parsed.result?.errorCode,
                    navMessage = parsed.result?.message,
                    technicalValidationMessages = technicalMessages(parsed).map(::technical),
                )
            }

            is GeneralExceptionResponse -> {
                NavApiException(operation, response.status, parsed.funcCode?.name, parsed.errorCode, parsed.message)
            }

            else -> {
                gatewayRejection(operation, response) ?: NavApiException(
                    operation = operation,
                    httpStatus = response.status,
                    funcCode = null,
                    errorCode = null,
                    navMessage =
                        "unexpected response: " +
                            String(response.body.copyOf(minOf(response.body.size, UNEXPECTED_BODY_PREVIEW_BYTES)), Charsets.UTF_8),
                )
            }
        }

    private fun gatewayRejection(
        operation: String,
        response: NavHttpResponse,
    ): NavApiException? {
        val text = String(response.body, Charsets.UTF_8)
        if (!text.contains("<title>Request Rejected</title>")) return null
        return NavApiException(
            operation = operation,
            httpStatus = response.status,
            funcCode = null,
            errorCode = null,
            navMessage = "The requested URL was rejected",
            gatewaySupportId = SUPPORT_ID.find(text)?.groupValues?.get(1) ?: "unknown",
        )
    }

    companion object {
        private const val HTTP_OK = 200

        /** How much of an unparsable answer goes into the error message. */
        private const val UNEXPECTED_BODY_PREVIEW_BYTES = 300
        private val SUPPORT_ID = Regex("support ID is:\\s*([0-9]+)")

        fun technical(t: TechnicalValidationResultType) =
            NavValidationMessage(t.validationResultCode.name, t.validationErrorCode, t.message)
    }
}
