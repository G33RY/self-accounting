package hu.gergoimre.selfaccounting.app.filing.internal.shadow

import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.inUtc
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.records.FilingAccountantFiguresRecord
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.FILING_ACCOUNTANT_FIGURES
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.JSONB
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.time.Clock
import java.time.LocalDate

/** What the accountant filed, one row per return (`filing_accountant_figures`). */
@Repository
class AccountantFiguresRepository(
    private val dsl: DSLContext,
    private val json: Json,
    private val clock: Clock,
) {
    fun find(
        kind: FilingKind,
        periodStart: LocalDate,
    ): AccountantFigures? =
        dsl
            .selectFrom(FILING_ACCOUNTANT_FIGURES)
            .where(FILING_ACCOUNTANT_FIGURES.KIND.eq(kind.name).and(FILING_ACCOUNTANT_FIGURES.PERIOD_START.eq(periodStart)))
            .fetchOne(::map)

    fun all(): List<AccountantFigures> =
        dsl
            .selectFrom(FILING_ACCOUNTANT_FIGURES)
            .orderBy(FILING_ACCOUNTANT_FIGURES.PERIOD_START, FILING_ACCOUNTANT_FIGURES.KIND)
            .fetch(::map)

    /**
     * Stores [f] (its [AccountantFigures.version] is ignored) and raises the version. With
     * [expectedVersion] (a conditional write; [AccountantFigures.NONE_RECORDED] when nothing is yet),
     * only while the row is still at it: false when another write got there first.
     */
    fun save(
        f: AccountantFigures,
        expectedVersion: Int? = null,
    ): Boolean {
        val t = FILING_ACCOUNTANT_FIGURES
        val now = clock.instant().utc()
        val content: Map<Field<*>, Any?> =
            mapOf(
                t.PERIOD_END to f.periodEnd,
                t.FIGURES to JSONB.valueOf(json.write(f.figures.mapValues { it.value.toPlainString() })),
                t.VERIFICATION to f.verification.name,
                t.DOCUMENT_ID to f.documentId?.value,
                t.SUBMISSION_REF to f.submissionRef,
                t.READING to f.reading?.let { JSONB.valueOf(json.write(it)) },
                t.RECORDED_BY to f.recordedBy,
                t.RECORDED_AT to f.recordedAt.toInstant().utc(),
                t.UPDATED_AT to now,
            )
        val insert =
            dsl
                .insertInto(t)
                .set(content)
                .set(t.ID, Ids.of("filing-accountant-figures", "${f.kind}/${f.periodStart}"))
                .set(t.KIND, f.kind.name)
                .set(t.PERIOD_START, f.periodStart)
                .set(t.CREATED_AT, now)
                .set(t.VERSION, 1)
        val forPeriod = t.KIND.eq(f.kind.name).and(t.PERIOD_START.eq(f.periodStart))
        val written =
            when (expectedVersion) {
                null -> {
                    insert
                        .onConflict(t.KIND, t.PERIOD_START)
                        .doUpdate()
                        .set(content.keys.associateWith { DSL.excluded(it) })
                        .set(t.VERSION, t.VERSION.plus(1))
                        .execute()
                }

                // Without a conflict target, a first write that lost the race to another does nothing, on any unique key.
                AccountantFigures.NONE_RECORDED -> {
                    insert.onConflictDoNothing().execute()
                }

                else -> {
                    dsl
                        .update(t)
                        .set(content)
                        .set(t.VERSION, t.VERSION.plus(1))
                        .where(forPeriod.and(t.VERSION.eq(expectedVersion)))
                        .execute()
                }
            }
        return written == 1
    }

    private fun map(r: FilingAccountantFiguresRecord): AccountantFigures {
        val kind = FilingKind.valueOf(checkNotNull(r.kind) { "kind is null" })
        return AccountantFigures(
            kind = kind,
            periodStart = checkNotNull(r.periodStart) { "period_start is null" },
            periodEnd = checkNotNull(r.periodEnd) { "period_end is null" },
            figures =
                json
                    .read<Map<String, String>>(checkNotNull(r.figures) { "figures is null" }.data())
                    .mapValues { BigDecimal(it.value) },
            unit = ReturnFigures.unit(kind),
            verification = FiguresVerification.valueOf(checkNotNull(r.verification) { "verification is null" }),
            documentId = r.documentId?.let(::DocumentId),
            submissionRef = r.submissionRef,
            reading = r.reading?.let { json.read(it.data(), ReturnReading::class.java) },
            recordedBy = checkNotNull(r.recordedBy) { "recorded_by is null" },
            recordedAt = checkNotNull(r.recordedAt) { "recorded_at is null" }.inUtc(),
            version = checkNotNull(r.version) { "version is null" },
        )
    }
}
