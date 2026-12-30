package hu.gergoimre.selfaccounting.app.document.api

import java.util.UUID

/**
 * Which of its return's documents a FILING document is: the receipt of a return filed by hand, the
 * accountant's return, the XML the app sent to NAV, or NAV's receipt (BEVFELD) for it.
 */
enum class FilingDocumentRole { HAND_FILING_RECEIPT, ACCOUNTANT_RETURN, SENT_TO_NAV, NAV_RECEIPT }

/** The tax return a document belongs to (the filing module's id) and which of its documents it is. */
data class DocumentOfFiling(
    val filingId: UUID,
    val role: FilingDocumentRole,
)

/** The filing module's answer to "which tax return is this document of". */
interface FilingsOfDocuments {
    fun filingsOf(documents: Collection<DocumentId>): Map<DocumentId, DocumentOfFiling>
}
