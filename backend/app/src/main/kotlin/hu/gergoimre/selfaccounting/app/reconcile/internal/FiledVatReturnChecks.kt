package hu.gergoimre.selfaccounting.app.reconcile.internal

import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.api.Filings
import hu.gergoimre.selfaccounting.app.filing.api.VatResultSnapshot
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.reconcile.CheckResult
import hu.gergoimre.selfaccounting.core.reconcile.Reconciliation
import hu.gergoimre.selfaccounting.core.time.DateRange
import hu.gergoimre.selfaccounting.core.vat.VatEngine
import org.springframework.stereotype.Component
import java.time.LocalDate

/** Each submitted VAT return of the year so far against the NAV invoices of its period, and its A60 against its rows. */
@Component
class FiledVatReturnChecks(
    private val inputs: FilingInputs,
    private val filings: Filings,
    private val json: Json,
    private val vatEngine: VatEngine,
) {
    fun checks(
        profile: TaxpayerProfile,
        from: LocalDate,
        asOf: LocalDate,
        navInvoiceIds: Set<String>,
    ): List<CheckResult> =
        filings
            .list(FilingKind.VAT_RETURN, includeSuperseded = false)
            .filter { it.state in SUBMITTED && !it.periodEnd.isAfter(asOf) && !it.periodEnd.isBefore(from) }
            .flatMap { checks(profile, it, navInvoiceIds) }

    private fun checks(
        profile: TaxpayerProfile,
        filing: Filing,
        navInvoiceIds: Set<String>,
    ): List<CheckResult> {
        val filed = json.mapper.convertValue(filing.result["vat"], VatResultSnapshot::class.java).toEngine()
        val navLines =
            inputs
                .vatLines(filing.periodStart, filing.periodEnd)
                .lines
                .filter { it.id.substringBefore('/') in navInvoiceIds }
        return listOf(
            Reconciliation.vatReturnMatchesNavInvoices(
                vatEngine,
                profile,
                DateRange(filing.periodStart, filing.periodEnd),
                filed.rows,
                navLines,
            ),
            Reconciliation.a60MatchesRows(filed),
        ).map { it.copy(id = "${it.id}:${filing.periodStart}") }
    }

    private companion object {
        val SUBMITTED = setOf(FilingState.SUBMITTED, FilingState.ACCEPTED)
    }
}
