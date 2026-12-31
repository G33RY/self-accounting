package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionService
import hu.gergoimre.selfaccounting.app.filing.api.HipaAdvances
import hu.gergoimre.selfaccounting.app.platform.common.lastDayOf
import hu.gergoimre.selfaccounting.app.platform.i18n.issue
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.classify.BankCategory
import hu.gergoimre.selfaccounting.core.classify.TaxType
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import org.springframework.stereotype.Component
import java.math.BigDecimal

/** The HIPA advance a year's HIPA return deducts: the owner's record, or the bank's HIPA payments as a hint. */
@Component
class HipaAdvancePaid(
    private val hipaAdvances: HipaAdvances,
    private val bank: BankTransactionService,
) {
    /**
     * The HIPA advance paid for [year] as the owner recorded it; none in the first year. Unrecorded
     * otherwise, it blocks the return with the bank's HIPA payments of the year as a hint.
     */
    fun of(
        profile: TaxpayerProfile,
        year: Int,
        issues: MutableList<Issue>,
    ): BigDecimal {
        val recorded = hipaAdvances.paid(year)
        if (recorded != null) return recorded
        if (profile.businessStart.year == year) return BigDecimal.ZERO
        val fromBank =
            bank
                .bookedUntil(lastDayOf(year))
                .filter { it.bookedAt.year == year && it.category == BankCategory.TAX_PAYMENT && it.taxType == TaxType.HIPA }
        issues +=
            if (fromBank.isEmpty()) {
                issue("HIPA_ADVANCE_PAID_UNKNOWN", blocking = true, "year" to year, variant = "noBankPayments")
            } else {
                val payments =
                    fromBank.joinToString {
                        "${it.bookedAt.toLocalDate()} ${it.amount.amount.negate().toPlainString()} ${it.amount.currency.code}"
                    }
                issue("HIPA_ADVANCE_PAID_UNKNOWN", blocking = true, "year" to year, "payments" to payments, variant = "bankPayments")
            }
        return BigDecimal.ZERO
    }
}
