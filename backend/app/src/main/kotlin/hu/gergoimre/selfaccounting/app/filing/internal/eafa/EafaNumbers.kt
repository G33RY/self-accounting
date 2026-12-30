package hu.gergoimre.selfaccounting.app.filing.internal.eafa

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.toWholeThousandForint
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import java.math.BigDecimal

// What the analytics (EafaDocumentBuilder) and the A60 (EafaStatementBuilder) write the same way.

/** The digits of a Hungarian törzsszám, the first part of the adószám. */
internal const val TORZSSZAM_DIGITS = 8

/** The VAT lines that have an EU partner on the A60. */
internal val EU_LINES = setOf(VatTreatment.EU_B2B_SERVICE_SALE, VatTreatment.EU_SERVICE_PURCHASE, VatTreatment.EU_GOODS_PURCHASE)

/** An amount in whole thousand forints, as NAV's figures are (spec p. 71). */
internal fun thousands(money: Money): BigDecimal = money.toWholeThousandForint().amountInUnitsOf(Forint.THOUSAND)

/** A community VAT number as NAV reads it: no spaces, upper case; null when empty. */
internal fun normalizedEuVatNumber(euVatNumber: String?): String? = euVatNumber?.replace(" ", "")?.uppercase()?.takeIf { it.isNotEmpty() }
