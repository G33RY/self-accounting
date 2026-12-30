package hu.gergoimre.selfaccounting.app.operations.web

import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.selfaccounting.app.operations.api.OperationsAuthorities
import hu.gergoimre.selfaccounting.app.operations.api.OperationsError
import hu.gergoimre.selfaccounting.app.operations.internal.CspReportOutcome
import hu.gergoimre.selfaccounting.app.operations.internal.CspViolationReports
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.security.edge.SpaSecurityConfiguration
import io.swagger.v3.oas.annotations.Operation
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Where the browser posts the frontend's Content-Security-Policy violations. The browser sends no
 * Idempotency-Key, and a report logged twice harms nothing. At most one byte over the limit is read.
 */
@RestController
class CspReportController(
    private val reports: CspViolationReports,
) {
    @HasAuthority(OperationsAuthorities.REPORT_CSP)
    @PostMapping(
        SpaSecurityConfiguration.CSP_REPORT_PATH,
        consumes = [CspViolationReports.CONTENT_TYPE],
    )
    @Operation(summary = "A Content-Security-Policy violation report, as the browser sends it")
    fun report(request: HttpServletRequest): ResponseEntity<Unit> {
        val body = request.inputStream.use { it.readNBytes(CspViolationReports.MAX_REPORT_BYTES + 1) }
        return when (reports.receive(request.contentType, body)) {
            CspReportOutcome.ACCEPTED -> ResponseEntity.noContent().build()

            CspReportOutcome.TOO_LARGE -> throw OperationsError.CSP_REPORT_TOO_LARGE.exception(
                "maxBytes" to CspViolationReports.MAX_REPORT_BYTES,
            )

            CspReportOutcome.UNREADABLE -> throw OperationsError.CSP_REPORT_UNREADABLE.exception()
        }
    }
}
