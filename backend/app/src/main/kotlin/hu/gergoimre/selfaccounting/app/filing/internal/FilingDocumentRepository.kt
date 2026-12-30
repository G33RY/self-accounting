package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.document.api.DocumentOfFiling
import hu.gergoimre.selfaccounting.app.document.api.FilingDocumentRole
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.EAFA_SUBMISSION
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.FILING
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.FILING_ACCOUNTANT_FIGURES
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import java.util.UUID

/** Where the filing tables point to a document: a return's receipt, the accountant's return, eÁFA's sent XML and receipt. */
@Repository
class FilingDocumentRepository(
    private val dsl: DSLContext,
) {
    /** The filing whose by-hand receipt each of [documents] is. */
    fun handReceipts(documents: Collection<DocumentId>): Map<DocumentId, DocumentOfFiling> =
        dsl
            .select(FILING.RECEIPT_DOCUMENT_ID, FILING.ID)
            .from(FILING)
            .where(FILING.RECEIPT_DOCUMENT_ID.`in`(documents.map { it.value }))
            .fetch { r -> link(r.value1(), r.value2(), FilingDocumentRole.HAND_FILING_RECEIPT) }
            .toMap()

    /** For the accountant's return, the newest version of its period: the one its page compares with. */
    fun accountantReturns(documents: Collection<DocumentId>): Map<DocumentId, DocumentOfFiling> {
        val figures = FILING_ACCOUNTANT_FIGURES
        val other = FILING.`as`("other")
        val newest =
            FILING.VERSION.eq(
                DSL
                    .select(
                        DSL.max(other.VERSION),
                    ).from(other)
                    .where(other.KIND.eq(FILING.KIND).and(other.PERIOD_START.eq(FILING.PERIOD_START))),
            )
        return dsl
            .select(figures.DOCUMENT_ID, FILING.ID)
            .from(figures)
            .join(FILING)
            .on(FILING.KIND.eq(figures.KIND).and(FILING.PERIOD_START.eq(figures.PERIOD_START)))
            .where(figures.DOCUMENT_ID.`in`(documents.map { it.value }).and(newest))
            .fetch { r -> link(r.value1(), r.value2(), FilingDocumentRole.ACCOUNTANT_RETURN) }
            .toMap()
    }

    /** The XML the app sent to NAV and NAV's BEVFELD receipt, by their eÁFA row's filing. */
    fun navDocuments(documents: Collection<DocumentId>): Map<DocumentId, DocumentOfFiling> {
        val ids = documents.map { it.value }
        return dsl
            .select(EAFA_SUBMISSION.XML_DOCUMENT_ID, EAFA_SUBMISSION.BEVFELD_DOCUMENT_ID, EAFA_SUBMISSION.FILING_ID)
            .from(EAFA_SUBMISSION)
            .where(EAFA_SUBMISSION.XML_DOCUMENT_ID.`in`(ids).or(EAFA_SUBMISSION.BEVFELD_DOCUMENT_ID.`in`(ids)))
            .fetch { r ->
                listOfNotNull(
                    r.value1()?.let { link(it, r.value3(), FilingDocumentRole.SENT_TO_NAV) },
                    r.value2()?.let { link(it, r.value3(), FilingDocumentRole.NAV_RECEIPT) },
                )
            }.flatten()
            .toMap()
    }

    private fun link(
        document: UUID?,
        filing: UUID?,
        role: FilingDocumentRole,
    ): Pair<DocumentId, DocumentOfFiling> =
        DocumentId(checkNotNull(document) { "document id is null" }) to DocumentOfFiling(checkNotNull(filing) { "filing id is null" }, role)
}
