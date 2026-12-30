package hu.gergoimre.selfaccounting.app.filing.internal.eafa

import hu.gergoimre.platform.core.money.sum
import hu.gergoimre.selfaccounting.app.filing.api.A60LineSnapshot
import hu.gergoimre.selfaccounting.app.platform.i18n.issue
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.vat.A60Sheet
import hu.gergoimre.selfaccounting.core.vat.VatLine
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import hu.gergoimre.selfaccounting.nav.eafa.declaration.CorrectionReasons
import hu.gergoimre.selfaccounting.nav.eafa.declaration.ModificationReference
import hu.gergoimre.selfaccounting.nav.eafa.declaration.StatementCategory
import hu.gergoimre.selfaccounting.nav.eafa.declaration.StatementDocument
import hu.gergoimre.selfaccounting.nav.eafa.declaration.StatementHeader
import hu.gergoimre.selfaccounting.nav.eafa.declaration.StatementServiceLine
import java.math.BigDecimal

/**
 * The A60 recapitulative statement of an approved VAT return (spec 2.4, statementData): the base
 * statement from the approved partner lines, its correction against an earlier one, and the proof that
 * the invoices' EU lines add up to the approved partner lines.
 */
object EafaStatementBuilder {
    private const val CORRECTION = "CORRECTION"
    private val COMPANY_FIRST_DIGITS = setOf('1', '2', '3')
    private val TAX_ID_FIRST_DIGITS = setOf('4', '5', '6', '7', '9')

    /** Whether the A60 partner lines of [current] differ from [previous] as NAV sees them (thousand forints). */
    fun a60Changed(
        previous: List<A60LineSnapshot>,
        current: List<A60LineSnapshot>,
    ): Boolean = previous.map(::serviceLine).toSet() != current.map(::serviceLine).toSet()

    /**
     * The A60 correction of [base] against the [previous] A60's partner lines (spec p. 136): a changed
     * line is deleted and given anew, a dropped one deleted, a new one added. Null when nothing changed.
     */
    fun a60Correction(
        base: StatementDocument,
        previous: List<A60LineSnapshot>,
        reference: ModificationReference,
    ): StatementDocument? {
        val old = previous.map(::serviceLine)

        fun corrected(
            sheet: A60Sheet,
            now: List<StatementServiceLine>,
        ): List<StatementServiceLine> {
            val before = old.filter { it.first == sheet }.associate { it.second.key() to it.second }
            val after = now.associateBy { it.key() }
            return (before.keys + after.keys).distinct().flatMap { key ->
                val earlier = before[key]
                val current = after[key]
                when {
                    earlier != null && current != null && earlier.valueThousands == current.valueThousands -> {
                        emptyList()
                    }

                    earlier != null && current != null -> {
                        listOf(
                            earlier.copy(category = StatementCategory.DELETE, reasons = CorrectionReasons(amount = true)),
                            current.copy(category = StatementCategory.NEW),
                        )
                    }

                    earlier != null -> {
                        listOf(earlier.copy(category = StatementCategory.DELETE))
                    }

                    else -> {
                        listOf(checkNotNull(current).copy(category = StatementCategory.NEW))
                    }
                }
            }
        }
        val supplied = corrected(A60Sheet.SERVICES_SUPPLIED, base.servicesSupplied)
        val received = corrected(A60Sheet.SERVICES_RECEIVED, base.servicesReceived)
        if (supplied.isEmpty() && received.isEmpty()) return null
        return StatementDocument(base.header.copy(method = CORRECTION, reference = reference), supplied, received)
    }

    private fun StatementServiceLine.key() = countryCode + vatNumber

    /** The VAT lines' A60 partner lines, summed in forints, against the approved ones. */
    fun issues(
        lines: List<VatLine>,
        approved: List<A60LineSnapshot>,
    ): List<Issue> {
        val ours =
            lines
                .filter { it.treatment in EU_LINES }
                .mapNotNull { line ->
                    normalizedEuVatNumber(line.counterpartyEuVatNumber)?.let { Triple(sheet(line.treatment), it, line.netHuf) }
                }.groupBy({ it.first to it.second }, { it.third })
                .mapValues { it.value.sum(Forint.HUF).amount }
        val stored = approved.associate { (it.sheet to it.euVatNumber) to it.netHuf }
        return (ours.keys + stored.keys).distinct().mapNotNull { key ->
            val mine = ours[key] ?: BigDecimal.ZERO
            val theirs = stored[key] ?: BigDecimal.ZERO
            if (mine.compareTo(theirs) == 0) {
                null
            } else {
                issue(
                    "EAFA_A60_MISMATCH",
                    blocking = true,
                    "sheet" to key.first.code,
                    "vatNumber" to key.second,
                    "analytics" to mine,
                    "approved" to theirs,
                )
            }
        }
    }

    private fun sheet(treatment: VatTreatment) =
        when (treatment) {
            VatTreatment.EU_B2B_SERVICE_SALE -> A60Sheet.SERVICES_SUPPLIED
            VatTreatment.EU_GOODS_PURCHASE -> A60Sheet.GOODS_ACQUIRED
            else -> A60Sheet.SERVICES_RECEIVED
        }

    private fun serviceLine(line: A60LineSnapshot): Pair<A60Sheet, StatementServiceLine> {
        val number = line.euVatNumber.replace(" ", "").uppercase()
        return line.sheet to
            StatementServiceLine(
                countryCode = number.take(2),
                vatNumber = number.drop(2),
                valueThousands = thousands(Forint.of(line.netHuf)).longValueExact(),
            )
    }

    /** The base A60 of the approved partner lines; its version is set from NAV's when it is uploaded. */
    fun statement(
        approved: ApprovedReturn,
        header: VatHeaderPlan,
        filer: StatementFiler,
        issues: MutableList<Issue>,
    ): StatementDocument? {
        val vatNumber =
            filer.ownEuVatNumber
                .replace(" ", "")
                .uppercase()
                .removePrefix("HU")
        if (vatNumber.length != TORZSSZAM_DIGITS || !vatNumber.all(Char::isDigit)) {
            issues += issue("EAFA_A60_VAT_NUMBER_MISSING", blocking = true)
            return null
        }
        val company = filer.taxNumber.firstOrNull(Char::isDigit) in COMPANY_FIRST_DIGITS
        val taxId = filer.taxId.filter(Char::isDigit).takeIf { it.isNotEmpty() }
        // Spec 2.4, statementInfo: a filer whose number starts 4, 5, 6, 7 or 9 gives the adóazonosító jel, and
        // anyone but a company (1, 2, 3) the family and given name.
        if (vatNumber.first() in TAX_ID_FIRST_DIGITS && taxId == null) issues += issue("EAFA_A60_TAX_ID_MISSING", blocking = true)
        if (!company && (filer.surname.isNullOrBlank() || filer.firstName.isNullOrBlank())) {
            issues += issue("EAFA_A60_NAME_MISSING", blocking = true)
        }
        // The statement's goods-acquisition list (spec 2.4, IntraCommunityAcquisitionsOfGoodsList) is not built:
        // such an A60 is filed by hand with the guide.
        if (approved.vat.a60.any { it.sheet == A60Sheet.GOODS_ACQUIRED }) {
            issues += issue("EAFA_A60_GOODS_UNSUPPORTED", blocking = true)
            return null
        }
        val lines = approved.vat.a60.map(::serviceLine)
        return StatementDocument(
            StatementHeader(
                vatIdentificationNumber = vatNumber,
                method = "BASE",
                frequency = header.frequency,
                periodStart = approved.periodStart,
                periodEnd = approved.periodEnd,
                version = 1,
                taxIdentificationNumber = taxId.takeUnless { company },
                surname = filer.surname.takeUnless { company },
                firstName = filer.firstName.takeUnless { company },
            ),
            lines.filter { it.first == A60Sheet.SERVICES_SUPPLIED }.map { it.second },
            lines.filter { it.first == A60Sheet.SERVICES_RECEIVED }.map { it.second },
        )
    }
}
