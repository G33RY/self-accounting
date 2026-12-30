package hu.gergoimre.selfaccounting.core.bank

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.selfaccounting.core.classify.NameKey

/**
 * The banks whose exports this app reads, by the `bank` name an account is configured with. Each
 * owns its reader and what its movement types mean: which rows are card payments (their counterparty
 * is a merchant) and which are the bank's own fees.
 */
enum class BankFormat(
    val bank: String,
) {
    REVOLUT(RevolutCsv.BANK) {
        override fun parse(
            text: String,
            accountCurrency: CurrencyCode,
        ): StatementImport = RevolutCsv.parse(text)

        override fun isCard(type: String): Boolean = RevolutCsv.isCard(type)

        override fun isFee(type: String): Boolean = NameKey.fold(type).replace(" ", "") == "FEE"
    },
    BINX(BinxCsv.BANK) {
        override fun parse(
            text: String,
            accountCurrency: CurrencyCode,
        ): StatementImport = BinxCsv.parse(text, accountCurrency)

        override fun isCard(type: String): Boolean = type == BinxCsv.CARD

        override fun isFee(type: String): Boolean = type == BinxCsv.FEE
    }, ;

    /** Reads an export of an account in [accountCurrency]. */
    abstract fun parse(
        text: String,
        accountCurrency: CurrencyCode,
    ): StatementImport

    abstract fun isCard(type: String): Boolean

    abstract fun isFee(type: String): Boolean

    companion object {
        /** The format of [bank]; null for a bank this app cannot read. */
        fun of(bank: String): BankFormat? = entries.firstOrNull { it.bank == bank }
    }
}
