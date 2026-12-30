package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionId
import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.app.filing.api.FilingPaymentMatch
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.records.FilingPaymentMatchRecord
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.FILING_PAYMENT_MATCH
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.classify.TaxType
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.forintAmount
import org.jooq.DSLContext
import org.jooq.JSONB
import org.springframework.stereotype.Repository
import java.time.Clock

/** The bank debits matched to the payment lines of filings (`filing_payment_match`). */
@Repository
class FilingPaymentMatchRepository(
    private val dsl: DSLContext,
    private val json: Json,
    private val clock: Clock,
) {
    fun ofFiling(filingId: FilingId): List<FilingPaymentMatch> =
        dsl
            .selectFrom(FILING_PAYMENT_MATCH)
            .where(FILING_PAYMENT_MATCH.FILING_ID.eq(filingId.value))
            .orderBy(FILING_PAYMENT_MATCH.ID)
            .fetch(::map)

    /** The (filing, tax type) payment lines that already have a debit. */
    fun matchedLines(): Set<Pair<FilingId, TaxType>> =
        dsl
            .select(FILING_PAYMENT_MATCH.FILING_ID, FILING_PAYMENT_MATCH.TAX_TYPE)
            .from(FILING_PAYMENT_MATCH)
            .fetch { (filingId, taxType) ->
                FilingId(checkNotNull(filingId) { "filing_id is null" }) to TaxType.valueOf(checkNotNull(taxType) { "tax_type is null" })
            }.toSet()

    /** The debits already matched to a filing. */
    fun usedDebits(): Set<BankTransactionId> =
        dsl
            .select(FILING_PAYMENT_MATCH.BANK_TRANSACTION_ID)
            .from(FILING_PAYMENT_MATCH)
            .fetch { BankTransactionId(checkNotNull(it.value1()) { "bank_transaction_id is null" }) }
            .toSet()

    fun insert(match: FilingPaymentMatch) {
        val now = clock.instant().utc()
        dsl
            .insertInto(FILING_PAYMENT_MATCH)
            .set(FILING_PAYMENT_MATCH.ID, Ids.newId(clock))
            .set(FILING_PAYMENT_MATCH.FILING_ID, match.filingId.value)
            .set(FILING_PAYMENT_MATCH.TAX_TYPE, match.taxType.name)
            .set(FILING_PAYMENT_MATCH.BANK_TRANSACTION_ID, match.bankTransactionId.value)
            .set(FILING_PAYMENT_MATCH.AMOUNT, match.amount.forintAmount())
            .set(FILING_PAYMENT_MATCH.DIFFERENCE, match.difference.forintAmount())
            .set(FILING_PAYMENT_MATCH.LATE, match.late)
            .set(FILING_PAYMENT_MATCH.REASON, JSONB.valueOf(json.write(match.reason)))
            .set(FILING_PAYMENT_MATCH.MATCHED_AT, now)
            .set(FILING_PAYMENT_MATCH.CREATED_AT, now)
            .set(FILING_PAYMENT_MATCH.UPDATED_AT, now)
            .execute()
    }

    private fun map(r: FilingPaymentMatchRecord) =
        FilingPaymentMatch(
            FilingId(checkNotNull(r.filingId) { "filing_id is null" }),
            TaxType.valueOf(checkNotNull(r.taxType) { "tax_type is null" }),
            BankTransactionId(checkNotNull(r.bankTransactionId) { "bank_transaction_id is null" }),
            Forint.of(checkNotNull(r.amount) { "amount is null" }),
            Forint.of(checkNotNull(r.difference) { "difference is null" }),
            checkNotNull(r.late) { "late is null" },
            json.read(checkNotNull(r.reason) { "reason is null" }.data(), Text::class.java),
        )
}
