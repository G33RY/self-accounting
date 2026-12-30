package hu.gergoimre.selfaccounting.core.classify

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.bank.BankFormat
import hu.gergoimre.selfaccounting.core.bank.BankTransaction
import hu.gergoimre.selfaccounting.core.rules.NavAccounts
import hu.gergoimre.selfaccounting.core.rules.RuleBook

enum class BankCategory {
    /** Consideration for our sales: átalány revenue on the credit date (Szja tv. 9. § (2) a)). */
    REVENUE,

    /** Money moved between the owner's own accounts or currencies. */
    OWN_TRANSFER,

    /** Payment of a tax to NAV or the municipality; see [BankClassification.taxType]. */
    TAX_PAYMENT,
    BUSINESS_EXPENSE,
    BANK_FEE,

    /** Card cashback; whether it is revenue is not settled in the research, so the owner decides once. */
    CASHBACK,
    PRIVATE,
    UNKNOWN,
}

enum class TaxType {
    VAT,
    SZJA,
    TB,
    SZOCHO,
    HIPA,
    ;

    /** The tax's name in texts ("VAT payment", "ÁFA-befizetés"); English names it in English, the abbreviation in brackets. */
    val label: Text
        get() =
            when (this) {
                VAT -> Template("taxType.VAT", "VAT")
                SZJA -> Template("taxType.SZJA", "Personal income tax (SZJA)")
                TB -> Template("taxType.TB", "Social security (TB)")
                SZOCHO -> Template("taxType.SZOCHO", "Social contribution tax (szocho)")
                HIPA -> Template("taxType.HIPA", "Local business tax (HIPA)")
            }.text()
}

data class BankClassification(
    val transaction: BankTransaction,
    val category: BankCategory,
    val taxType: TaxType?,
    /** The rule that decided, shown to the owner. */
    val basis: Text,
    /** The owner must answer (stored as a [SupplierDecision] for the row's key) before this row is final. */
    val needsReview: Boolean,
    val issues: List<Issue>,
) {
    val isCredit: Boolean get() = transaction.amount.isPositive
}

/**
 * Sorts bank rows into [BankCategory] with deterministic rules first (exchange, fees, tax payments
 * recognised by the NAV account name or number, cashback, own accounts), then the owner's
 * [SupplierMemory], then the partners of outbound invoices. Incoming money nobody recognised is never
 * assumed not to be revenue: it blocks until the owner says whether it is. The owner is never asked
 * whether something is private or business use: every invoice and expense is business use.
 */
class BankTransactionClassifier(
    private val ruleBook: RuleBook,
    /** Names of the owner's own accounts as the bank shows them, e.g. "HUF Pro". */
    ownAccountNames: Set<String>,
) {
    private val ownAccounts = ownAccountNames.map(NameKey::of).toSet()

    /** Keywords of the NAV collection account names (2665 útmutató §6, NAV 03 füzet), accent-folded. */
    private val taxKeywords =
        listOf(
            TaxType.VAT to listOf("ALTALANOS FORGALMI ADO", "AFA"),
            TaxType.SZJA to listOf("SZEMELYI JOVEDELEMADO", "SZJA"),
            TaxType.TB to listOf("TARSADALOMBIZTOSITASI JARULEK", "TB JARULEK"),
            TaxType.SZOCHO to listOf("SZOCIALIS HOZZAJARULASI ADO", "SZOCHO"),
        )
    private val hipaKeywords = listOf("IPARUZESI ADO", "HIPA")

    /**
     * @param knownCustomers names of customers on our outbound invoices; a payment from one of them is
     * revenue evidence (the invoice match then confirms it).
     * @param partnerId the partner the owner chose for the row: its decisions apply, whatever the row's names say.
     */
    fun classify(
        transaction: BankTransaction,
        memory: SupplierMemory,
        knownCustomers: Set<String> = emptySet(),
        partnerId: String? = null,
    ): BankClassification {
        val type = NameKey.fold(transaction.type).replace(" ", "")
        val text = " ${NameKey.fold(transaction.description)} "
        val decision = memory.find(PartnerKeys.forBank(transaction, partnerId))
        return zeroAmount(transaction)
            ?: exchange(transaction, type)
            ?: taxPayment(transaction, text)
            ?: bankFee(transaction, text)
            ?: cashback(transaction, type, text, decision)
            ?: ownTransfer(transaction)
            ?: decision?.let { ownerAnswer(transaction, it) }
            ?: customerPayment(transaction, memory, knownCustomers)
            ?: unrecognised(transaction)
    }

    private fun zeroAmount(transaction: BankTransaction): BankClassification? =
        if (transaction.amount.isZero) {
            review(
                transaction,
                Template("issue.ZERO_AMOUNT", "Bank row with zero amount: '{description}'").issue(
                    blocking = false,
                    "description" to transaction.description,
                ),
            )
        } else {
            null
        }

    private fun exchange(
        transaction: BankTransaction,
        type: String,
    ): BankClassification? =
        if (type == "EXCHANGE") {
            decided(
                transaction,
                BankCategory.OWN_TRANSFER,
                Template("bank.basis.exchange", "currency exchange between own pockets").text(),
            )
        } else {
            null
        }

    private fun bankFee(
        transaction: BankTransaction,
        text: String,
    ): BankClassification? {
        val outgoingFeeWithoutPartner = !transaction.amount.isPositive && transaction.counterparty == null && " FEE " in text
        val feeType = BankFormat.of(transaction.bank)?.isFee(transaction.type) == true
        if (!feeType && !outgoingFeeWithoutPartner) return null
        return decided(
            transaction,
            BankCategory.BANK_FEE,
            Template("bank.basis.fee", "bank fee (type {type})").text("type" to transaction.type),
        )
    }

    private fun cashback(
        transaction: BankTransaction,
        type: String,
        text: String,
        decision: SupplierDecision?,
    ): BankClassification? {
        if (type != "CASHBACK" && "CASHBACK" !in text) return null
        return decision?.let { ownerAnswer(transaction, it) } ?: review(
            transaction,
            Template(
                "issue.CASHBACK_TREATMENT_UNKNOWN",
                "Cashback {amount#money:currency} ('{description}'): is it revenue? Not settled in the research; decide once",
            ).issue(blocking = true, amountParams(transaction) + ("description" to transaction.description)),
            category = BankCategory.CASHBACK,
        )
    }

    private fun ownTransfer(transaction: BankTransaction): BankClassification? {
        val counterpartyKey = transaction.counterparty?.let(NameKey::of)
        if (counterpartyKey == null || counterpartyKey !in ownAccounts) return null
        return decided(
            transaction,
            BankCategory.OWN_TRANSFER,
            Template(
                "bank.basis.ownAccount",
                "transfer with the owner's own account '{account}'",
            ).text("account" to transaction.counterparty),
        )
    }

    private fun customerPayment(
        transaction: BankTransaction,
        memory: SupplierMemory,
        knownCustomers: Set<String>,
    ): BankClassification? {
        val counterpartyKey = transaction.counterparty?.let(NameKey::of) ?: return null
        val customers = knownCustomers.map { memory.canonicalName(NameKey.of(it)) }.toSet()
        if (!transaction.amount.isPositive || memory.canonicalName(counterpartyKey) !in customers) return null
        return decided(
            transaction,
            BankCategory.REVENUE,
            Template(
                "bank.basis.customer",
                "payment from '{counterparty}', a customer on our outbound invoices",
            ).text("counterparty" to transaction.counterparty),
        )
    }

    /** Incoming money nobody recognised blocks; an unknown outgoing row is only shown. */
    private fun unrecognised(transaction: BankTransaction): BankClassification {
        val partner = transaction.counterparty ?: transaction.description
        return if (transaction.amount.isPositive) {
            review(
                transaction,
                Template(
                    "issue.UNKNOWN_INCOMING",
                    "Incoming {amount#money:currency} from '{partner}' on {date}: is this revenue? " +
                        "Unknown incoming money may be revenue, so the quarter waits for the answer",
                ).issue(
                    blocking = true,
                    amountParams(transaction) + listOf("partner" to partner, "date" to transaction.bookedAt.toLocalDate()),
                ),
            )
        } else {
            review(
                transaction,
                Template(
                    "issue.UNKNOWN_OUTGOING",
                    "Outgoing {amount#money:currency} to '{partner}' is not categorised; it does not affect the returns",
                ).issue(blocking = false, amountParams(transaction) + ("partner" to partner)),
            )
        }
    }

    private fun amountParams(transaction: BankTransaction): List<Pair<String, Any>> =
        listOf("amount" to transaction.amount, "currency" to transaction.currency)

    /**
     * A tax payment is recognised from where the money went: a NAV collection account's number in the
     * description or the partner's account (BinX prints it), or NAV and the tax named in the description
     * or the partner's name.
     */
    private fun taxPayment(
        transaction: BankTransaction,
        description: String,
    ): BankClassification? {
        val text = description + transaction.counterparty?.let { "${NameKey.fold(it)} " }.orEmpty()
        val accountType =
            navAccountsFor(transaction)?.let { accounts ->
                listOfNotNull(
                    transaction.description,
                    transaction.counterpartyAccount,
                ).firstNotNullOfOrNull { accountTaxType(accounts, it) }
            }
        val navNamed = " NAV " in text
        val keywordType = taxKeywords.firstOrNull { (_, words) -> words.any { " $it " in text } }?.first
        val hipa = hipaKeywords.any { " $it " in text }
        val taxType =
            accountType ?: when {
                navNamed && keywordType != null -> keywordType
                hipa -> TaxType.HIPA
                else -> null
            }
        if (taxType == null) {
            return if (navNamed) {
                review(
                    transaction,
                    Template("issue.NAV_TAX_TYPE_UNKNOWN", "Payment '{description}' involves NAV but the tax type is not recognised")
                        .issue(blocking = transaction.amount.isPositive, "description" to transaction.description),
                )
            } else {
                null
            }
        }
        if (transaction.amount.isPositive) {
            return review(
                transaction,
                Template(
                    "issue.TAX_REFUND",
                    "Incoming {amount#money:currency} from a tax account, {taxType}: a refund? Confirm it is not revenue",
                ).issue(blocking = true, "amount" to transaction.amount, "currency" to transaction.currency, "taxType" to taxType.label),
            )
        }
        val basis =
            if (accountType != null) {
                Template(
                    "bank.basis.taxPayment.account",
                    "{taxType} payment (NAV account number in the description)",
                ).text("taxType" to taxType.label)
            } else {
                Template(
                    "bank.basis.taxPayment.name",
                    "{taxType} payment (tax account name in the description)",
                ).text("taxType" to taxType.label)
            }
        return BankClassification(transaction, BankCategory.TAX_PAYMENT, taxType, basis, false, emptyList())
    }

    private fun navAccountsFor(transaction: BankTransaction): NavAccounts? {
        val year = transaction.bookedAt.year
        return if (ruleBook.has(year)) ruleBook.forYear(year).navAccounts.value else null
    }

    /** NAV account numbers compared digit by digit, so "10032000-01076868" and "10032000 01076868" both match. */
    private fun accountTaxType(
        accounts: NavAccounts,
        description: String,
    ): TaxType? {
        val digits = description.filter(Char::isDigit)
        if (digits.length < BANK_ACCOUNT_DIGITS) return null

        fun has(account: String) = account.filter(Char::isDigit) in digits
        return when {
            has(accounts.vat) -> TaxType.VAT
            has(accounts.personalIncomeTax) -> TaxType.SZJA
            has(accounts.socialSecurityContribution) -> TaxType.TB
            has(accounts.socialContributionTax) -> TaxType.SZOCHO
            else -> null
        }
    }

    /** The row as the owner's stored [decision] classifies it; null when the decision names no bank category. */
    private fun ownerAnswer(
        transaction: BankTransaction,
        decision: SupplierDecision,
    ): BankClassification? {
        val category = decision.bankCategory ?: return null
        val credit = transaction.amount.isPositive
        val directionOk =
            when (category) {
                BankCategory.REVENUE -> credit
                BankCategory.BUSINESS_EXPENSE, BankCategory.BANK_FEE, BankCategory.TAX_PAYMENT -> !credit
                else -> true
            }
        if (!directionOk) {
            val template =
                if (credit) {
                    Template(
                        "issue.DECISION_DIRECTION_MISMATCH.incoming",
                        "{decision} says {category}, but this row is incoming {amount#money:currency} (a refund?)",
                    )
                } else {
                    Template(
                        "issue.DECISION_DIRECTION_MISMATCH.outgoing",
                        "{decision} says {category}, but this row is outgoing {amount#money:currency} (a refund?)",
                    )
                }
            return review(
                transaction,
                template.issue(
                    blocking = credit,
                    "decision" to decision.describe(),
                    "category" to category,
                    "amount" to transaction.amount,
                    "currency" to transaction.currency,
                ),
            )
        }
        if (category == BankCategory.TAX_PAYMENT) {
            return review(
                transaction,
                Template("issue.TAX_TYPE_UNKNOWN", "{decision} says tax payment, but the tax type is not in the description")
                    .issue(blocking = false, "decision" to decision.describe()),
            )
        }
        return decided(transaction, category, decision.describe())
    }

    private fun decided(
        transaction: BankTransaction,
        category: BankCategory,
        basis: Text,
    ) = BankClassification(transaction, category, null, basis, false, emptyList())

    /** A row the owner must answer; the question is its [issue], also shown as the basis. */
    private fun review(
        transaction: BankTransaction,
        issue: Issue,
        category: BankCategory = BankCategory.UNKNOWN,
    ) = BankClassification(transaction, category, null, issue.asText(), true, listOf(issue))

    private companion object {
        /** A Hungarian bank account number (pénzforgalmi jelzőszám) of two 8-digit groups, as every NAV account is. */
        const val BANK_ACCOUNT_DIGITS = 16
    }
}
