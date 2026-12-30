package hu.gergoimre.selfaccounting.app.filing.internal.eafaconnection

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.JobOutcome
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRunFailed
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.nav.common.NavApiException
import hu.gergoimre.selfaccounting.nav.common.NavTransportException
import hu.gergoimre.selfaccounting.nav.eafa.EafaClient
import hu.gergoimre.selfaccounting.nav.eafa.EafaClient.Companion.isMissingPermission
import hu.gergoimre.selfaccounting.nav.eafa.EafaConfig
import java.net.URI
import java.net.http.HttpTimeoutException
import java.time.Clock
import java.time.Duration
import java.time.LocalDate

/**
 * The eÁFA M2M address and technical user the connection test reaches, through the read-only
 * [EafaClient] only: it has no operation that uploads, finalizes or submits a return (owner rule O9,
 * EafaArchitectureTest). [client] is null while EAFA_BASE_URL or the NAV credentials are not set.
 */
class EafaConnectionTarget(
    val client: EafaClient?,
    val baseUrl: URI?,
    /** The 8-digit törzsszám the technical user acts for; not a secret. */
    val taxNumber: String,
)

/**
 * "Test the eÁFA connection": one `queryDeclarationList` over the past 35 days, which needs the login,
 * the password hash, the request signature and the "VM2M Kényelmi szolgáltatások, lekérdezések" right
 * to succeed, and changes nothing at NAV (eÁFA spec 2.4, pp. 167–169). The answer is told in plain
 * words with NAV's own code and message. Every answer but a connection fails the run: a NAV that did
 * not answer is retried by the job's policy, a refusal never (a wrong password tried again only risks
 * locking the technical user) and without an alert, as the owner reads it on the screen.
 */
class EafaConnectionCheck(
    private val target: EafaConnectionTarget,
    private val audit: AuditLog,
    private val clock: Clock,
    private val requestTimeout: Duration,
) {
    fun run(): JobOutcome {
        val result = check()
        audit.record(Actor.SYSTEM, AuditAction.EAFA_CONNECTION_TESTED, details = result.auditDetails())
        // Anything but a connection is a failed run, so the job list never calls it a success.
        if (result.outcome != Outcome.CONNECTED) throw JobRunFailed(result.text, retry = result.outcome.retried)
        return JobOutcome.Done(result.text)
    }

    private fun check(): Result {
        val client = target.client ?: return Result(Outcome.NOT_SET_UP, Catalog.text("job.result.eafaConnection.notSetUp"))
        val environment = environment()
        val today = LocalDate.now(clock)
        return try {
            val listed = client.queryDeclarationList(today.minusDays(WINDOW_DAYS - 1), today)
            Result(
                Outcome.CONNECTED,
                Catalog.text(
                    "job.result.eafaConnection.connected",
                    "environment" to environment.text,
                    "taxNumber" to target.taxNumber,
                    "count" to listed.size,
                ),
                environment,
            )
        } catch (e: NavApiException) {
            refused(e, environment)
        } catch (e: NavTransportException) {
            val reason =
                if (e.cause is HttpTimeoutException) {
                    Catalog.text("eafa.connection.reason.timeout", "seconds" to requestTimeout.toSeconds())
                } else {
                    Catalog.text("eafa.connection.reason.network")
                }
            Result(Outcome.UNREACHABLE, unreachable(environment, reason), environment)
        }
    }

    private fun refused(
        e: NavApiException,
        environment: Environment,
    ): Result {
        val code = e.errorCode
        val nav = listOf("environment" to environment.text, "code" to code, "message" to e.navMessage.orEmpty())
        val (outcome, text) =
            when {
                e.gatewaySupportId != null -> {
                    Outcome.GATEWAY_REFUSED to
                        Catalog.text(
                            "job.result.eafaConnection.gatewayRefused",
                            "environment" to environment.text,
                            "supportId" to e.gatewaySupportId,
                        )
                }

                code in LOGIN_ERRORS -> {
                    Outcome.WRONG_LOGIN to Catalog.text("job.result.eafaConnection.wrongLogin", nav)
                }

                e.isMissingPermission -> {
                    Outcome.RIGHTS_MISSING to Catalog.text("job.result.eafaConnection.rightsMissing", nav)
                }

                code in SIGNATURE_ERRORS -> {
                    Outcome.SIGNING_KEY_WRONG to Catalog.text("job.result.eafaConnection.signingKeyWrong", nav)
                }

                code in BUSY_ERRORS -> {
                    Outcome.UNREACHABLE to
                        unreachable(
                            environment,
                            Catalog.text(
                                "eafa.connection.reason.navBusy",
                                "code" to code,
                                "message" to e.navMessage.orEmpty(),
                            ),
                        )
                }

                code == null && (e.httpStatus >= HTTP_SERVER_ERROR || e.httpStatus == HTTP_TOO_MANY_REQUESTS) -> {
                    Outcome.UNREACHABLE to unreachable(environment, Catalog.text("eafa.connection.reason.http", "status" to e.httpStatus))
                }

                // An answer that is not NAV's XML: its body is never shown (it may be any page), only its status.
                code == null -> {
                    Outcome.UNEXPECTED_ANSWER to
                        Catalog.text(
                            "job.result.eafaConnection.unexpectedAnswer",
                            "environment" to environment.text,
                            "status" to e.httpStatus,
                        )
                }

                else -> {
                    Outcome.NAV_ERROR to Catalog.text("job.result.eafaConnection.navError", nav)
                }
            }
        return Result(outcome, text, environment, code, e.navMessage)
    }

    private fun unreachable(
        environment: Environment,
        reason: Text,
    ): Text = Catalog.text("job.result.eafaConnection.unreachable", "environment" to environment.text, "reason" to reason)

    /** Which NAV system EAFA_BASE_URL points at: test and live have separate technical users. */
    private fun environment(): Environment {
        val url = checkNotNull(target.baseUrl) { "a configured eÁFA client has its address" }
        val kind =
            when (url.normalize().toString().trimEnd('/')) {
                EafaConfig.TEST_BASE_URL.toString() -> EnvironmentKind.TEST
                EafaConfig.PRODUCTION_BASE_URL.toString() -> EnvironmentKind.PRODUCTION
                else -> EnvironmentKind.OTHER
            }
        return Environment(kind, Catalog.text("eafa.connection.environment.${kind.name}", "address" to url.authority))
    }

    private enum class EnvironmentKind { TEST, PRODUCTION, OTHER }

    private class Environment(
        val kind: EnvironmentKind,
        val text: Text,
    )

    private enum class Outcome(
        val retried: Boolean = false,
    ) {
        CONNECTED,
        NOT_SET_UP,
        WRONG_LOGIN,
        RIGHTS_MISSING,
        SIGNING_KEY_WRONG,
        GATEWAY_REFUSED,
        UNEXPECTED_ANSWER,
        NAV_ERROR,
        UNREACHABLE(retried = true),
    }

    private class Result(
        val outcome: Outcome,
        val text: Text,
        val environment: Environment? = null,
        val navErrorCode: String? = null,
        val navMessage: String? = null,
    ) {
        fun auditDetails(): Map<String, Any?> =
            mapOf(
                "eafaConnection" to outcome.name,
                "navEnvironment" to environment?.kind?.name,
                "navErrorCode" to navErrorCode,
                "navMessage" to navMessage,
            )
    }

    private companion object {
        /** NAV's longest date range for one `queryDeclarationList` (spec p. 167), so the test is one request. */
        const val WINDOW_DAYS = 35L

        const val HTTP_SERVER_ERROR = 500
        const val HTTP_TOO_MANY_REQUESTS = 429

        /**
         * The login, password, tax number or the user's tie to it (spec 2.4, pp. 207–209). NAV sends
         * NOT_REGISTERED_CUSTOMER and INVALID_USER_RELATION as HTTP 500, so the code decides, not the status.
         */
        val LOGIN_ERRORS = setOf("INVALID_SECURITY_USER", "NOT_REGISTERED_CUSTOMER", "INVALID_CUSTOMER", "INVALID_USER_RELATION")
        val SIGNATURE_ERRORS = setOf("INVALID_REQUEST_SIGNATURE")

        /** Maintenance and NAV's rate limit (spec p. 209): NAV itself says to try again later. */
        val BUSY_ERRORS = setOf("SERVICE_UNAVAILABLE", "TOO_MANY_REQUESTS")
    }
}
