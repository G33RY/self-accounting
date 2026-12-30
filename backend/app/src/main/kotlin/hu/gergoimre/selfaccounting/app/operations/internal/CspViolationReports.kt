package hu.gergoimre.selfaccounting.app.operations.internal

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Duration
import java.time.Instant

/** What became of one report the browser posted. */
enum class CspReportOutcome {
    /** Read; its violation was logged, or left out because of the rate limit. */
    ACCEPTED,

    /** Over [CspViolationReports.MAX_REPORT_BYTES]: not read. */
    TOO_LARGE,

    /** Not a Content-Security-Policy report as a browser sends one. */
    UNREADABLE,
}

/**
 * Logs the Content-Security-Policy violations the browser reports for the frontend's report-only
 * policy (SpaSecurityConfiguration), so the policy can be made enforcing once a deploy shows none.
 * The endpoint is reachable by any page the owner opens, so what it writes is bounded: a report over
 * [MAX_REPORT_BYTES] is refused, each value is cut to [MAX_VALUE_CHARS] and keeps no query string or
 * fragment (an address may carry something private there), and at most [MAX_LINES_PER_MINUTE] lines
 * are written a minute, with one line counting the rest.
 */
@Component
class CspViolationReports(
    private val json: JsonMapper,
    private val clock: Clock,
    private val log: (String) -> Unit,
) {
    @Autowired
    constructor(json: JsonMapper, clock: Clock) : this(json, clock, LOGGER::warn)

    private var windowStart: Instant = Instant.MIN
    private var linesInWindow = 0
    private var leftOut = 0

    /** Reads the report the browser posted as [contentType] and logs its violation. */
    fun receive(
        contentType: String?,
        body: ByteArray,
    ): CspReportOutcome {
        if (body.size > MAX_REPORT_BYTES) return CspReportOutcome.TOO_LARGE
        val report = read(contentType, body) ?: return CspReportOutcome.UNREADABLE
        write(describe(report))
        return CspReportOutcome.ACCEPTED
    }

    /** The `csp-report` object of the body `report-uri` posts (CSP Level 2, 4.4), with dashed field names. */
    private fun read(
        contentType: String?,
        body: ByteArray,
    ): JsonNode? {
        if (contentType?.substringBefore(';')?.trim()?.lowercase() != CONTENT_TYPE) return null
        val root =
            try {
                json.readTree(body)
            } catch (_: JacksonException) {
                return null
            }
        return root.get("csp-report")?.takeIf { it.isObject }
    }

    private fun describe(report: JsonNode): String {
        fun text(name: String) =
            report
                .get(name)
                ?.takeIf { it.isValueNode }
                ?.asString()
                ?.takeIf { it.isNotBlank() }
        val source = text("source-file")?.let { file -> listOfNotNull(address(file), text("line-number")?.let(::clean)).joinToString(":") }
        return buildString {
            append("CSP violation (report-only): ")
            append(clean(text("effective-directive") ?: text("violated-directive") ?: "unknown"))
            append(" blocked ").append(text("blocked-uri")?.let(::address) ?: "unknown")
            append(" on ").append(text("document-uri")?.let(::address) ?: "unknown")
            if (source != null) append(" from ").append(source)
        }
    }

    @Synchronized
    private fun write(line: String) {
        val now = clock.instant()
        if (now >= windowStart.plus(WINDOW)) {
            if (leftOut > 0) log("CSP violations: $leftOut more in the last minute were not logged")
            windowStart = now
            linesInWindow = 0
            leftOut = 0
        }
        if (linesInWindow < MAX_LINES_PER_MINUTE) {
            linesInWindow++
            log(line)
        } else {
            leftOut++
        }
    }

    companion object {
        /** What the browser posts to a `report-uri`. */
        const val CONTENT_TYPE = "application/csp-report"
        const val MAX_REPORT_BYTES = 16 * 1024
        const val MAX_VALUE_CHARS = 200
        const val MAX_LINES_PER_MINUTE = 20
        private val WINDOW: Duration = Duration.ofMinutes(1)
        private val LOGGER = LoggerFactory.getLogger(CspViolationReports::class.java)

        /** An address without its query string and fragment; a keyword such as `inline` or `eval` stays as it is. */
        private fun address(value: String): String = clean(value.substringBefore('?').substringBefore('#'))

        /** No control characters (a line break would start a forged log line), and at most [MAX_VALUE_CHARS]. */
        private fun clean(value: String): String {
            val printable = value.map { if (it.isISOControl()) ' ' else it }.joinToString("")
            return if (printable.length <= MAX_VALUE_CHARS) printable else printable.take(MAX_VALUE_CHARS) + "…"
        }
    }
}
