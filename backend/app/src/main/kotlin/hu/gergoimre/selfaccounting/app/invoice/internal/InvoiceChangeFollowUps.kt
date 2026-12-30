package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.invoice.api.FilingImpact
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceImpactAssessor
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import org.springframework.stereotype.Component

/**
 * What follows the owner's change of an invoice: the returns it affects are recomputed at once (the
 * impact is the answer's), and a storno chain it is in is reviewed again ([StornoReviews]).
 */
@Component
class InvoiceChangeFollowUps(
    private val repo: Invoices,
    private val assessor: InvoiceImpactAssessor,
    private val stornoReviews: StornoReviews,
) {
    fun afterChange(
        id: InvoiceId,
        actor: String,
    ): List<FilingImpact> {
        val impact = assessor.recompute(id, actor)
        stornoReviews.touched(repo.existing(id))
        return impact
    }
}
