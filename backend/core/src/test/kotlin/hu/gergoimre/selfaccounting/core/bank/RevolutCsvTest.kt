package hu.gergoimre.selfaccounting.core.bank

import hu.gergoimre.selfaccounting.core.hu
import hu.gergoimre.selfaccounting.core.money.bd
import hu.gergoimre.selfaccounting.core.money.huf
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

class RevolutCsvTest {
    private val header = "Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance"

    /** Same shape as a Revolut Pro export; every row is made up. */
    private val sample =
        """
        $header
        CASHBACK,Pro,2026-11-02 03:04:05,2026-11-02 03:04:05,Pro Cashback,412.37,0.00,HUF,COMPLETED,1000.00
        Deposit,Pro,2026-11-04 10:11:12,2026-11-04 10:11:13,Payment from EXAMPLE CLIENT KFT.,152400.00,0.00,HUF,COMPLETED,153400.00
        Transfer,Pro,2026-11-06 14:20:30,2026-11-06 14:20:31,To Example Bt,-12000.00,0.00,HUF,COMPLETED,141400.00
        Card Payment,Pro,2026-11-09 09:15:00,2026-11-10 11:30:45,SHOP,-6450.00,0.00,HUF,COMPLETED,134950.00
        Transfer,Pro,2026-12-14 18:22:33,2026-12-14 18:22:33,To HUF Pro,25000.00,0.00,HUF,COMPLETED,159950.00
        """.trimIndent()

    @Test
    fun `a complete export imports every booked row with its counterparty and credit time`() {
        val result = RevolutCsv.parse(sample)

        result.isBlocked shouldBe false
        result.transactions.size shouldBe 5
        val deposit = result.transactions[1]
        deposit.counterparty shouldBe "EXAMPLE CLIENT KFT."
        deposit.amount shouldBe huf("152400.00")
        deposit.bookedAt shouldBe LocalDateTime.of(2026, 11, 4, 10, 11, 13)
        result.transactions[2].counterparty shouldBe "Example Bt"
    }

    @Test
    fun `a card payment's counterparty is the merchant its description names`() {
        val text =
            """
            $header
            CARD_PAYMENT,Current,2026-11-09 09:15:00,2026-11-10 11:30:45,Examplehost.com,-6450.00,0.00,HUF,COMPLETED,93550.00
            CARD_REFUND,Current,2026-11-11 09:15:00,2026-11-11 11:30:45,Example Electronics,1200.00,0.00,HUF,COMPLETED,94750.00
            Card Payment,Pro,2026-11-09 09:15:00,2026-11-10 11:30:45,SHOP,-6450.00,0.00,HUF,COMPLETED,134950.00
            ATM,Current,2026-11-12 09:15:00,2026-11-12 11:30:45,Cash at Example Bank,-10000.00,0.00,HUF,COMPLETED,84750.00
            """.trimIndent()

        RevolutCsv.parse(text).transactions.map { it.counterparty } shouldBe listOf("Examplehost.com", "Example Electronics", "SHOP", null)
    }

    @Test
    fun `a missing row breaks the running balance and blocks the import`() {
        val withoutDeposit = sample.lines().filterNot { it.startsWith("Deposit") }.joinToString("\n")

        val result = RevolutCsv.parse(withoutDeposit)

        result.isBlocked shouldBe true
        result.issues.map { it.code } shouldContain "BALANCE_GAP"
        result.issues.forEach { it.hu() }
    }

    @Test
    fun `pending and declined rows are listed as skipped and do not break the balance chain`() {
        val text =
            sample + "\nCard Payment,Pro,2026-12-20 10:00:00,,SHOP,-500.00,0.00,HUF,PENDING," +
                "\nCard Payment,Pro,2026-12-20 11:00:00,,SHOP,-900.00,0.00,HUF,DECLINED,"

        val result = RevolutCsv.parse(text)

        result.isBlocked shouldBe false
        result.transactions.size shouldBe 5
        result.skipped.size shouldBe 2
        result.skipped.first().hu() shouldContain ". sor: PENDING SHOP \u2212500\u00A0Ft"
    }

    @Test
    fun `a quoted description with a comma is read as one field`() {
        val text =
            "$header\nCard Payment,Pro,2026-11-09 09:15:00,2026-11-10 11:30:45," +
                "\"Shop, Budapest \"\"Main\"\"\",-10.00,0.00,HUF,COMPLETED,90.00"

        RevolutCsv
            .parse(text)
            .transactions
            .single()
            .description shouldBe "Shop, Budapest \"Main\""
    }

    @Test
    fun `a byte order mark and CRLF line ends are accepted`() {
        RevolutCsv.parse("\uFEFF" + sample.replace("\n", "\r\n")).transactions.size shouldBe 5
    }

    @Test
    fun `an unknown layout is refused rather than guessed`() {
        val result = RevolutCsv.parse("Date,Description,Amount\n2026-11-01,x,1")

        result.issues.single().code shouldBe "UNKNOWN_LAYOUT"
        result.issues.single().hu() shouldContain "nem a rendszer által ismert Revolut-formátum"
    }

    @Test
    fun `an unknown state blocks the import`() {
        val result = RevolutCsv.parse("$header\nDeposit,Pro,2026-11-04 10:11:12,2026-11-04 10:11:13,x,1.00,0.00,HUF,ON_HOLD,1.00")

        result.issues.map { it.code } shouldContain "UNKNOWN_STATE"
    }
}
