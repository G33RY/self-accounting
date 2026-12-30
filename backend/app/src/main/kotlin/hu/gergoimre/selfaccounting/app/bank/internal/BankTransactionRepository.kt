package hu.gergoimre.selfaccounting.app.bank.internal

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.platform.core.paging.InvalidCursorException
import hu.gergoimre.selfaccounting.app.bank.api.BankAccountId
import hu.gergoimre.selfaccounting.app.bank.api.BankImportId
import hu.gergoimre.selfaccounting.app.bank.api.BankPartnerBasis
import hu.gergoimre.selfaccounting.app.bank.api.BankPartnerLink
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionId
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionPatch
import hu.gergoimre.selfaccounting.app.bank.api.StoredBankTransaction
import hu.gergoimre.selfaccounting.app.invoice.api.ClassificationStatus
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.inUtc
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.records.BankTransactionRecord
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.BANK_TRANSACTION
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.web.PageResponse
import hu.gergoimre.selfaccounting.app.platform.web.Pages
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.classify.BankCategory
import hu.gergoimre.selfaccounting.core.classify.TaxType
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.forintAmount
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.JSONB
import org.jooq.impl.DSL
import org.jooq.impl.SQLDataType
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

/** The `bank_transaction` rows after import: reading them and storing their classification. */
@Repository
class BankTransactionRepository(
    private val dsl: DSLContext,
    private val json: Json,
    private val clock: Clock,
    private val pages: Pages,
) {
    /** One page of the rows matching the filters, newest booking first and ties by id, newest first (§4.5). */
    fun page(
        accountId: BankAccountId?,
        from: LocalDate?,
        to: LocalDate?,
        status: ClassificationStatus?,
        partnerId: PartnerId?,
        cursor: String?,
        size: Int,
    ): PageResponse<StoredBankTransaction> {
        val filters = mapOf("accountId" to accountId, "from" to from, "to" to to, "status" to status, "partnerId" to partnerId)
        val pageSize = pages.size(size)
        val after = pages.after(cursor, filters)?.let(::afterRow)
        val rows =
            dsl
                .selectFrom(BANK_TRANSACTION)
                .where(
                    listOfNotNull(
                        accountId?.let { BANK_TRANSACTION.BANK_ACCOUNT_ID.eq(it.value) },
                        from?.let { bookedOnOrAfter(it) },
                        to?.let { bookedOnOrBefore(it) },
                        status?.let { BANK_TRANSACTION.CLASSIFICATION_STATUS.eq(it.name) },
                        partnerId?.let { BANK_TRANSACTION.PARTNER_ID.eq(it.value) },
                        after,
                    ),
                ).orderBy(BANK_TRANSACTION.BOOKED_AT.desc(), BANK_TRANSACTION.ID.desc())
                .limit(pages.fetchSize(pageSize))
                .fetch(::map)
        return pages.page(rows, pageSize, filters) { mapOf(BOOKED_AT to it.bookedAt.toString(), ID to it.id.toString()) }
    }

    /** Rows after the cursor's; a signed cursor of another unfiltered list decodes too, so its keys are checked. */
    private fun afterRow(position: Map<String, String>): Condition {
        val bookedAt = position[BOOKED_AT]?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }
        val id = position[ID]?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        if (bookedAt == null || id == null) throw InvalidCursorException("The cursor is not one of the bank transaction list")
        return DSL.row(BANK_TRANSACTION.BOOKED_AT, BANK_TRANSACTION.ID).lt(bookedAt, id)
    }

    fun find(id: BankTransactionId): StoredBankTransaction? =
        dsl
            .selectFrom(BANK_TRANSACTION)
            .where(BANK_TRANSACTION.ID.eq(id.value))
            .fetchOne(::map)

    fun findAll(ids: Collection<BankTransactionId>): List<StoredBankTransaction> =
        dsl
            .selectFrom(BANK_TRANSACTION)
            .where(BANK_TRANSACTION.ID.`in`(ids.map { it.value }))
            .fetch(::map)

    /** Every row booked up to [to] (inclusive), in booking order. */
    fun bookedUntil(to: LocalDate): List<StoredBankTransaction> =
        dsl
            .selectFrom(BANK_TRANSACTION)
            .where(bookedOnOrBefore(to))
            .orderBy(BANK_TRANSACTION.BOOKED_AT, BANK_TRANSACTION.ID)
            .fetch(::map)

    fun countNeedingReview(): Int = dsl.fetchCount(BANK_TRANSACTION, REVIEW_PENDING)

    /** Credits waiting for a category, in booking order. */
    fun uncategorisedCredits(): List<StoredBankTransaction> =
        dsl
            .selectFrom(BANK_TRANSACTION)
            .where(BANK_TRANSACTION.AMOUNT.gt(BigDecimal.ZERO), REVIEW_PENDING)
            .orderBy(BANK_TRANSACTION.BOOKED_AT, BANK_TRANSACTION.ID)
            .fetch(::map)

    /** Rows of the account not classified yet, by id. */
    fun unclassified(accountId: BankAccountId): List<StoredBankTransaction> =
        byId(
            BANK_TRANSACTION.BANK_ACCOUNT_ID
                .eq(accountId.value)
                .and(BANK_TRANSACTION.CLASSIFICATION_STATUS.eq(ClassificationStatus.UNCLASSIFIED.name)),
        )

    /** Rows not confirmed by hand, by id. */
    fun open(): List<StoredBankTransaction> =
        byId(
            BANK_TRANSACTION.CLASSIFICATION_STATUS.`in`(
                ClassificationStatus.UNCLASSIFIED.name,
                ClassificationStatus.NEEDS_REVIEW.name,
                ClassificationStatus.CLASSIFIED.name,
            ),
        )

    /**
     * Stores the owner's decision as CONFIRMED if the row is still at [expectedVersion]; false when
     * another write changed it first. A null note keeps the stored one. Its reason is the day the owner decided.
     */
    fun confirm(
        id: BankTransactionId,
        patch: BankTransactionPatch,
        expectedVersion: Int,
    ): Boolean =
        dsl
            .update(BANK_TRANSACTION)
            .set(BANK_TRANSACTION.CATEGORY, patch.category.name)
            .set(BANK_TRANSACTION.TAX_TYPE, patch.taxType?.name)
            .set(BANK_TRANSACTION.INVOICE_ID, patch.invoiceId?.value)
            .set(BANK_TRANSACTION.NOTE, DSL.coalesce(DSL.`val`(patch.note, BANK_TRANSACTION.NOTE), BANK_TRANSACTION.NOTE))
            .set(BANK_TRANSACTION.EXPLAINED_NET_HUF, patch.explainedNetHuf?.forintAmount())
            .set(BANK_TRANSACTION.EXPLANATION, patch.explanation)
            .set(BANK_TRANSACTION.CLASSIFICATION_STATUS, ClassificationStatus.CONFIRMED.name)
            .set(
                BANK_TRANSACTION.CLASSIFICATION_REASONS,
                jsonb(
                    listOf(
                        Catalog.text(
                            "classification.manualOn",
                            "date" to LocalDate.now(clock),
                        ),
                    ),
                ),
            ).set(BANK_TRANSACTION.UPDATED_AT, clock.instant().utc())
            .set(BANK_TRANSACTION.VERSION, BANK_TRANSACTION.VERSION.plus(1))
            .where(BANK_TRANSACTION.ID.eq(id.value).and(BANK_TRANSACTION.VERSION.eq(expectedVersion)))
            .execute() == 1

    /**
     * Stores the classifier's result; [category] null means not known, [invoiceId] the invoice the row
     * pays. A result equal to the stored one writes nothing: the version is the owner's ETag, and a
     * reclassification that decides the same must not turn the row they are editing stale.
     */
    fun classify(
        id: BankTransactionId,
        category: BankCategory?,
        taxType: TaxType?,
        status: ClassificationStatus,
        reasons: List<Text>,
        invoiceId: InvoiceId?,
    ) {
        val reasonsJson = jsonb(reasons)
        dsl
            .update(BANK_TRANSACTION)
            .set(BANK_TRANSACTION.CATEGORY, category?.name)
            .set(BANK_TRANSACTION.TAX_TYPE, taxType?.name)
            .set(BANK_TRANSACTION.INVOICE_ID, invoiceId?.value)
            .set(BANK_TRANSACTION.CLASSIFICATION_STATUS, status.name)
            .set(BANK_TRANSACTION.CLASSIFICATION_REASONS, reasonsJson)
            .set(BANK_TRANSACTION.UPDATED_AT, clock.instant().utc())
            .set(BANK_TRANSACTION.VERSION, BANK_TRANSACTION.VERSION.plus(1))
            .where(BANK_TRANSACTION.ID.eq(id.value))
            .and(
                DSL.or(
                    BANK_TRANSACTION.CATEGORY.isDistinctFrom(category?.name),
                    BANK_TRANSACTION.TAX_TYPE.isDistinctFrom(taxType?.name),
                    BANK_TRANSACTION.INVOICE_ID.isDistinctFrom(invoiceId?.value),
                    BANK_TRANSACTION.CLASSIFICATION_STATUS.isDistinctFrom(status.name),
                    BANK_TRANSACTION.CLASSIFICATION_REASONS.isDistinctFrom(reasonsJson),
                ),
            ).execute()
    }

    /** Sets the explained revenue unless the row already has one. */
    fun explainOnce(
        id: BankTransactionId,
        amount: Money,
        explanation: String,
    ) {
        dsl
            .update(BANK_TRANSACTION)
            .set(BANK_TRANSACTION.EXPLAINED_NET_HUF, amount.forintAmount())
            .set(BANK_TRANSACTION.EXPLANATION, explanation)
            .set(BANK_TRANSACTION.UPDATED_AT, clock.instant().utc())
            .set(BANK_TRANSACTION.VERSION, BANK_TRANSACTION.VERSION.plus(1))
            .where(BANK_TRANSACTION.ID.eq(id.value).and(BANK_TRANSACTION.EXPLAINED_NET_HUF.isNull))
            .execute()
    }

    /**
     * Rows that may pay an invoice: of exactly [signedAmount] (every amount when null) in [credit]'s
     * direction, either not categorised yet or categorised as such a payment (revenue in, a business
     * expense out, or a business expense in: a supplier's refund of a purchase storno), or linked to an
     * invoice by the owner. In booking order.
     */
    fun paymentCandidates(
        credit: Boolean,
        signedAmount: BigDecimal? = null,
    ): List<StoredBankTransaction> {
        val paymentCategories =
            if (credit) listOf(BankCategory.REVENUE, BankCategory.BUSINESS_EXPENSE) else listOf(BankCategory.BUSINESS_EXPENSE)
        return dsl
            .selectFrom(BANK_TRANSACTION)
            .where(
                listOfNotNull(
                    if (credit) BANK_TRANSACTION.AMOUNT.gt(BigDecimal.ZERO) else BANK_TRANSACTION.AMOUNT.lt(BigDecimal.ZERO),
                    signedAmount?.let { BANK_TRANSACTION.AMOUNT.eq(it) },
                    BANK_TRANSACTION.CATEGORY.isNull
                        .or(BANK_TRANSACTION.CATEGORY.`in`(paymentCategories.map { it.name }))
                        .or(
                            BANK_TRANSACTION.INVOICE_ID.isNotNull
                                .and(BANK_TRANSACTION.CLASSIFICATION_STATUS.eq(ClassificationStatus.CONFIRMED.name)),
                        ),
                ),
            ).orderBy(BANK_TRANSACTION.BOOKED_AT, BANK_TRANSACTION.ID)
            .fetch(::map)
    }

    private fun byId(condition: Condition): List<StoredBankTransaction> =
        dsl
            .selectFrom(BANK_TRANSACTION)
            .where(condition)
            .orderBy(BANK_TRANSACTION.ID)
            .fetch(::map)

    private fun jsonb(value: Any): JSONB = JSONB.valueOf(json.write(value))

    private fun map(r: BankTransactionRecord) =
        StoredBankTransaction(
            id = BankTransactionId(r.id),
            bankAccountId = BankAccountId(r.bankAccountId),
            bankImportId = BankImportId(r.bankImportId),
            bank = r.bank,
            product = r.product,
            type = r.type,
            startedAt = r.startedAt,
            bookedAt = r.bookedAt,
            description = r.description,
            counterparty = r.counterparty,
            counterpartyAccount = r.counterpartyAccount,
            bankReference = r.bankReference,
            amount = Money(r.amount, currencyOf(r)),
            fee = Money(r.fee, currencyOf(r)),
            balance = r.balance?.let { Money(it, currencyOf(r)) },
            category = r.category?.let(BankCategory::valueOf),
            taxType = r.taxType?.let(TaxType::valueOf),
            invoiceId = r.invoiceId?.let(::InvoiceId),
            classificationStatus = ClassificationStatus.valueOf(r.classificationStatus),
            classificationReasons = json.read(checkNotNull(r.classificationReasons) { "classification_reasons is null" }.data()),
            note = r.note,
            explainedNetHuf = r.explainedNetHuf?.let(Forint::of),
            explanation = r.explanation,
            dedupeKey = r.dedupeKey,
            version = checkNotNull(r.version) { "version is null" },
            partnerLink =
                r.partnerId?.let { partner ->
                    BankPartnerLink(
                        PartnerId(partner),
                        BankPartnerBasis.valueOf(checkNotNull(r.partnerLink) { "partner_link is null" }),
                        r.partnerLinkedBy,
                        r.partnerLinkedAt?.inUtc(),
                    )
                },
        )

    /** Stored rows come from a parsed statement, so the code is one the parser accepted. */
    private fun currencyOf(r: BankTransactionRecord): CurrencyCode = CurrencyCode.of(r.currency)

    private companion object {
        /** The cursor's sort key parts. */
        const val BOOKED_AT = "bookedAt"
        const val ID = "id"

        val REVIEW_PENDING: Condition =
            BANK_TRANSACTION.CLASSIFICATION_STATUS.`in`(ClassificationStatus.UNCLASSIFIED.name, ClassificationStatus.NEEDS_REVIEW.name)

        fun bookedOnOrAfter(day: LocalDate): Condition = BANK_TRANSACTION.BOOKED_AT.ge(day.atStartOfDay())

        /** Booked on [day] or before: earlier than the next midnight. */
        fun bookedOnOrBefore(day: LocalDate): Condition = BANK_TRANSACTION.BOOKED_AT.lt(day.plusDays(1).atStartOfDay())
    }

    /** The (currency, booking day) pairs of the foreign-currency bank rows. */
    fun foreignCurrencyDates(): Set<Pair<String, LocalDate>> =
        dsl
            .selectDistinct(BANK_TRANSACTION.CURRENCY, BANK_TRANSACTION.BOOKED_AT.cast(SQLDataType.LOCALDATE))
            .from(BANK_TRANSACTION)
            .where(BANK_TRANSACTION.CURRENCY.ne("HUF"))
            .fetch { r ->
                checkNotNull(r.value1()) { "currency is null" }.trim().uppercase() to checkNotNull(r.value2()) { "booked_at is null" }
            }.toSet()
}
