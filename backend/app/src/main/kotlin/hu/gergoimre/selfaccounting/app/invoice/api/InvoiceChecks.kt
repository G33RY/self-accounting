package hu.gergoimre.selfaccounting.app.invoice.api

import hu.gergoimre.selfaccounting.app.invoice.internal.IdentifierChecks
import hu.gergoimre.selfaccounting.app.platform.common.HuTaxNumberFormat
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import io.swagger.v3.oas.annotations.media.Schema
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/**
 * BLOCKING stops a confirm (unless overridden with a reason) and the one-tap Telegram review;
 * WARNING asks for a look; INFO records something already resolved (e.g. NAV's value won);
 * PASSED is a positive finding (e.g. a bank payment of the gross amount).
 */
enum class CheckLevel { BLOCKING, WARNING, INFO, PASSED }

@Schema(description = "One automatic check of an invoice's data.")
data class InvoiceCheck(
    @field:Schema(
        description = "The invoice field it is about (lines[<0-based index>].<field> for a line); null for the whole invoice",
    ) val field: String?,
    @field:Schema(description = "Stable check code") val code: String,
    val level: CheckLevel,
    @field:Schema(description = "The finding, rendered in the request's language") val message: Text,
) {
    val failed: Boolean get() = level == CheckLevel.BLOCKING || level == CheckLevel.WARNING

    companion object {
        fun of(
            field: String?,
            code: String,
            level: CheckLevel,
            vararg params: Pair<String, Any?>,
        ) = InvoiceCheck(field, code, level, Catalog.text("check.invoice.$code", *params))
    }
}

/** What the checks need besides the invoice. */
data class CheckContext(
    val today: LocalDate,
    /** The owner's numbers, in whatever form an invoice prints them. */
    val own: OwnNumbers,
    /** A bank row of the invoice's gross amount in its currency, in the payment's direction. */
    val matchingPayment: MatchingPayment?,
)

/** Finds an invoice's payment among the bank rows (the bank module implements it). */
fun interface MatchingPayments {
    fun find(invoice: Invoice): MatchingPayment?
}

/** A bank row that looks like the invoice's payment; [transactionId] is the bank module's id. */
data class MatchingPayment(
    val transactionId: UUID,
    val bookedOn: LocalDate,
    val amount: BigDecimal,
    val currency: String,
)

/**
 * The automatic checks run on an extracted invoice and after every change: sums, VAT arithmetic,
 * tax identifiers, dates, currency, which side the owner is on, Claude's own doubts, and how the
 * document compares with NAV. Pure: the same invoice and context give the same findings.
 */
object InvoiceChecks {
    /** Claude's confidence under this is worth a second look. */
    val LOW_CONFIDENCE = BigDecimal("0.8")

    fun run(
        i: Invoice,
        ctx: CheckContext,
    ): List<InvoiceCheck> =
        buildList {
            addAll(SumChecks.run(i))
            addAll(acquisitionRates(i))
            addAll(identifiers(i))
            addAll(dates(i, ctx.today))
            addAll(currency(i))
            addAll(direction(i, ctx))
            addAll(extraction(i))
            addAll(navComparison(i))
            ctx.matchingPayment?.let {
                add(
                    InvoiceCheck.of(
                        "grossAmount",
                        "BANK_PAYMENT_MATCHES_GROSS",
                        CheckLevel.PASSED,
                        "date" to it.bookedOn,
                        "amount" to it.amount,
                        "currency" to it.currency,
                        "transactionId" to it.transactionId,
                    ),
                )
            }
        }

    /**
     * An EU goods line is self-assessed at the Hungarian rate of its goods (Áfa tv. 82. §, 3. melléklet),
     * which the supplier's invoice does not show: the owner must give it, nothing is assumed.
     */
    private fun acquisitionRates(i: Invoice): List<InvoiceCheck> =
        i.lines.mapIndexedNotNull { index, l ->
            if (l.vatTreatment != VatTreatment.EU_GOODS_PURCHASE || l.vatRate != null) return@mapIndexedNotNull null
            InvoiceCheck.of(InvoiceFields.lineField(index, "vatRate"), "ACQUISITION_RATE_MISSING", CheckLevel.BLOCKING, "line" to l.lineNo)
        }

    private fun identifiers(i: Invoice): List<InvoiceCheck> =
        buildList {
            listOf(
                Triple("supplierTaxNumber", i.supplierTaxNumber, i.supplierCountry),
                Triple("customerTaxNumber", i.customerTaxNumber, i.customerCountry),
            ).forEach { (field, value, country) ->
                if (value.isNullOrBlank() || (country != null && country != "HU")) return@forEach
                when (IdentifierChecks.huTaxNumber(value)) {
                    IdentifierChecks.Problem.FORMAT -> {
                        add(InvoiceCheck.of(field, "HU_TAX_NUMBER_FORMAT", CheckLevel.BLOCKING, "value" to value))
                    }

                    IdentifierChecks.Problem.CHECKSUM -> {
                        add(
                            InvoiceCheck.of(
                                field,
                                "HU_TAX_NUMBER_CHECKSUM",
                                CheckLevel.BLOCKING,
                                "value" to value,
                            ),
                        )
                    }

                    null -> {
                        // A valid number.
                    }
                }
            }
            listOf(
                "supplierEuVatNumber" to i.supplierEuVatNumber,
                "customerEuVatNumber" to i.customerEuVatNumber,
            ).forEach { (field, value) ->
                if (!value.isNullOrBlank() && IdentifierChecks.euVatNumber(value) != null) {
                    add(InvoiceCheck.of(field, "EU_VAT_NUMBER_FORMAT", CheckLevel.WARNING, "value" to value))
                }
            }
        }

    private fun dates(
        i: Invoice,
        today: LocalDate,
    ): List<InvoiceCheck> =
        buildList {
            val latest = today.plusDays(1)
            listOf("issueDate" to i.issueDate, "deliveryDate" to i.deliveryDate).forEach { (field, date) ->
                if (date != null && date.isAfter(latest)) add(InvoiceCheck.of(field, "DATE_IN_FUTURE", CheckLevel.BLOCKING, "date" to date))
            }
            val issue = i.issueDate
            val delivery = i.deliveryDate
            if (issue != null && delivery != null && delivery.isAfter(issue.plusYears(1))) {
                add(
                    InvoiceCheck.of(
                        "deliveryDate",
                        "DELIVERY_LONG_AFTER_ISSUE",
                        CheckLevel.WARNING,
                        "delivery" to delivery,
                        "issue" to issue,
                    ),
                )
            }
            // A storno or modification mirrors its original (NAV EN p.177) and may repeat its due date.
            val due = i.paymentDueDate?.takeUnless { i.isChainMember }
            if (issue != null && due != null && due.isBefore(issue)) {
                add(InvoiceCheck.of("paymentDueDate", "DUE_BEFORE_ISSUE", CheckLevel.BLOCKING, "due" to due, "issue" to issue))
            }
        }

    private fun currency(i: Invoice): List<InvoiceCheck> =
        buildList {
            val code = i.currency ?: return@buildList
            val currency = InvoiceCurrencies.find(code)
            if (currency == null) {
                add(InvoiceCheck.of("currency", "CURRENCY_NOT_ISO", CheckLevel.BLOCKING, "currency" to code))
                return@buildList
            }
            val digits = currency.defaultFractionDigits
            val amounts = listOf("netAmount" to i.netAmount, "vatAmount" to i.vatAmount, "grossAmount" to i.grossAmount)
            amounts.filter { (_, a) -> a != null && a.stripTrailingZeros().scale() > digits }.forEach { (field, a) ->
                add(InvoiceCheck.of(field, "AMOUNT_PRECISION", CheckLevel.WARNING, "amount" to a, "currency" to code, "digits" to digits))
            }
            if (code == "HUF" && i.fxRate != null && i.fxRate.compareTo(BigDecimal.ONE) != 0) {
                add(InvoiceCheck.of("fxRate", "HUF_WITH_EXCHANGE_RATE", CheckLevel.WARNING, "rate" to i.fxRate))
            }
        }

    /** The owner is the buyer on an inbound invoice and the seller on an outbound one. */
    private fun direction(
        i: Invoice,
        ctx: CheckContext,
    ): List<InvoiceCheck> =
        buildList {
            if (!ctx.own.known) return@buildList

            fun isOwn(
                taxNumber: String?,
                euVat: String?,
            ) = ctx.own.isOwn(taxNumber, euVat)
            val supplierIsOwn = isOwn(i.supplierTaxNumber, i.supplierEuVatNumber)
            val customerKnown = !i.customerTaxNumber.isNullOrBlank() || !i.customerEuVatNumber.isNullOrBlank()
            val customerIsOwn = isOwn(i.customerTaxNumber, i.customerEuVatNumber)
            when (i.direction) {
                InvoiceDirection.INBOUND -> {
                    when {
                        supplierIsOwn -> {
                            add(InvoiceCheck.of("direction", "OWN_NUMBER_ON_SELLER_SIDE", CheckLevel.BLOCKING))
                        }

                        customerKnown && !customerIsOwn -> {
                            add(
                                InvoiceCheck.of(
                                    "customerTaxNumber",
                                    "NOT_ADDRESSED_TO_OWNER",
                                    CheckLevel.BLOCKING,
                                    "value" to (i.customerTaxNumber ?: i.customerEuVatNumber),
                                ),
                            )
                        }

                        !customerKnown -> {
                            add(InvoiceCheck.of("customerTaxNumber", "BUYER_TAX_NUMBER_MISSING", CheckLevel.WARNING))
                        }
                    }
                }

                InvoiceDirection.OUTBOUND -> {
                    if (!supplierIsOwn) add(InvoiceCheck.of("supplierTaxNumber", "OUTBOUND_NOT_FROM_OWNER", CheckLevel.BLOCKING))
                }
            }
        }

    private fun extraction(i: Invoice): List<InvoiceCheck> =
        buildList {
            val meta = i.extractionMeta ?: return@buildList
            val claude = i.claudeValues ?: emptyMap()
            meta.unreadable.forEach { field ->
                // A field the owner has since filled in is no longer in doubt.
                if (i.fieldSources[field] !=
                    FieldSource.OWNER
                ) {
                    add(InvoiceCheck.of(field, "UNREADABLE", CheckLevel.BLOCKING, "field" to field))
                }
            }
            meta.confidence
                .filter { (field, c) ->
                    c < LOW_CONFIDENCE && field !in meta.unreadable &&
                        i.fieldSources[field] == FieldSource.CLAUDE &&
                        claude[field] != null
                }.forEach { (field, c) ->
                    add(
                        InvoiceCheck.of(
                            field,
                            "LOW_CONFIDENCE",
                            CheckLevel.WARNING,
                            "field" to field,
                            "percent" to c.movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP),
                        ),
                    )
                }
        }

    /**
     * Where Claude read the document differently from what NAV holds: NAV's value won for the
     * amounts, dates and tax numbers (INFO); for the other fields the difference asks for a look.
     * A field the owner has since set holds neither value, so neither note applies to it.
     */
    private fun navComparison(i: Invoice): List<InvoiceCheck> =
        buildList {
            val nav = i.navValues ?: return@buildList
            val claude = i.claudeValues ?: return@buildList
            InvoiceFields.NAMES
                .filter { field -> i.fieldSources[field] != FieldSource.OWNER }
                .mapNotNull { field -> nav[field]?.let { n -> claude[field]?.let { c -> Triple(field, n, c) } } }
                .filterNot { (field, n, c) -> sameValue(field, n, c) }
                .forEach { (field, n, c) ->
                    val level = if (field in InvoiceFields.NAV_AUTHORITATIVE) CheckLevel.INFO else CheckLevel.WARNING
                    val code = if (level == CheckLevel.INFO) "NAV_VALUE_USED" else "DIFFERS_FROM_NAV"
                    if (field == InvoiceFields.LINES) {
                        val text =
                            Catalog.text(
                                "check.invoice.$code.lines",
                                "field" to field,
                                "nav" to lineTexts(n, i.currency),
                                "document" to lineTexts(c, i.currency),
                            )
                        add(InvoiceCheck(field, code, level, text))
                    } else {
                        add(InvoiceCheck.of(field, code, level, "field" to field, "nav" to n, "document" to c))
                    }
                }
        }

    /** Stored lines ([InvoiceFields.string]) in words: each line's rate, net and VAT. */
    private fun lineTexts(
        stored: String,
        currency: String?,
    ): List<Text> =
        InvoiceFields.splitLines(stored).map { (rate, net, vat) ->
            val percent =
                rate
                    ?.toBigDecimalOrNull()
                    ?.movePointRight(2)
                    ?.stripTrailingZeros()
                    ?.toPlainString()
            Catalog.text(
                if (percent == null) "check.invoice.navLine.noRate" else "check.invoice.navLine",
                "rate" to "$percent%",
                "net" to net,
                "vat" to vat,
                "currency" to currency,
            )
        }

    /** Tax numbers compare by their digits (NAV and print differ in dashes); names ignore case and spacing. */
    private fun sameValue(
        field: String,
        a: String,
        b: String,
    ): Boolean =
        when {
            field.endsWith("TaxNumber") -> {
                val x = a.filter(Char::isDigit)
                val y = b.filter(Char::isDigit)
                val base = HuTaxNumberFormat.TORZSSZAM_DIGITS
                if (x.length == base || y.length == base) x.take(base) == y.take(base) else x == y
            }

            field.endsWith("Name") -> {
                a.lowercase().filter(Char::isLetterOrDigit) == b.lowercase().filter(Char::isLetterOrDigit)
            }

            field.endsWith("EuVatNumber") -> {
                a.uppercase().filter(Char::isLetterOrDigit) == b.uppercase().filter(Char::isLetterOrDigit)
            }

            else -> {
                a.toBigDecimalOrNull()?.let { x -> b.toBigDecimalOrNull()?.let { y -> x.compareTo(y) == 0 } } ?: (a == b)
            }
        }
}

/** Whether the amounts add up: net plus VAT is gross, the lines make the header, each line's VAT is its rate times its net. */
private object SumChecks {
    fun run(i: Invoice): List<InvoiceCheck> {
        val unit = unit(i.currency)
        return listOfNotNull(header(i, unit)) + lineTotals(i, unit) + lineVat(i, unit)
    }

    /** The rounding allowed: one forint, or one hundredth of another currency. */
    private fun unit(currency: String?): BigDecimal = if (currency == null || currency == "HUF") BigDecimal.ONE else BigDecimal("0.01")

    private fun differs(
        a: BigDecimal,
        b: BigDecimal,
        tolerance: BigDecimal,
    ) = a.subtract(b).abs() > tolerance

    private fun header(
        i: Invoice,
        unit: BigDecimal,
    ): InvoiceCheck? {
        val net = i.netAmount
        val vat = i.vatAmount
        val gross = i.grossAmount
        val expected = net?.let { n -> vat?.let { v -> n + v } }
        if (expected == null || gross == null || !differs(expected, gross, unit)) return null
        return InvoiceCheck.of(
            "grossAmount",
            "NET_PLUS_VAT_NOT_GROSS",
            CheckLevel.BLOCKING,
            "net" to net,
            "vat" to vat,
            "gross" to gross,
            "currency" to i.currency,
        )
    }

    private fun lineTotals(
        i: Invoice,
        unit: BigDecimal,
    ): List<InvoiceCheck> {
        val lines = i.lines
        if (lines.isEmpty()) return emptyList()

        fun total(f: (InvoiceLine) -> BigDecimal?): BigDecimal? {
            val values = lines.map(f)
            return if (values.any { it == null }) null else values.filterNotNull().fold(BigDecimal.ZERO, BigDecimal::add)
        }
        return listOf(
            Triple("netAmount", i.netAmount, total { it.netAmount }),
            Triple("vatAmount", i.vatAmount, total { it.vatAmount }),
            Triple("grossAmount", i.grossAmount, total { it.grossAmount ?: it.netAmount?.let { n -> it.vatAmount?.let { v -> n + v } } }),
        ).filter { (_, header, sum) -> header != null && sum != null && differs(header, sum, unit) }
            .map { (field, header, sum) ->
                InvoiceCheck.of(
                    field,
                    "LINES_DO_NOT_ADD_UP",
                    CheckLevel.BLOCKING,
                    "field" to field,
                    "header" to header,
                    "lines" to sum,
                    "currency" to i.currency,
                )
            }
    }

    private fun lineVat(
        i: Invoice,
        unit: BigDecimal,
    ): List<InvoiceCheck> =
        i.lines.mapIndexedNotNull { index, l ->
            // An EU goods line's rate is the one the buyer self-assesses at (Áfa tv. 19. § a)); the supplier charged no VAT.
            if (l.vatTreatment == VatTreatment.EU_GOODS_PURCHASE) return@mapIndexedNotNull null
            val rate = l.vatRate
            val lineVat = l.vatAmount
            val expected = l.netAmount?.let { rate?.times(it) }
            if (expected == null || lineVat == null || !differs(expected, lineVat, unit)) return@mapIndexedNotNull null
            InvoiceCheck.of(
                InvoiceFields.lineField(index, "vatAmount"),
                "LINE_VAT_NOT_RATE_TIMES_NET",
                CheckLevel.BLOCKING,
                "line" to l.lineNo,
                "rate" to rate?.movePointRight(2),
                "net" to l.netAmount,
                "vat" to lineVat,
                "expected" to expected.setScale(2, java.math.RoundingMode.HALF_UP),
                "currency" to i.currency,
            )
        }
}
