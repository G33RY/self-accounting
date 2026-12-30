package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.invoice.api.ClassificationStatus
import hu.gergoimre.selfaccounting.app.invoice.api.ExtractionMeta
import hu.gergoimre.selfaccounting.app.invoice.api.GoodsOrServices
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceData
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceFilter
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceListPosition
import hu.gergoimre.selfaccounting.app.invoice.api.InvoicePartnerBasis
import hu.gergoimre.selfaccounting.app.invoice.api.InvoicePartnerLink
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceSourceKind
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceStatus
import hu.gergoimre.selfaccounting.app.invoice.api.NavOperation
import hu.gergoimre.selfaccounting.app.invoice.api.NavReport
import hu.gergoimre.selfaccounting.app.invoice.api.Verification
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.partner.api.PostalAddress
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.inUtc
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.records.InvoiceRecord
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.INVOICE
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.INVOICE_VAT_LINE
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.classify.BillingKind
import hu.gergoimre.selfaccounting.core.classify.CustomerVatStatus
import hu.gergoimre.selfaccounting.core.classify.SupplyDates
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.forintAmount
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.DatePart
import org.jooq.Field
import org.jooq.JSONB
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

/** The `invoice` rows, read with their lines ([InvoiceLineRepository]). */
@Repository
class InvoiceRepository(
    private val dsl: DSLContext,
    private val invoiceLines: InvoiceLineRepository,
    private val json: Json,
    private val clock: Clock,
) {
    /** Inserts as [id] unless an invoice with the same dedupe key exists; returns the id or null. */
    fun insert(
        id: InvoiceId,
        data: InvoiceData,
        dedupeKey: String?,
        status: InvoiceStatus,
    ): InvoiceId? {
        val record =
            dsl.newRecord(INVOICE).apply {
                this.id = id.value
                direction = data.direction.name
                source = data.source.name
                documentId = data.documentId?.value
                invoiceNumber = data.invoiceNumber
                navInvoiceNumber = data.navInvoiceNumber
                supplierName = data.supplierName
                supplierTaxNumber = data.supplierTaxNumber
                supplierEuVatNumber = data.supplierEuVatNumber
                supplierCountry = data.supplierCountry
                customerName = data.customerName
                customerTaxNumber = data.customerTaxNumber
                customerEuVatNumber = data.customerEuVatNumber
                customerCountry = data.customerCountry
                issueDate = data.issueDate
                deliveryDate = data.deliveryDate
                paymentDueDate = data.paymentDueDate
                currency = data.currency
                netAmount = data.netAmount
                vatAmount = data.vatAmount
                grossAmount = data.grossAmount
                netHuf = data.netHuf?.forintAmount()
                vatHuf = data.vatHuf?.forintAmount()
                grossHuf = data.grossHuf?.forintAmount()
                fxRate = data.fxRate
                fxRateDate = data.fxRateDate
                fxRateSource = data.fxRateSource
                goodsOrServices = data.goodsOrServices?.name
                reverseChargeText = data.reverseChargeText
                setBilling(data.billingKind, data.billingPeriodStart, data.billingPeriodEnd, json.jsonb(data.linePeriods), data.paidDate)
                this.status = status.name
                classificationStatus = ClassificationStatus.UNCLASSIFIED.name
                extraction = data.extractionJson?.let(JSONB::valueOf)
                this.dedupeKey = dedupeKey
                setNav(data.nav, data.customerVatStatus, data.periodicSettlement, data.sourceIssues, json)
                verification = data.verification.name
                fieldSources = json.jsonb(data.fieldSources)
                claudeValues = data.claudeValues?.let(json::jsonb)
                navValues = data.navValues?.let(json::jsonb)
                extractionMeta = data.extractionMeta?.let(json::jsonb)
                setPrintedParties(PrintedPartyExtras.of(data), json)
                createdAt = clock.instant().utc()
                updatedAt = createdAt
            }
        return dsl
            .insertInto(INVOICE)
            .set(record)
            .onConflict(INVOICE.DEDUPE_KEY)
            .doNothing()
            .returning(INVOICE.ID)
            .fetchOne(INVOICE.ID)
            ?.let(::InvoiceId)
    }

    fun findIdByDedupeKey(key: String): InvoiceId? =
        dsl
            .select(INVOICE.ID)
            .from(INVOICE)
            .where(INVOICE.DEDUPE_KEY.eq(key))
            .fetchOne(INVOICE.ID)
            ?.let(::InvoiceId)

    /** The invoice [id]; with [lock], its row is held until the caller's transaction ends, so no other locked write comes between. */
    fun find(
        id: InvoiceId,
        lock: Boolean = false,
    ): Invoice? {
        val select = dsl.selectFrom(INVOICE).where(INVOICE.ID.eq(id.value))
        return (if (lock) select.forUpdate() else select).fetchOne { invoiceOf(it, json) }?.withLines()
    }

    /**
     * Up to [limit] invoices after [after] (from the start when null), newest issue date first; drafts
     * without an issue date come last (docs/spring-platform-adoption.md §4.5).
     */
    fun page(
        filter: InvoiceFilter,
        excluded: Set<InvoiceId>,
        after: InvoiceListPosition?,
        limit: Int,
    ): List<Invoice> =
        dsl
            .selectFrom(INVOICE)
            .where(
                listOfNotNull(
                    filter.status?.let { INVOICE.STATUS.eq(it.name) },
                    filter.verification?.let { INVOICE.VERIFICATION.eq(it.name) },
                    filter.from?.let { DAY.ge(it) },
                    filter.to?.let { DAY.le(it) },
                    filter.partnerId?.let { INVOICE.PARTNER_ID.eq(it.value) },
                    filter.direction?.let { INVOICE.DIRECTION.eq(it.name) },
                    excluded.takeIf { it.isNotEmpty() }?.let { ids -> INVOICE.ID.notIn(ids.map { it.value }) },
                    INVOICE.STATUS.ne(InvoiceStatus.CANCELLED.name).takeIf { filter.unpaid },
                    TO_CHECK.takeIf { filter.toCheck },
                    filter.query
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let(::matching),
                    after?.let(::following),
                ),
            ).orderBy(INVOICE.ISSUE_DATE.desc().nullsLast(), INVOICE.ID.desc())
            .limit(limit)
            .fetch { invoiceOf(it, json) }
            .map { it.withLines() }

    /**
     * Invoices whose supply date may fall in [from]..[to]: each day core's supply-date rule
     * (SupplyDates) can take is checked, so an invoice whose date cannot be determined is a candidate,
     * and blocks, in every period one of its dates touches. Core keeps only those whose date falls in.
     */
    fun forVatPeriod(
        from: LocalDate,
        to: LocalDate,
    ): List<Invoice> =
        dsl
            .selectFrom(INVOICE)
            .where(
                NOT_CANCELLED.and(
                    DSL
                        .or(SUPPLY_DATE_CANDIDATES.map { it.between(from, to) })
                        .or(
                            DSL.exists(
                                DSL
                                    .selectOne()
                                    .from(INVOICE_VAT_LINE)
                                    .where(INVOICE_VAT_LINE.INVOICE_ID.eq(INVOICE.ID).and(INVOICE_VAT_LINE.TAX_POINT.between(from, to))),
                            ),
                        ).or(INVOICE.DELIVERY_DATE.isNull.and(INVOICE.ISSUE_DATE.isNull)),
                ),
            ).orderBy(INVOICE.ID)
            .fetch { invoiceOf(it, json) }
            .map { it.withLines() }

    fun countByVerification(verification: Verification): Int =
        dsl.fetchCount(INVOICE, INVOICE.VERIFICATION.eq(verification.name).and(NOT_CANCELLED))

    /** AI_UNVERIFIED invoices created before [before], oldest first. */
    fun unverifiedSince(before: OffsetDateTime): List<Invoice> =
        dsl
            .selectFrom(INVOICE)
            .where(
                INVOICE.VERIFICATION
                    .eq(Verification.AI_UNVERIFIED.name)
                    .and(NOT_CANCELLED)
                    .and(INVOICE.CREATED_AT.lt(before)),
            ).orderBy(INVOICE.CREATED_AT)
            .fetch { invoiceOf(it, json) }

    /** The invoices not cancelled whose VAT treatment waits for a decision: their id and issue date. */
    fun undecidedTreatment(): List<Pair<InvoiceId, LocalDate?>> =
        dsl
            .select(INVOICE.ID, INVOICE.ISSUE_DATE)
            .from(INVOICE)
            .where(
                NOT_CANCELLED.and(
                    INVOICE.CLASSIFICATION_STATUS.`in`(ClassificationStatus.UNCLASSIFIED.name, ClassificationStatus.NEEDS_REVIEW.name),
                ),
            ).orderBy(INVOICE.ID)
            .fetch { (id, issued) -> InvoiceId(checkNotNull(id) { "invoice.id is null" }) to issued }

    /** Invoices the owner has to look at, each once: AI-read and unconfirmed, or needing review. */
    fun countToCheck(): Int = dsl.fetchCount(INVOICE, TO_CHECK)

    /**
     * Writes every editable field of [invoice] back (lines separately via [InvoiceLineRepository.replace])
     * and increments the version. A write that changes nothing is skipped, so the version stays, unless
     * [changed] says something else of the invoice (its lines) did change.
     */
    fun save(
        invoice: Invoice,
        changed: Boolean,
    ) {
        val record = editableRow(invoice, clock.instant().utc(), json)
        val sources = sourceValues(invoice)
        // Whether a column changes, not when it was written.
        val differs =
            DSL.or(
                record.fields().filter { record.touched(it) && it != INVOICE.UPDATED_AT }.map { fieldDiffers(it, record) } +
                    sources.map { (column, value) -> column.isDistinctFrom(value) },
            )
        val update = updateOf(record, sources).where(INVOICE.ID.eq(invoice.id.value))
        (if (changed) update else update.and(differs)).execute()
    }

    /** [save] if the row is still at [Invoice.version]; false when another write came first. */
    fun saveAt(invoice: Invoice): Boolean =
        updateOf(editableRow(invoice, clock.instant().utc(), json), sourceValues(invoice))
            .where(INVOICE.ID.eq(invoice.id.value))
            .and(INVOICE.VERSION.eq(invoice.version))
            .execute() == 1

    /** Sets the raw extraction (the Claude JSON as received) once; a later reading never replaces it. */
    fun setExtractionOnce(
        id: InvoiceId,
        extractionJson: String,
    ) {
        dsl
            .update(INVOICE)
            .set(INVOICE.EXTRACTION, JSONB.valueOf(extractionJson))
            .set(INVOICE.UPDATED_AT, clock.instant().utc())
            .set(INVOICE.VERSION, INVOICE.VERSION.plus(1))
            .where(INVOICE.ID.eq(id.value))
            .and(INVOICE.EXTRACTION.isNull)
            .execute()
    }

    /** Every invoice of [direction] that is not cancelled, for payment matching. */
    fun active(direction: InvoiceDirection): List<Invoice> =
        dsl
            .selectFrom(INVOICE)
            .where(INVOICE.DIRECTION.eq(direction.name).and(NOT_CANCELLED))
            .orderBy(INVOICE.ID)
            .fetch { invoiceOf(it, json) }
            .map { it.withLines() }

    /** Invoices by id, with lines. */
    fun findAll(ids: Collection<InvoiceId>): List<Invoice> =
        if (ids.isEmpty()) {
            emptyList()
        } else {
            dsl
                .selectFrom(INVOICE)
                .where(INVOICE.ID.`in`(ids.map { it.value }))
                .orderBy(INVOICE.ID)
                .fetch { invoiceOf(it, json) }
                .map { it.withLines() }
        }

    /** Purchases with a document, not cancelled. */
    fun purchasesWithDocument(): List<Invoice> =
        dsl
            .selectFrom(INVOICE)
            .where(
                NOT_CANCELLED
                    .and(INVOICE.DIRECTION.eq(InvoiceDirection.INBOUND.name))
                    .and(INVOICE.DOCUMENT_ID.isNotNull),
            ).orderBy(INVOICE.ID)
            .fetch { invoiceOf(it, json) }
            .map { it.withLines() }

    /** Invoices whose classification is not final, to reclassify after a supplier decision. */
    fun unconfirmedClassification(): List<InvoiceId> =
        dsl
            .select(INVOICE.ID)
            .from(INVOICE)
            .where(INVOICE.CLASSIFICATION_STATUS.ne(ClassificationStatus.CONFIRMED.name).and(NOT_CANCELLED))
            .orderBy(INVOICE.ID)
            .fetch(INVOICE.ID)
            .map { InvoiceId(checkNotNull(it) { "invoice.id is null" }) }

    private fun updateOf(
        record: InvoiceRecord,
        sources: Map<Field<JSONB?>, Field<JSONB?>>,
    ) = dsl
        .update(INVOICE)
        .set(record)
        .set(sources)
        .set(INVOICE.VERSION, INVOICE.VERSION.plus(1))

    /** What a source said, by column: written once and then kept as it was. */
    private fun sourceValues(invoice: Invoice): Map<Field<JSONB?>, Field<JSONB?>> =
        mapOf(
            INVOICE.CLAUDE_VALUES to keepFirst(INVOICE.CLAUDE_VALUES, invoice.claudeValues?.let(json::jsonb)),
            INVOICE.NAV_VALUES to keepFirst(INVOICE.NAV_VALUES, invoice.navValues?.let(json::jsonb)),
            INVOICE.EXTRACTION_META to keepFirst(INVOICE.EXTRACTION_META, invoice.extractionMeta?.let(json::jsonb)),
        )

    private fun Invoice.withLines(): Invoice =
        copy(
            lines = invoiceLines.of(id),
        )

    private companion object {
        /** The day an invoice belongs to when no line says otherwise. */
        val DAY: Field<LocalDate?> = DSL.coalesce(INVOICE.DELIVERY_DATE, INVOICE.ISSUE_DATE)

        /**
         * Every day an invoice's supply date can be (core SupplyDates): the printed supply and issue
         * dates, the due date, the payment day, the billed period's last day and the 60th day after it
         * (Áfa tv. 58. § (1a) b)).
         */
        val SUPPLY_DATE_CANDIDATES: List<Field<LocalDate?>> =
            listOf(
                INVOICE.DELIVERY_DATE,
                INVOICE.ISSUE_DATE,
                INVOICE.PAYMENT_DUE_DATE,
                INVOICE.PAID_DATE,
                INVOICE.BILLING_PERIOD_END,
                DSL.localDateAdd(INVOICE.BILLING_PERIOD_END, SupplyDates.DUE_DATE_CAP_DAYS.toInt()),
                // An EU goods acquisition can be taxed as late as the 15th of the month after its supply (Áfa tv. 63. § (1)).
                DSL.localDateAdd(INVOICE.DELIVERY_DATE, 1, DatePart.MONTH),
            )
        val NOT_CANCELLED: Condition = INVOICE.STATUS.ne(InvoiceStatus.CANCELLED.name)
        val NEEDS_REVIEW: Condition =
            INVOICE.STATUS
                .eq(InvoiceStatus.NEEDS_REVIEW.name)
                .or(INVOICE.CLASSIFICATION_STATUS.`in`(ClassificationStatus.UNCLASSIFIED.name, ClassificationStatus.NEEDS_REVIEW.name))

        /** What the Overview counts and its list shows as to check: one rule for both. */
        private val TO_CHECK: Condition = NOT_CANCELLED.and(INVOICE.VERIFICATION.eq(Verification.AI_UNVERIFIED.name).or(NEEDS_REVIEW))

        /** An invoice number or a printed name containing [query], ignoring case. */
        private fun matching(query: String): Condition =
            DSL.or(
                INVOICE.INVOICE_NUMBER.containsIgnoreCase(query),
                INVOICE.SUPPLIER_NAME.containsIgnoreCase(query),
                INVOICE.CUSTOMER_NAME.containsIgnoreCase(query),
            )

        /** The rows after [position] in the page order: older dates, then the undated tail, each by id descending. */
        private fun following(position: InvoiceListPosition): Condition {
            val id = position.id.value
            val issueDate = position.issueDate ?: return INVOICE.ISSUE_DATE.isNull.and(INVOICE.ID.lt(id))
            return INVOICE.ISSUE_DATE
                .lt(issueDate)
                .or(INVOICE.ISSUE_DATE.eq(issueDate).and(INVOICE.ID.lt(id)))
                .or(INVOICE.ISSUE_DATE.isNull)
        }
    }
}

private fun <T> fieldDiffers(
    field: Field<T>,
    record: InvoiceRecord,
): Condition = field.isDistinctFrom(DSL.`val`(record.get(field), field))

/** Every column a change of [invoice] may write, as [invoice] has them, written at [now]. */
private fun editableRow(
    invoice: Invoice,
    now: OffsetDateTime,
    json: Json,
): InvoiceRecord =
    INVOICE.newRecord().apply {
        direction = invoice.direction.name
        documentId = invoice.documentId?.value
        invoiceNumber = invoice.invoiceNumber
        navInvoiceNumber = invoice.navInvoiceNumber
        supplierName = invoice.supplierName
        supplierTaxNumber = invoice.supplierTaxNumber
        supplierEuVatNumber = invoice.supplierEuVatNumber
        supplierCountry = invoice.supplierCountry
        customerName = invoice.customerName
        customerTaxNumber = invoice.customerTaxNumber
        customerEuVatNumber = invoice.customerEuVatNumber
        customerCountry = invoice.customerCountry
        issueDate = invoice.issueDate
        deliveryDate = invoice.deliveryDate
        paymentDueDate = invoice.paymentDueDate
        currency = invoice.currency
        netAmount = invoice.netAmount
        vatAmount = invoice.vatAmount
        grossAmount = invoice.grossAmount
        netHuf = invoice.netHuf?.forintAmount()
        vatHuf = invoice.vatHuf?.forintAmount()
        grossHuf = invoice.grossHuf?.forintAmount()
        fxRate = invoice.fxRate
        fxRateDate = invoice.fxRateDate
        fxRateSource = invoice.fxRateSource
        goodsOrServices = invoice.goodsOrServices?.name
        reverseChargeText = invoice.reverseChargeText
        setBilling(
            invoice.billingKind,
            invoice.billingPeriodStart,
            invoice.billingPeriodEnd,
            json.jsonb(invoice.linePeriods),
            invoice.paidDate,
        )
        status = invoice.status.name
        classificationStatus = invoice.classificationStatus.name
        classificationReasons = json.jsonb(invoice.classificationReasons)
        dedupeKey = invoice.dedupeKey
        source = invoice.source.name
        setNav(invoice.nav, invoice.customerVatStatus, invoice.periodicSettlement, invoice.sourceIssues, json)
        verification = invoice.verification.name
        verifiedAt = invoice.verifiedAt
        verifiedBy = invoice.verifiedBy
        fieldSources = json.jsonb(invoice.fieldSources)
        setPrintedParties(PrintedPartyExtras.of(invoice), json)
        updatedAt = now
    }

/** What the invoice bills and when it was paid, which decide a foreign supplier's supply date (Áfa tv. 55–59. §). */
private fun InvoiceRecord.setBilling(
    kind: BillingKind?,
    start: LocalDate?,
    end: LocalDate?,
    lines: JSONB,
    paid: LocalDate?,
) {
    billingKind = kind?.name
    billingPeriodStart = start
    billingPeriodEnd = end
    linePeriods = lines
    paidDate = paid
}

private fun InvoiceRecord.setNav(
    nav: NavReport,
    status: CustomerVatStatus?,
    periodic: Boolean,
    issues: List<Issue>,
    json: Json,
) {
    navTransactionId = nav.transactionId
    navOperation = nav.operation?.name
    originalInvoiceNumber = nav.originalInvoiceNumber
    modificationIndex = nav.modificationIndex
    navXmlKey = nav.xmlKey
    customerVatStatus = status?.name
    periodicSettlement = periodic
    sourceIssues = json.jsonb(issues)
}

private fun Json.jsonb(value: Any): JSONB = JSONB.valueOf(write(value))

private fun keepFirst(
    column: Field<JSONB?>,
    value: JSONB?,
): Field<JSONB?> = DSL.coalesce(column, DSL.`val`(value, column))

/** What NAV prints about the parties besides their names and numbers. */
private data class PrintedPartyExtras(
    val supplierAddress: PostalAddress?,
    val customerAddress: PostalAddress?,
    val supplierBankAccount: String?,
    val supplierGroupMemberTaxNumber: String?,
    val customerGroupMemberTaxNumber: String?,
) {
    companion object {
        fun of(d: InvoiceData) =
            PrintedPartyExtras(
                d.supplierAddress,
                d.customerAddress,
                d.supplierBankAccount,
                d.supplierGroupMemberTaxNumber,
                d.customerGroupMemberTaxNumber,
            )

        fun of(i: Invoice) =
            PrintedPartyExtras(
                i.supplierAddress,
                i.customerAddress,
                i.supplierBankAccount,
                i.supplierGroupMemberTaxNumber,
                i.customerGroupMemberTaxNumber,
            )
    }
}

private fun InvoiceRecord.setPrintedParties(
    extras: PrintedPartyExtras,
    json: Json,
) {
    supplierAddress = extras.supplierAddress?.let(json::jsonb)
    customerAddress = extras.customerAddress?.let(json::jsonb)
    supplierBankAccount = extras.supplierBankAccount
    supplierGroupMemberTaxNumber = extras.supplierGroupMemberTaxNumber
    customerGroupMemberTaxNumber = extras.customerGroupMemberTaxNumber
}

/**
 * The rows of storno and modification chains (InvoiceChains): an original's number is matched against
 * the members' references, both normalised in SQL exactly as the chain indexes (V202612301200) are.
 */
@Repository
class InvoiceChainRepository(
    private val dsl: DSLContext,
    private val invoiceLines: InvoiceLineRepository,
    private val json: Json,
) {
    /** Invoices of [direction], not cancelled, numbered one of [numbers] or naming one of them as their original. */
    fun chainCandidates(
        direction: InvoiceDirection,
        numbers: Collection<String>,
    ): List<Invoice> =
        if (numbers.isEmpty()) {
            emptyList()
        } else {
            dsl
                .selectFrom(INVOICE)
                .where(
                    INVOICE.DIRECTION
                        .eq(direction.name)
                        .and(NOT_CANCELLED)
                        .and(
                            normalised(INVOICE.INVOICE_NUMBER).`in`(numbers).or(normalised(INVOICE.ORIGINAL_INVOICE_NUMBER).`in`(numbers)),
                        ),
                ).orderBy(INVOICE.ID)
                .fetch { invoiceOf(it, json) }
                .map { it.copy(lines = invoiceLines.of(it.id)) }
        }

    /** The stornos of [direction] not cancelled, at most [limit], oldest first. */
    fun stornos(
        direction: InvoiceDirection,
        limit: Int,
    ): List<InvoiceId> =
        dsl
            .select(INVOICE.ID)
            .from(INVOICE)
            .where(
                INVOICE.DIRECTION
                    .eq(direction.name)
                    .and(INVOICE.NAV_OPERATION.eq(NavOperation.STORNO.name))
                    .and(NOT_CANCELLED),
            ).orderBy(INVOICE.ID)
            .limit(limit)
            .fetch(INVOICE.ID)
            .map { InvoiceId(checkNotNull(it) { "invoice.id is null" }) }

    private fun normalised(number: Field<String?>): Field<String?> =
        DSL.field("upper(regexp_replace({0}, '\\s', '', 'g'))", String::class.java, number)

    private companion object {
        val NOT_CANCELLED: Condition = INVOICE.STATUS.ne(InvoiceStatus.CANCELLED.name)
    }
}

/** The invoice's fields, then the partner link and the parties' printed extras, which a save of the fields never writes back. */
private fun invoiceOf(
    r: InvoiceRecord,
    json: Json,
) = invoiceFieldsOf(r, json).copy(
    partnerLink =
        r.partnerId?.let { partner ->
            InvoicePartnerLink(
                PartnerId(partner),
                InvoicePartnerBasis.valueOf(checkNotNull(r.partnerLink) { "partner_link is null" }),
                r.partnerLinkedBy,
                r.partnerLinkedAt?.inUtc(),
            )
        },
    supplierAddress = r.supplierAddress?.let { json.read(it.data(), PostalAddress::class.java) },
    customerAddress = r.customerAddress?.let { json.read(it.data(), PostalAddress::class.java) },
    supplierBankAccount = r.supplierBankAccount,
    supplierGroupMemberTaxNumber = r.supplierGroupMemberTaxNumber,
    customerGroupMemberTaxNumber = r.customerGroupMemberTaxNumber,
)

private fun invoiceFieldsOf(
    r: InvoiceRecord,
    json: Json,
) = Invoice(
    id = InvoiceId(r.id),
    direction = InvoiceDirection.valueOf(r.direction),
    source = InvoiceSourceKind.valueOf(r.source),
    documentId = r.documentId?.let(::DocumentId),
    invoiceNumber = r.invoiceNumber,
    navInvoiceNumber = r.navInvoiceNumber,
    supplierName = r.supplierName,
    supplierTaxNumber = r.supplierTaxNumber,
    supplierEuVatNumber = r.supplierEuVatNumber,
    supplierCountry = r.supplierCountry,
    customerName = r.customerName,
    customerTaxNumber = r.customerTaxNumber,
    customerEuVatNumber = r.customerEuVatNumber,
    customerCountry = r.customerCountry,
    issueDate = r.issueDate,
    deliveryDate = r.deliveryDate,
    paymentDueDate = r.paymentDueDate,
    currency = r.currency,
    netAmount = r.netAmount,
    vatAmount = r.vatAmount,
    grossAmount = r.grossAmount,
    netHuf = r.netHuf?.let(Forint::of),
    vatHuf = r.vatHuf?.let(Forint::of),
    grossHuf = r.grossHuf?.let(Forint::of),
    fxRate = r.fxRate,
    fxRateDate = r.fxRateDate,
    fxRateSource = r.fxRateSource,
    goodsOrServices = r.goodsOrServices?.let(GoodsOrServices::valueOf),
    reverseChargeText = r.reverseChargeText,
    billingKind = r.billingKind?.let(BillingKind::valueOf),
    billingPeriodStart = r.billingPeriodStart,
    billingPeriodEnd = r.billingPeriodEnd,
    linePeriods = json.read(checkNotNull(r.linePeriods) { "line_periods is null" }.data()),
    paidDate = r.paidDate,
    status = InvoiceStatus.valueOf(r.status),
    classificationStatus = ClassificationStatus.valueOf(r.classificationStatus),
    classificationReasons = json.read(checkNotNull(r.classificationReasons) { "classification_reasons is null" }.data()),
    dedupeKey = r.dedupeKey,
    lines = emptyList(),
    nav = navReportOf(r),
    customerVatStatus = r.customerVatStatus?.let(CustomerVatStatus::valueOf),
    periodicSettlement = checkNotNull(r.periodicSettlement) { "periodic_settlement is null" },
    sourceIssues = json.read(checkNotNull(r.sourceIssues) { "source_issues is null" }.data()),
    verification = Verification.valueOf(checkNotNull(r.verification) { "verification is null" }),
    verifiedAt = r.verifiedAt?.inUtc(),
    verifiedBy = r.verifiedBy,
    fieldSources = json.read(checkNotNull(r.fieldSources) { "field_sources is null" }.data()),
    claudeValues = r.claudeValues?.let { json.read(it.data()) },
    navValues = r.navValues?.let { json.read(it.data()) },
    extractionMeta = r.extractionMeta?.let { json.read(it.data(), ExtractionMeta::class.java) },
    createdAt = r.createdAt.inUtc(),
    updatedAt = r.updatedAt.inUtc(),
    version = checkNotNull(r.version) { "version is null" },
)

private fun navReportOf(r: InvoiceRecord) =
    NavReport(
        transactionId = r.navTransactionId,
        operation = r.navOperation?.let(NavOperation::valueOf),
        originalInvoiceNumber = r.originalInvoiceNumber,
        modificationIndex = r.modificationIndex,
        xmlKey = r.navXmlKey,
    )
