package hu.gergoimre.selfaccounting.app.intake.web

import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.platform.web.idempotency.RequiresIdempotencyKey
import hu.gergoimre.selfaccounting.app.intake.api.IntakeAuthorities
import hu.gergoimre.selfaccounting.app.intake.api.IntakeError
import hu.gergoimre.selfaccounting.app.intake.internal.IntakeAccepted
import hu.gergoimre.selfaccounting.app.intake.internal.IntakeMails
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.common.sha256Hex
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import io.swagger.v3.oas.annotations.Parameter
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Called by the e-mail Worker with the service token; Access + [SecurityConfig] restrict it to that
 * identity. The mail is stored, then processed; the answer is 202 either way, since a processing
 * failure is retried here, not by the Worker (docs/spring-platform-adoption.md §7.2).
 */
@RestController
@RequestMapping("/api/v1/intake")
class EmailIntakeController(
    private val mails: IntakeMails,
    private val props: AppProperties,
) {
    @RequiresIdempotencyKey
    @HasAuthority(IntakeAuthorities.SUBMIT)
    @PostMapping("/email", consumes = ["message/rfc822", "application/octet-stream", "text/plain"])
    fun email(
        request: HttpServletRequest,
        @RequestHeader("X-Envelope-From", required = false) envelopeFrom: String?,
        @RequestHeader("X-Envelope-To", required = false) envelopeTo: String?,
        @Parameter(description = "The Worker's key for this mail, the same on every re-delivery; the content's hash when absent")
        @RequestHeader("X-Intake-Key", required = false) intakeKey: String?,
    ): ResponseEntity<IntakeAccepted> {
        val raw = readWithinLimit(request)
        if (raw.isEmpty()) throw IntakeError.EMPTY.exception()
        val key = intakeKey?.trim()?.takeIf { it.isNotEmpty() } ?: sha256Hex(raw)
        return ResponseEntity.accepted().body(mails.accept(raw, key, envelopeFrom, envelopeTo, Actor.current()))
    }

    private fun readWithinLimit(request: HttpServletRequest): ByteArray {
        val limit = props.intake.maxMessageBytes
        if (request.contentLengthLong > limit) throw IntakeError.TOO_LARGE.exception("limitBytes" to limit)
        // Content-Length may be absent (chunked): read one byte past the limit to tell.
        val raw = request.inputStream.readNBytes((limit + 1).toInt())
        if (raw.size > limit) throw IntakeError.TOO_LARGE.exception("limitBytes" to limit)
        return raw
    }
}
