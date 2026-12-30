package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.filing.api.ComputedFiling
import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.inUtc
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.records.FilingRecord
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.FILING
import hu.gergoimre.selfaccounting.app.profile.api.SubmittedPeriod
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.forintAmount
import org.jooq.DSLContext
import org.jooq.JSONB
import org.jooq.UpdateSetMoreStep
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

/** The `filing` rows: every version of every period, with its stored result JSON. */
@Repository
class FilingRepository(
    private val dsl: DSLContext,
    private val json: Json,
    private val clock: Clock,
) {
    fun insert(
        c: ComputedFiling,
        version: Int,
        state: FilingState,
        revises: FilingId?,
    ): Filing {
        val id = Ids.newId(clock)
        val now = clock.instant().utc()
        val row =
            dsl
                .insertInto(FILING)
                .set(FILING.ID, id)
                .set(FILING.KIND, c.kind.name)
                .set(FILING.PERIOD_START, c.periodStart)
                .set(FILING.PERIOD_END, c.periodEnd)
                .set(FILING.VERSION, version)
                .set(FILING.STATE, state.name)
                .set(FILING.REQUIRED, c.required)
                .set(FILING.RESULT, jsonb(c.result))
                .set(FILING.INPUTS_HASH, c.inputsHash)
                .set(FILING.RESULT_HASH, c.resultHash)
                .set(FILING.ISSUES, jsonb(c.issues))
                .set(FILING.PROVISIONAL_INPUTS, jsonb(c.provisionalInputs))
                .set(FILING.DEADLINE, c.deadline)
                .set(FILING.PAYABLE_HUF, c.payableHuf)
                .set(FILING.PAYMENTS, jsonb(c.payments))
                .set(FILING.REVISES_FILING_ID, revises?.value)
                .set(FILING.INPUT_INVOICE_IDS, jsonb(c.inputInvoiceIds.map { it.value }))
                .set(FILING.CREATED_AT, now)
                .set(FILING.UPDATED_AT, now)
                .returning()
                .fetchOne() ?: error("filing $id was not inserted")
        return map(row)
    }

    fun get(id: FilingId): Filing? = dsl.selectFrom(FILING).where(FILING.ID.eq(id.value)).fetchOne(::map)

    fun findAll(ids: Collection<FilingId>): List<Filing> = dsl.selectFrom(FILING).where(FILING.ID.`in`(ids.map { it.value })).fetch(::map)

    /** Every version of a period, newest first. */
    fun versions(
        kind: FilingKind,
        periodStart: LocalDate,
    ): List<Filing> =
        dsl
            .selectFrom(FILING)
            .where(FILING.KIND.eq(kind.name).and(FILING.PERIOD_START.eq(periodStart)))
            .orderBy(FILING.VERSION.desc())
            .fetch(::map)

    /** The newest version of each period (superseded ones only on request). */
    fun list(
        kind: FilingKind?,
        includeSuperseded: Boolean,
    ): List<Filing> {
        val other = FILING.`as`("g")
        val newest =
            FILING.VERSION.eq(
                DSL
                    .select(DSL.max(other.VERSION))
                    .from(other)
                    .where(other.KIND.eq(FILING.KIND).and(other.PERIOD_START.eq(FILING.PERIOD_START))),
            )
        return dsl
            .selectFrom(FILING)
            .where(if (kind == null) DSL.noCondition() else FILING.KIND.eq(kind.name))
            .and(if (includeSuperseded) DSL.noCondition() else newest)
            .orderBy(FILING.PERIOD_START.desc(), FILING.KIND, FILING.VERSION.desc())
            .fetch(::map)
    }

    /** Filings submitted or accepted whose period ends on or after [from], by period start. */
    fun submittedPeriodsEndingFrom(from: LocalDate): List<SubmittedPeriod> =
        dsl
            .select(FILING.KIND, FILING.PERIOD_START, FILING.PERIOD_END)
            .from(FILING)
            .where(FILING.STATE.`in`(FilingState.SUBMITTED.name, FilingState.ACCEPTED.name).and(FILING.PERIOD_END.ge(from)))
            .orderBy(FILING.PERIOD_START)
            .fetch { r ->
                SubmittedPeriod(
                    checkNotNull(r.value1()) { "kind is null" },
                    checkNotNull(r.value2()) { "period_start is null" },
                    checkNotNull(r.value3()) { "period_end is null" },
                )
            }

    fun setState(
        id: FilingId,
        state: FilingState,
    ) {
        update()
            .set(FILING.STATE, state.name)
            .where(FILING.ID.eq(id.value))
            .execute()
    }

    /**
     * Moves [id] from one of [from] to [to] atomically; false when the state changed meanwhile, or,
     * with [expectedRowVersion] (a conditional write), when the row is no longer at that version.
     */
    fun transition(
        id: FilingId,
        from: Set<FilingState>,
        to: FilingState,
        expectedRowVersion: Int? = null,
    ): Boolean = transition(id, from, to, expectedRowVersion) { _, update -> update }

    /** [transition] to APPROVED, recording how and by whom. */
    fun approve(
        id: FilingId,
        from: Set<FilingState>,
        via: String,
        actor: String,
        expectedRowVersion: Int? = null,
    ): Boolean =
        transition(id, from, FilingState.APPROVED, expectedRowVersion) { now, update ->
            update
                .set(FILING.APPROVED_AT, now)
                .set(FILING.APPROVED_VIA, via)
                .set(FILING.APPROVED_BY, actor)
        }

    /** [transition] to SUBMITTED, recording NAV's érkeztetési szám and the receipt. */
    fun submit(
        id: FilingId,
        from: Set<FilingState>,
        submissionRef: String,
        receipt: DocumentId?,
        expectedRowVersion: Int? = null,
    ): Boolean =
        transition(id, from, FilingState.SUBMITTED, expectedRowVersion) { now, update ->
            update
                .set(FILING.SUBMITTED_AT, now)
                .set(FILING.SUBMISSION_REF, submissionRef)
                .set(FILING.RECEIPT_DOCUMENT_ID, receipt?.value)
        }

    /** The receipt of a submitted return that arrived after it was recorded submitted. */
    fun attachReceipt(
        id: FilingId,
        receipt: DocumentId,
    ) {
        update()
            .set(FILING.RECEIPT_DOCUMENT_ID, receipt.value)
            .where(FILING.ID.eq(id.value).and(FILING.RECEIPT_DOCUMENT_ID.isNull))
            .execute()
    }

    /** False only for a conditional write ([expectedRowVersion]) that found the row at another version. */
    fun markPaid(
        id: FilingId,
        amount: Money,
        paidAt: Instant,
        expectedRowVersion: Int? = null,
    ): Boolean =
        update()
            .set(FILING.PAID_AT, paidAt.utc())
            .set(FILING.PAID_AMOUNT, amount.forintAmount())
            .where(FILING.ID.eq(id.value).and(atRowVersion(expectedRowVersion)))
            .execute() == 1

    /**
     * The bank's payment of a return nobody marked paid yet; false when someone did meanwhile (the
     * owner by hand), whose amount and day stand.
     */
    fun markPaidIfUnpaid(
        id: FilingId,
        amount: Money,
        paidAt: Instant,
    ): Boolean =
        update()
            .set(FILING.PAID_AT, paidAt.utc())
            .set(FILING.PAID_AMOUNT, amount.forintAmount())
            .where(FILING.ID.eq(id.value).and(FILING.PAID_AT.isNull))
            .execute() == 1

    private fun transition(
        id: FilingId,
        from: Set<FilingState>,
        to: FilingState,
        expectedRowVersion: Int?,
        extra: (OffsetDateTime, UpdateSetMoreStep<FilingRecord>) -> UpdateSetMoreStep<FilingRecord>,
    ): Boolean {
        val update = update().set(FILING.STATE, to.name)
        return extra(clock.instant().utc(), update)
            .where(
                FILING.ID
                    .eq(id.value)
                    .and(FILING.STATE.`in`(from.map { it.name }))
                    .and(atRowVersion(expectedRowVersion)),
            ).execute() == 1
    }

    /** Every update of a filing row starts here: it moves the ETag on (D6), so a page that read the row before is stale. */
    private fun update(): UpdateSetMoreStep<FilingRecord> =
        dsl
            .update(FILING)
            .set(FILING.UPDATED_AT, clock.instant().utc())
            .set(FILING.ROW_VERSION, FILING.ROW_VERSION.plus(1))

    private fun atRowVersion(expected: Int?) = if (expected == null) DSL.noCondition() else FILING.ROW_VERSION.eq(expected)

    private fun jsonb(value: Any?): JSONB = JSONB.valueOf(json.write(value))

    private fun map(r: FilingRecord) =
        Filing(
            id = FilingId(checkNotNull(r.id) { "id is null" }),
            kind = FilingKind.valueOf(checkNotNull(r.kind) { "kind is null" }),
            periodStart = checkNotNull(r.periodStart) { "period_start is null" },
            periodEnd = checkNotNull(r.periodEnd) { "period_end is null" },
            version = checkNotNull(r.version) { "version is null" },
            state = FilingState.valueOf(checkNotNull(r.state) { "state is null" }),
            required = checkNotNull(r.required) { "required is null" },
            result = json.read(checkNotNull(r.result) { "result is null" }.data()),
            inputsHash = checkNotNull(r.inputsHash) { "inputs_hash is null" },
            resultHash = checkNotNull(r.resultHash) { "result_hash is null" },
            issues = json.read(checkNotNull(r.issues) { "issues is null" }.data()),
            provisionalInputs = json.read(checkNotNull(r.provisionalInputs) { "provisional_inputs is null" }.data()),
            deadline = r.deadline,
            payableHuf = r.payableHuf?.let(Forint::of),
            payments = json.read(checkNotNull(r.payments) { "payments is null" }.data()),
            revisesFilingId = r.revisesFilingId?.let(::FilingId),
            approvedAt = r.approvedAt?.inUtc(),
            approvedVia = r.approvedVia,
            approvedBy = r.approvedBy,
            submittedAt = r.submittedAt?.inUtc(),
            submissionRef = r.submissionRef,
            receiptDocumentId = r.receiptDocumentId?.let(::DocumentId),
            paidAt = r.paidAt?.inUtc(),
            paidHuf = r.paidAmount?.let(Forint::of),
            inputInvoiceIds =
                json.read<List<UUID>>(checkNotNull(r.inputInvoiceIds) { "input_invoice_ids is null" }.data()).map(::InvoiceId),
            createdAt = checkNotNull(r.createdAt) { "created_at is null" }.inUtc(),
            updatedAt = checkNotNull(r.updatedAt) { "updated_at is null" }.inUtc(),
            rowVersion = checkNotNull(r.rowVersion) { "row_version is null" },
        )
}
