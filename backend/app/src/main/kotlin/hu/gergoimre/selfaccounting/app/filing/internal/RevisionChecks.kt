package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.filing.api.ComputedFiling
import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.QuarterSnapshot
import hu.gergoimre.selfaccounting.app.filing.api.VatResultSnapshot
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.revision.SelfRevision
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import tools.jackson.core.JacksonException

/** What core's [SelfRevision] says about a submitted period and its recomputation. */
data class RevisionCheck(
    val needed: Boolean,
    val summary: Text,
    val issues: List<Issue>,
)

/**
 * Core's row-by-row comparison of a submitted result with its recomputation; null when it does not
 * apply (HIPA, a result stored in another shape), and the result hashes decide instead.
 */
@Component
class RevisionChecks(
    private val json: Json,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun check(
        submitted: Filing,
        c: ComputedFiling,
    ): RevisionCheck? =
        try {
            when (submitted.kind) {
                FilingKind.VAT_RETURN -> vat(submitted, c)
                FilingKind.CONTRIBUTIONS_2658 -> quarter(submitted, c)
                FilingKind.HIPA -> null
            }
        } catch (e: JacksonException) {
            // A stored result that no longer reads as the engine's type (an older shape) falls back to the hash comparison.
            log.warn("Filing {} result could not be compared row by row: {}", submitted.id, e.message)
            null
        }

    private fun vat(
        submitted: Filing,
        c: ComputedFiling,
    ): RevisionCheck {
        val filed = json.mapper.convertValue(submitted.result["vat"], VatResultSnapshot::class.java).toEngine()
        val diff = SelfRevision.diffVat(filed, (c.result["vat"] as VatResultSnapshot).toEngine())
        return RevisionCheck(
            diff.needsSelfRevision,
            Catalog.text(
                "revision.vat.summary",
                // The message, like the return, states thousand forints.
                "deltaPayable" to diff.deltaPayable.amountInUnitsOf(Forint.THOUSAND),
                "deltaCarryForward" to diff.deltaCarryForward.amountInUnitsOf(Forint.THOUSAND),
            ),
            diff.issues,
        )
    }

    private fun quarter(
        submitted: Filing,
        c: ComputedFiling,
    ): RevisionCheck? {
        val filed = submitted.result["quarter"]?.let { json.mapper.convertValue(it, QuarterSnapshot::class.java).toEngine() }
        val recomputed = (c.result["quarter"] as QuarterSnapshot?)?.toEngine()
        if (filed == null || recomputed == null) return null
        val diff = SelfRevision.diffQuarter(filed, recomputed)
        return RevisionCheck(
            diff.needsSelfRevision,
            Catalog.text(
                "revision.quarter.summary",
                "deltaPersonalIncomeTax" to diff.deltaPersonalIncomeTax,
                "deltaSocialSecurity" to diff.deltaSocialSecurity,
                "deltaSocialContributionTax" to diff.deltaSocialContributionTax,
            ),
            diff.issues,
        )
    }
}
