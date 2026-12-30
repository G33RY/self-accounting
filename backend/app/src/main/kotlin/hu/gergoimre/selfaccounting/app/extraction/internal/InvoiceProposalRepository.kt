package hu.gergoimre.selfaccounting.app.extraction.internal

import hu.gergoimre.selfaccounting.app.extraction.api.ExtractedInvoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceProposalId
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.records.InvoiceProposalRecord
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.INVOICE_PROPOSAL
import org.jooq.DSLContext
import org.jooq.JSONB
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.OffsetDateTime

/** A stored re-extraction proposal: the reading as received and the invoice field values it gives. */
data class StoredProposal(
    val id: InvoiceProposalId,
    val hint: String?,
    /** The reading's JSON as stored. */
    val extraction: String,
    val values: Map<String, String?>,
    val acceptedAt: OffsetDateTime?,
    val createdAt: OffsetDateTime,
)

/** The `invoice_proposal` rows. */
@Repository
class InvoiceProposalRepository(
    private val dsl: DSLContext,
    private val json: Json,
    private val clock: Clock,
) {
    fun insert(
        invoiceId: InvoiceId,
        hint: String?,
        reading: ExtractedInvoice,
        values: Map<String, String?>,
    ): InvoiceProposalId {
        val now = clock.instant().utc()
        val id =
            dsl
                .insertInto(INVOICE_PROPOSAL)
                .set(INVOICE_PROPOSAL.ID, Ids.newId(clock))
                .set(INVOICE_PROPOSAL.INVOICE_ID, invoiceId.value)
                .set(INVOICE_PROPOSAL.HINT, hint)
                .set(INVOICE_PROPOSAL.EXTRACTION, JSONB.valueOf(json.write(reading)))
                .set(INVOICE_PROPOSAL.VALUES, JSONB.valueOf(json.write(values)))
                .set(INVOICE_PROPOSAL.CREATED_AT, now)
                .set(INVOICE_PROPOSAL.UPDATED_AT, now)
                .returning(INVOICE_PROPOSAL.ID)
                .fetchOne(INVOICE_PROPOSAL.ID)
        return InvoiceProposalId(checkNotNull(id) { "invoice_proposal insert returned no id" })
    }

    fun find(
        invoiceId: InvoiceId,
        proposalId: InvoiceProposalId,
    ): StoredProposal? =
        dsl
            .selectFrom(INVOICE_PROPOSAL)
            .where(INVOICE_PROPOSAL.ID.eq(proposalId.value).and(INVOICE_PROPOSAL.INVOICE_ID.eq(invoiceId.value)))
            .fetchOne(::map)

    /** Of [invoiceIds], those with a proposal read with [hint]. */
    fun invoicesWithHint(
        invoiceIds: Collection<InvoiceId>,
        hint: String,
    ): Set<InvoiceId> =
        if (invoiceIds.isEmpty()) {
            emptySet()
        } else {
            dsl
                .selectDistinct(INVOICE_PROPOSAL.INVOICE_ID)
                .from(INVOICE_PROPOSAL)
                .where(INVOICE_PROPOSAL.INVOICE_ID.`in`(invoiceIds.map { it.value }).and(INVOICE_PROPOSAL.HINT.eq(hint)))
                .fetch { InvoiceId(checkNotNull(it.value1()) { "invoice_proposal.invoice_id is null" }) }
                .toSet()
        }

    fun markAccepted(
        proposalId: InvoiceProposalId,
        actor: String,
    ) {
        val now = clock.instant().utc()
        dsl
            .update(INVOICE_PROPOSAL)
            .set(INVOICE_PROPOSAL.ACCEPTED_AT, now)
            .set(INVOICE_PROPOSAL.ACCEPTED_BY, actor)
            .set(INVOICE_PROPOSAL.UPDATED_AT, now)
            .where(INVOICE_PROPOSAL.ID.eq(proposalId.value))
            .execute()
    }

    // The JDBC reads returned these timestamps in UTC; kept so whatever offset jOOQ parses.
    private fun map(r: InvoiceProposalRecord) =
        StoredProposal(
            id = InvoiceProposalId(r.id),
            hint = r.hint,
            extraction = r.extraction.data(),
            values = json.read(r.values.data()),
            acceptedAt = r.acceptedAt?.toInstant()?.utc(),
            createdAt = r.createdAt.toInstant().utc(),
        )
}
