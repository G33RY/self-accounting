package hu.gergoimre.selfaccounting.core.classify

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.selfaccounting.core.bank.BinxCsv
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** BinX rows as the reader makes them, classified; every name, account and id is made up. */
class BinxClassificationTest {
    /** The 2026 rule book with a made-up VAT collection account, so the test depends on no real account number. */
    private val ruleBook =
        RuleBook.DEFAULT.forYear(2026).let { rules ->
            RuleBook(
                mapOf(
                    2026 to
                        rules.copy(navAccounts = rules.navAccounts.copy(value = rules.navAccounts.value.copy(vat = "10000000-12345678"))),
                ),
            )
        }
    private val classifier = BankTransactionClassifier(ruleBook, ownAccountNames = emptySet())

    private fun rows(vararg lines: String) =
        BinxCsv
            .parse(
                (
                    listOf(
                        "Konverziós számla száma,HU00 0000 0000 0000 0000 0000 0001",
                        "E-pénz rendelkezési számla száma,00000000-00000000-00000002",
                        "Időszak kezdete,2026.10.01",
                        "Időszak vége,2026.12.31",
                        "Devizanem,HUF",
                        ",",
                        BinxCsv.COLUMNS.joinToString(","),
                    ) + lines
                ).joinToString("\r\n"),
                CurrencyCode.of("HUF"),
            ).also { it.isBlocked shouldBe false }
            .transactions

    @Test
    fun `a BinX transfer to the VAT collection account is a VAT payment, read from the partner's account number`() {
        val payment =
            rows(
                "2026.10.20,2026.10.20,T,-36000,E-pénz visszaváltás azonnali forint átutalással,DMCT,Adóhatóság," +
                    "10000000 12345678 00000000,Q3 befizetés,TX-0100",
            ).single()

        val result = classifier.classify(payment, SupplierMemory.EMPTY)

        result.category shouldBe BankCategory.TAX_PAYMENT
        result.taxType shouldBe TaxType.VAT
        result.needsReview shouldBe false
    }

    @Test
    fun `a BinX transfer to a partner named as the VAT account is a VAT payment`() {
        val payment =
            rows(
                "2026.10.20,2026.10.20,T,-36000,E-pénz visszaváltás azonnali forint átutalással,DMCT," +
                    "NAV Általános forgalmi adó bevételi számla,,Q3 befizetés,TX-0101",
            ).single()

        classifier.classify(payment, SupplierMemory.EMPTY).taxType shouldBe TaxType.VAT
    }

    @Test
    fun `a BinX transaction fee is a bank fee, apart from the transfer it was charged on`() {
        val (transfer, fee) =
            rows(
                "2026.10.05,2026.10.05,T,-120000,E-pénz visszaváltás azonnali forint átutalással,DMCT,Example Supplier Kft," +
                    "00000000-11111111-22222222,INV-2026-001,TX-0002",
                "2026.10.05,2026.10.05,T,-150,Tranzakciós díj,CHRG,Tranzakciós díj,,,TX-0002",
            )

        classifier.classify(fee, SupplierMemory.EMPTY).category shouldBe BankCategory.BANK_FEE
        classifier.classify(transfer, SupplierMemory.EMPTY).category shouldBe BankCategory.UNKNOWN
    }
}
