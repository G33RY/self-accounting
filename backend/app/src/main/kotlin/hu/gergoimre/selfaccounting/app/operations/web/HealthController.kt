package hu.gergoimre.selfaccounting.app.operations.web

import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.selfaccounting.app.fx.api.BaseRateService
import hu.gergoimre.selfaccounting.app.fx.api.BaseRateStatus
import hu.gergoimre.selfaccounting.app.fx.api.MnbFetchStatus
import hu.gergoimre.selfaccounting.app.nav.api.NavSyncStatus
import hu.gergoimre.selfaccounting.app.operations.api.OperationsAuthorities
import hu.gergoimre.selfaccounting.app.operations.internal.JobsHealth
import hu.gergoimre.selfaccounting.app.operations.internal.JobsHealthIndicator
import hu.gergoimre.selfaccounting.app.operations.internal.TelegramHealth
import hu.gergoimre.selfaccounting.app.operations.internal.TelegramPollingHealth
import io.swagger.v3.oas.annotations.Operation
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint
import org.springframework.boot.health.contributor.Status
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Instant

/** The public health: `UP` or `DOWN`, nothing else. */
data class HealthStatus(
    val status: String,
)

/** The details the owner sees on the Settings page. */
data class OperationsHealth(
    val status: String,
    val database: Boolean,
    val navConnected: Boolean,
    val lastNavSyncAt: Instant?,
    val lastMnbFetchAt: Instant?,
    /** The central bank base rate the self-check surcharge uses; null when the database is down. */
    val baseRate: BaseRateStatus?,
    val telegram: TelegramHealth,
    val jobs: JobsHealth,
)

/**
 * Health (docs/spring-platform-adoption.md §4.8). Actuator's aggregate owns UP/DOWN: the database,
 * plus indicators that report but never go DOWN. `/api/v1/health` is public and says only that, for
 * the deploy's check and an outside monitor; the owner's `/api/v1/operations/health` adds the details.
 */
@RestController
class HealthController(
    private val endpoint: HealthEndpoint,
    private val telegram: TelegramPollingHealth,
    private val jobs: JobsHealthIndicator,
    private val navSync: NavSyncStatus,
    private val mnbFetch: MnbFetchStatus,
    private val baseRates: BaseRateService,
) {
    @Operation(summary = "UP (200) or DOWN (503), never cached; public")
    @GetMapping("/api/v1/health")
    fun health(): ResponseEntity<HealthStatus> {
        val up = isUp()
        return ResponseEntity
            .status(if (up) HttpStatus.OK else HttpStatus.SERVICE_UNAVAILABLE)
            .cacheControl(CacheControl.noStore())
            .body(HealthStatus(if (up) UP else DOWN))
    }

    @HasAuthority(OperationsAuthorities.READ)
    @GetMapping("/api/v1/operations/health")
    fun details(): OperationsHealth {
        val database = endpoint.healthForPath(DATABASE)?.status == Status.UP
        return OperationsHealth(
            status = if (isUp()) UP else DOWN,
            database = database,
            navConnected = navSync.connected(),
            lastNavSyncAt = if (database) navSync.lastSyncAt() else null,
            lastMnbFetchAt = if (database) mnbFetch.lastFetchAt() else null,
            baseRate = if (database) baseRates.status() else null,
            telegram = telegram.snapshot(),
            jobs = if (database) jobs.snapshot() else JobsHealth(emptyList(), emptyList(), 0),
        )
    }

    // Every indicator is an AbstractHealthIndicator, which turns a failing check into DOWN, so the
    // aggregate is a status, never an error page.
    private fun isUp(): Boolean = endpoint.health().status == Status.UP

    private companion object {
        const val UP = "UP"
        const val DOWN = "DOWN"
        const val DATABASE = "db"
    }
}
