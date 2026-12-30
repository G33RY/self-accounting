package hu.gergoimre.selfaccounting.nav.common

/** One validation message NAV returned: technical (schema, decoding) or business (data content). */
data class NavValidationMessage(
    /** `ERROR`, `WARN` or `INFO` for business messages; `CRITICAL` or `ERROR` for technical ones. */
    val resultCode: String,
    val errorCode: String?,
    val message: String?,
    val pointer: NavValidationPointer? = null,
)

/** Where in the invoice a business validation message points. */
data class NavValidationPointer(
    val tag: String?,
    val value: String?,
    val line: Int?,
    val originalInvoiceNumber: String?,
)

/**
 * NAV rejected the request: a `GeneralErrorResponse`/`GeneralExceptionResponse` (funcCode `ERROR`) or a
 * non-XML HTTP error. [errorCode] is NAV's code, e.g. `INVALID_SECURITY_USER`, `FORBIDDEN`,
 * `INVALID_REQUEST_SIGNATURE`; the spec's error table explains each.
 */
class NavApiException(
    val operation: String,
    val httpStatus: Int,
    val funcCode: String?,
    val errorCode: String?,
    val navMessage: String?,
    val technicalValidationMessages: List<NavValidationMessage> = emptyList(),
    /**
     * Set when NAV's web application firewall refused the request before it reached the service (an HTML
     * "Request Rejected" page). NAV's helpdesk needs this support ID to say why; nothing in the request
     * body is at fault, the cause is usually the caller's network.
     */
    val gatewaySupportId: String? = null,
) : RuntimeException(
        buildString {
            append("NAV $operation failed (HTTP $httpStatus")
            gatewaySupportId?.let { append(", rejected by NAV's gateway, support ID $it") }
            funcCode?.let { append(", funcCode=$it") }
            errorCode?.let { append(", errorCode=$it") }
            append(")")
            navMessage?.let { append(": $it") }
            technicalValidationMessages.forEach { append("; ${it.resultCode} ${it.errorCode.orEmpty()} ${it.message.orEmpty()}".trimEnd()) }
        },
    )

/** The request got no answer from NAV: a network failure, a timeout or an interrupt. The caller decides whether to retry. */
class NavTransportException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)
