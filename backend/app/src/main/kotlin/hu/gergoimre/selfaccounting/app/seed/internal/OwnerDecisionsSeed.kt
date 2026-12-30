package hu.gergoimre.selfaccounting.app.seed.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.partner.api.PartnerDecisions
import hu.gergoimre.selfaccounting.app.partner.api.SeededDecisions
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.JobOutcome
import hu.gergoimre.selfaccounting.app.platform.jobs.StartupJob
import hu.gergoimre.selfaccounting.core.classify.BankCategory
import hu.gergoimre.selfaccounting.core.classify.SupplyKind
import hu.gergoimre.selfaccounting.core.partner.DecisionField
import hu.gergoimre.selfaccounting.core.partner.PrintedParty
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/** The owner's recorded decisions, from the file OWNER_DECISIONS_FILE names (format: deploy/owner-decisions.example.json). */
data class OwnerDecisions(
    val version: Int,
    val source: String,
    val suppliers: List<SupplierEntry>,
    val bank: List<BankEntry>,
) {
    /** Identified by the Hungarian tax number, else the EU VAT number, else the name. */
    data class SupplierEntry(
        val name: String,
        val huTaxNumber: String? = null,
        val euVatNumber: String? = null,
        val vatTreatment: VatTreatment,
        val supplyKind: SupplyKind? = null,
        val deductibleShare: BigDecimal? = null,
        /** The supplier's invoices fall due on their issue date (DUE_ON_ISSUE); false or left out: not decided. */
        val dueOnIssue: Boolean = false,
        val note: String,
    ) {
        fun toSeeded() =
            SeededDecisions(
                party = PrintedParty(name, huTaxNumber, euVatNumber),
                values =
                    buildMap {
                        // One treatment in the file: it decides the direction(s) it belongs to (UNSUPPORTED both).
                        if (vatTreatment.inbound) put(DecisionField.VAT_TREATMENT_INBOUND, vatTreatment.name)
                        if (vatTreatment.outbound) put(DecisionField.VAT_TREATMENT_OUTBOUND, vatTreatment.name)
                        supplyKind?.let { put(DecisionField.SUPPLY_KIND, it.name) }
                        deductibleShare?.let { put(DecisionField.DEDUCTIBLE_SHARE, it.toPlainString()) }
                        if (dueOnIssue) put(DecisionField.DUE_ON_ISSUE, "true")
                    },
                note = note,
            )
    }

    /** A bank counterparty or description, by name. */
    data class BankEntry(
        val name: String,
        val category: BankCategory,
        val revenueInFull: Boolean = false,
        val note: String,
    ) {
        fun toSeeded() =
            SeededDecisions(
                party = PrintedParty(name),
                values = mapOf(DecisionField.BANK_CATEGORY to category.name, DecisionField.REVENUE_IN_FULL to revenueInFull.toString()),
                note = note,
                ownAccount = category == BankCategory.OWN_TRANSFER,
            )
    }
}

/**
 * Loads the owner's decisions onto their partners, once per seed version, so the app does not ask
 * what the owner already decided. A field the owner decided in the app since (decided by anyone but
 * a seed) is kept: the seed never overwrites it, and still writes the entry's other fields. The
 * partners' changed decisions sort the open invoices and bank rows again (as job runs). Runs as the `owner-decisions-seed`
 * start-up job, so it is journalled and time-limited. The decisions are the owner's own, so the app
 * ships none: without OWNER_DECISIONS_FILE the job has nothing to do. A configured file that is
 * missing or malformed fails the job, which is alerted, and the next start tries again.
 */
@Component
class OwnerDecisionsSeed(
    private val decisions: PartnerDecisions,
    private val state: OwnerDecisionsSeedStateRepository,
    private val json: Json,
    private val audit: AuditLog,
    private val props: AppProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Null when no OWNER_DECISIONS_FILE is configured; else the number of decisions written. */
    fun applyConfigured(): Int? {
        val file = props.ownerDecisionsFile.trim().ifEmpty { return null }
        return apply(read(Path.of(file)))
    }

    fun read(file: Path): OwnerDecisions {
        check(Files.isRegularFile(file)) { "OWNER_DECISIONS_FILE $file is not a readable file" }
        return json.read(Files.readString(file), OwnerDecisions::class.java)
    }

    /** Returns the number of decisions written; zero when this version (or a later one) was loaded before. */
    fun apply(seed: OwnerDecisions): Int {
        val loaded = state.version() ?: 0
        if (seed.version <= loaded) return 0
        val actor = "$ACTOR_PREFIX${seed.version}"
        var written = 0
        val kept = mutableListOf<String>()
        for (entry in seed.suppliers.map { it.toSeeded() } + seed.bank.map { it.toSeeded() }) {
            val outcome = decisions.seed(entry, actor) { it.startsWith(ACTOR_PREFIX) }
            if (outcome.written > 0) written++
            kept += outcome.kept
        }
        state.setVersion(seed.version)
        audit.record(
            actor,
            AuditAction.OWNER_DECISIONS_SEED,
            "seed",
            null,
            mapOf(
                "version" to seed.version,
                "source" to seed.source,
                "written" to written,
                "keptOwnerDecisions" to kept,
            ),
        )
        log.info("Owner decisions seed v{}: {} entries written, {} fields kept as the owner set them", seed.version, written, kept.size)
        return written
    }

    companion object {
        const val JOB = "owner-decisions-seed"
        const val ACTOR_PREFIX = Actor.OWNER_DECISIONS_PREFIX
    }
}

@Configuration
class SeedJobs {
    @Bean
    fun ownerDecisionsSeedJob(seed: OwnerDecisionsSeed) =
        StartupJob(OwnerDecisionsSeed.JOB, Duration.ofMinutes(1)) {
            seed.applyConfigured()?.let { JobOutcome.Done(Catalog.text("job.result.ownerDecisionsSeed", "count" to it)) } ?: JobOutcome.Idle
        }
}
