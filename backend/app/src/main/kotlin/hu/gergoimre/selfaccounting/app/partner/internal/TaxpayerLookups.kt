package hu.gergoimre.selfaccounting.app.partner.internal

import hu.gergoimre.selfaccounting.app.inbox.api.AlertDraft
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.partner.api.TaxpayerLookup
import hu.gergoimre.selfaccounting.app.partner.api.TaxpayerLookupFailed
import hu.gergoimre.selfaccounting.app.partner.api.TaxpayerRegister
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.Job
import hu.gergoimre.selfaccounting.app.platform.jobs.JobOutcome
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRunFailed
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryColumnsRepository
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryDecision
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicies
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import hu.gergoimre.selfaccounting.app.platform.jobs.Schedule
import hu.gergoimre.selfaccounting.core.classify.NameKey
import hu.gergoimre.selfaccounting.core.partner.DataSource
import hu.gergoimre.selfaccounting.core.partner.IdentifierKind
import hu.gergoimre.selfaccounting.core.partner.MasterData
import hu.gergoimre.selfaccounting.core.partner.Observed
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.LocalDate

/**
 * What one sweep did: lookups NAV answered, and lookups it refused or that failed (tried again later);
 * [refusedForPermission] of the failed ones NAV refused because the technical user lacks the right.
 */
data class TaxpayerLookupRun(
    val lookedUp: Int,
    val failed: Int,
    val refusedForPermission: Int,
)

/**
 * Looks up a new Hungarian tax number at NAV (queryTaxpayer) for the official name and address. Each
 * partner is a work item retried on its own row; with NAV not configured nothing is looked up and the
 * partners wait. The official name never replaces one the owner gave.
 */
@Component
class TaxpayerLookups(
    private val repo: PartnerRepository,
    private val taxpayerRepo: TaxpayerLookupRepository,
    private val identifierRepo: PartnerIdentifierRepository,
    private val resolver: PartnerResolver,
    private val retries: RetryColumnsRepository,
    private val policies: RetryPolicies,
    private val register: TaxpayerRegister,
    private val tx: TransactionTemplate,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** How a partner's [stored] lookup state reads: a waiting lookup with NAV not configured is not pending. */
    fun shown(stored: TaxpayerLookup?): TaxpayerLookup? =
        if (stored == TaxpayerLookup.PENDING && !register.enabled) TaxpayerLookup.NAV_NOT_SET_UP else stored

    /** Looks up the partners due. */
    fun lookUpDue(): TaxpayerLookupRun {
        if (!register.enabled) return TaxpayerLookupRun(0, 0, 0)
        val now = clock.instant()
        val due = retries.claimDue(TABLE, now, now.plus(LEASE), BATCH)
        val results = due.map { lookUp(PartnerId(it)) }
        return TaxpayerLookupRun(
            lookedUp = results.count { it == Result.LOOKED_UP },
            failed = results.count { it == Result.FAILED || it == Result.REFUSED_WITHOUT_PERMISSION },
            refusedForPermission = results.count { it == Result.REFUSED_WITHOUT_PERMISSION },
        )
    }

    private fun lookUp(id: PartnerId): Result {
        val torzsszam =
            identifierRepo
                .identifiers(listOf(id))
                .firstOrNull { it.identifier.kind == IdentifierKind.HU_TAX }
                ?.identifier
                ?.normalised
        if (torzsszam == null) {
            // The number was removed or moved by a merge since the lookup was asked for.
            retries.succeeded(TABLE, id.value, clock.instant())
            return Result.NOTHING_TO_LOOK_UP
        }
        val record =
            try {
                register.lookup(torzsszam)
            } catch (e: TaxpayerLookupFailed) {
                log.warn("NAV taxpayer lookup of partner {} failed: {}", id, e.message)
                if (retries.failed(TABLE, id.value, policies.forName(JOB, POLICY), e.message, clock.instant()) == RetryDecision.GiveUp) {
                    tx.executeWithoutResult { taxpayerRepo.setTaxpayerLookup(id, TaxpayerLookup.GAVE_UP, clock.instant()) }
                }
                return if (e.missingPermission) Result.REFUSED_WITHOUT_PERMISSION else Result.FAILED
            }
        tx.executeWithoutResult {
            val row = repo.lock(id) ?: return@executeWithoutResult
            val today = LocalDate.now(clock)
            val seen = Observed(DataSource.NAV_TAXPAYER, today)
            if (record.valid == false) {
                taxpayerRepo.setTaxpayerLookup(id, TaxpayerLookup.INVALID, clock.instant())
            } else {
                val name = record.name?.trim()?.takeIf { it.isNotEmpty() }
                if (name != null && name != row.displayName && MasterData.replaces(seen, Observed(row.nameSource, row.nameAsOf))) {
                    repo.setName(id, name, NameKey.of(name).ifEmpty { name.uppercase() }, DataSource.NAV_TAXPAYER, today)
                }
                record.address?.takeIf { it.hasAnyPart() }?.let { resolver.recordAddress(row, it, DataSource.NAV_TAXPAYER, today) }
                taxpayerRepo.setTaxpayerLookup(id, TaxpayerLookup.FOUND, clock.instant())
            }
            retries.succeeded(TABLE, id.value, clock.instant())
        }
        return Result.LOOKED_UP
    }

    private enum class Result { LOOKED_UP, FAILED, REFUSED_WITHOUT_PERMISSION, NOTHING_TO_LOOK_UP }

    companion object {
        const val JOB = "partner-taxpayer-lookup"
        private val TABLE = TaxpayerLookupRepository.TAXPAYER_LOOKUPS
        private val POLICY = RetryPolicy(5, Duration.ofMinutes(5), Duration.ofHours(6))
        private val LEASE = Duration.ofMinutes(2)
        private const val BATCH = 20
    }
}

/**
 * While NAV refuses taxpayer lookups for lack of the technical user's right, one alert says so, however
 * many partners it refused; it closes at the next lookup NAV answers. NAV's FORBIDDEN means "the
 * technical user in the request does not have the rights to query the endpoint service" (Online Számla
 * interface specification); which right queryTaxpayer needs is not documented, so the alert names none.
 */
@Component
class TaxpayerPermissionAlert(
    private val alerts: AlertService,
) {
    fun follow(run: TaxpayerLookupRun) {
        when {
            run.refusedForPermission > 0 -> {
                alerts.follow(TOPIC, AlertDraft(CODE, Severity.WARNING, Catalog.text("alert.$CODE"), dedupeKey = TOPIC))
            }

            run.lookedUp > 0 -> {
                alerts.follow(TOPIC, null)
            }

            else -> {
                // Nothing was refused or answered (only other failures): whether the right is missing is unknown.
            }
        }
    }

    private companion object {
        const val CODE = "NAV_TAXPAYER_LOOKUP_FORBIDDEN"
        const val TOPIC = "nav-taxpayer-lookup-forbidden"
    }
}

@Configuration
class PartnerJobs {
    /**
     * The sweep over partners whose tax number waits for a NAV lookup; each retries on its own row. A run
     * with a failed lookup is FAILED, with what it did, so the jobs page and JOB_FAILED tell the owner.
     */
    @Bean
    fun taxpayerLookupJob(
        lookups: TaxpayerLookups,
        permissionAlert: TaxpayerPermissionAlert,
    ) = Job(TaxpayerLookups.JOB, Schedule.Every(Duration.ofMinutes(1)), Duration.ofMinutes(2), RetryPolicy.NONE) {
        val run = lookups.lookUpDue()
        permissionAlert.follow(run)
        when {
            run.failed > 0 -> {
                throw JobRunFailed(
                    Catalog.text("job.result.taxpayerLookupsWithFailures", "count" to run.lookedUp, "failed" to run.failed),
                )
            }

            run.lookedUp == 0 -> {
                JobOutcome.Idle
            }

            else -> {
                JobOutcome.Done(Catalog.text("job.result.taxpayerLookups", "count" to run.lookedUp))
            }
        }
    }
}
