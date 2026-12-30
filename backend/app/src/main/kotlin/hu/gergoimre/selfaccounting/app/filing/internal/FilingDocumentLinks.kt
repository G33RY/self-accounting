package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.document.api.DocumentOfFiling
import hu.gergoimre.selfaccounting.app.document.api.FilingsOfDocuments
import org.springframework.stereotype.Component

/** The return each tax document belongs to, and which of its documents it is. */
@Component
class FilingDocumentLinks(
    private val links: FilingDocumentRepository,
) : FilingsOfDocuments {
    override fun filingsOf(documents: Collection<DocumentId>): Map<DocumentId, DocumentOfFiling> {
        if (documents.isEmpty()) return emptyMap()
        val wanted = documents.toSet()
        // NAV's receipt for a VAT return filed through eÁFA is also the filing's receipt: NAV's role wins, nobody filed it by hand.
        return (links.handReceipts(documents) + links.accountantReturns(documents) + links.navDocuments(documents)).filterKeys {
            it in
                wanted
        }
    }
}
