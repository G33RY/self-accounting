package hu.gergoimre.selfaccounting.app.document.api

import java.util.UUID

/** The invoice module's answer to "which invoice was made from this document" (the first by id when several were). */
interface InvoicesFromDocuments {
    fun invoiceIdsOf(documents: Collection<DocumentId>): Map<DocumentId, UUID>
}
