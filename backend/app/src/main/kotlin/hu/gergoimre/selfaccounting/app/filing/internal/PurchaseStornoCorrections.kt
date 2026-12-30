package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceChain
import hu.gergoimre.selfaccounting.app.invoice.api.StornoCorrectionView
import hu.gergoimre.selfaccounting.app.invoice.api.StornoCorrections
import hu.gergoimre.selfaccounting.app.invoice.api.StornoPlacement
import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import org.springframework.stereotype.Component

/** [StornoCorrections] through [PurchaseStornoVat], in the VAT period [FilingCalculator] forms for the correction day. */
@Component
class PurchaseStornoCorrections(
    private val stornoVat: PurchaseStornoVat,
    private val inputs: FilingInputs,
    private val calculator: FilingCalculator,
    private val profiles: ProfileService,
) : StornoCorrections {
    override fun of(
        storno: Invoice,
        chain: InvoiceChain,
    ): StornoCorrectionView? {
        val day = stornoVat.correctionDay(storno, chain) ?: return null
        val profile = profiles.current()?.profile ?: return null
        val period = calculator.vatPeriodOf(profile, day.date) ?: return null
        val placed = stornoVat.place(storno, chain, day.date, period.start, period.end, inputs::original)
        val placement =
            when {
                chain.base == null || day.issues.any { it.blocking } -> StornoPlacement.BLOCKED
                placed is StornoVat.OwnLines -> StornoPlacement.ORIGINAL_PERIOD
                placed is StornoVat.Reversal && placed.issues.any { it.blocking } -> StornoPlacement.BLOCKED
                placed is StornoVat.Reversal && placed.lines.isEmpty() -> StornoPlacement.NOTHING_DEDUCTED
                else -> StornoPlacement.ADDED_BACK
            }
        return StornoCorrectionView(
            periodStart = period.start,
            periodEnd = period.end,
            placement = placement,
            row = if (placement == StornoPlacement.ADDED_BACK) day.rule?.value?.row else null,
            provisional = day.rule?.isProvisional ?: false,
        )
    }
}
