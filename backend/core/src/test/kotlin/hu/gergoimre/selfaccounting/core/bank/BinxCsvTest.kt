package hu.gergoimre.selfaccounting.core.bank

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.selfaccounting.core.hu
import hu.gergoimre.selfaccounting.core.money.huf
import hu.gergoimre.selfaccounting.core.time.DateRange
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** The BinX "Tranzakció export" layout; every name, account number and id here is made up. */
class BinxCsvTest {
    private val huf = CurrencyCode.of("HUF")

    private fun export(
        rows: List<String>,
        start: String = "2026.10.01",
        end: String = "2026.12.31",
        currency: String = "HUF",
        columns: String = COLUMNS,
    ): String =
        (
            listOf(
                "Konverziós számla száma,HU00 0000 0000 0000 0000 0000 0001",
                "E-pénz rendelkezési számla száma,00000000-00000000-00000002",
                "Időszak kezdete,$start",
                "Időszak vége,$end",
                "Devizanem,$currency",
                ",",
                columns,
            ) + rows
        ).joinToString("\r\n", prefix = "﻿", postfix = "\r\n")

    private val topUp =
        "2026.10.02,2026.10.02,J,200000,Azonnali forint átutalás jóváírása,CDPT,Example Owner," +
            "HU00 0000 0000 0000 0000 0000 0009,Feltöltés,TX-0001"
    private val transfer =
        "2026.10.05,2026.10.05,T,-120000,E-pénz visszaváltás azonnali forint átutalással,DMCT,Example Supplier Kft," +
            "00000000-11111111-22222222,INV-2026-001,TX-0002"
    private val fee = "2026.10.05,2026.10.05,T,-150,Tranzakciós díj,CHRG,Tranzakciós díj,,,TX-0002"
    private val card = "2026.10.09,2026.10.09,T,-4990,Vásárlás kártyával,CAPA,BARION *EXAMPLESHOP,\"000000******0000 \",,TX-0003"

    @Test
    fun `an export with a top-up, a transfer, its fee and a card purchase imports every row signed, without a fee of its own`() {
        val result = BinxCsv.parse(export(listOf(topUp, transfer, fee, card)), huf)

        result.isBlocked shouldBe false
        result.period shouldBe DateRange(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31))
        result.transactions.map { it.type } shouldBe listOf("CDPT", "DMCT", "CHRG", "CAPA")
        result.transactions.map { it.amount } shouldBe listOf(huf("200000"), huf("-120000"), huf("-150"), huf("-4990"))
        result.transactions.forEach {
            it.bank shouldBe "BinX"
            it.account shouldBe "HU00 0000 0000 0000 0000 0000 0001"
            it.fee shouldBe huf("0")
            it.balance shouldBe null
        }

        val (top, out, charge) = result.transactions
        val purchase = result.transactions[3]
        top.bookedAt shouldBe LocalDateTime.of(2026, 10, 2, 0, 0)
        top.startedAt shouldBe LocalDateTime.of(2026, 10, 2, 0, 0)
        top.counterparty shouldBe "Example Owner"
        top.description shouldBe "Feltöltés"
        out.counterparty shouldBe "Example Supplier Kft"
        out.counterpartyAccount shouldBe "00000000-11111111-22222222"
        out.bankReference shouldBe "TX-0002"
        charge.counterparty shouldBe null
        charge.counterpartyAccount shouldBe null
        charge.description shouldBe "Tranzakciós díj"
        purchase.counterparty shouldBe "BARION *EXAMPLESHOP"
        purchase.counterpartyAccount shouldBe null
        purchase.description shouldBe "Vásárlás kártyával"
    }

    @Test
    fun `a transfer and its fee sharing one id are two transactions`() {
        val result = BinxCsv.parse(export(listOf(transfer, fee)), huf)

        result.isBlocked shouldBe false
        result.transactions.size shouldBe 2
        result.transactions[0].dedupeKey shouldNotBe result.transactions[1].dedupeKey
        result.transactions[0].dedupeKey shouldBe "BinX|TX-0002|DMCT|-120000|HUF"
    }

    @Test
    fun `an export with no rows imports and carries its period`() {
        val result = BinxCsv.parse(export(emptyList(), start = "2026.07.01", end = "2026.09.30"), huf)

        result.isBlocked shouldBe false
        result.transactions shouldBe emptyList()
        result.period shouldBe DateRange(LocalDate.of(2026, 7, 1), LocalDate.of(2026, 9, 30))
    }

    @Test
    fun `an unknown transaction code blocks the import, naming the line and the code`() {
        val result = BinxCsv.parse(export(listOf(topUp, "2026.10.06,2026.10.06,T,-500,Valami új,XXXX,Example Kft,,,TX-0009")), huf)

        blocked(result, "UNKNOWN_TRANSACTION_CODE").message shouldContain "Line 9"
        blocked(result, "UNKNOWN_TRANSACTION_CODE").message shouldContain "XXXX"
    }

    @Test
    fun `a changed column header blocks the import as an unknown layout`() {
        val renamed = COLUMNS.replace("Közlemény", "Megjegyzés")

        blocked(BinxCsv.parse(export(listOf(topUp), columns = renamed), huf), "UNKNOWN_LAYOUT").message shouldContain "BinX"
    }

    @Test
    fun `a changed key line or a missing separator blocks the import as an unknown layout`() {
        val renamedKey = export(listOf(topUp)).replace("Devizanem,", "Pénznem,")
        val noSeparator = export(listOf(topUp)).replace("\r\n,\r\n", "\r\n")

        blocked(BinxCsv.parse(renamedKey, huf), "UNKNOWN_LAYOUT")
        blocked(BinxCsv.parse(noSeparator, huf), "UNKNOWN_LAYOUT")
    }

    @Test
    fun `a Revolut statement uploaded to the BinX account is an unknown layout`() {
        val revolut =
            "Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance\n" +
                "Transfer,Pro,2026-11-06 14:20:30,2026-11-06 14:20:31,To Example Bt,-12000.00,0.00,HUF,COMPLETED,141400.00\n"

        blocked(BinxCsv.parse(revolut, huf), "UNKNOWN_LAYOUT").message shouldContain "BinX"
    }

    @Test
    fun `a row booked outside the export's period blocks the import`() {
        val late = "2027.01.02,2027.01.02,T,-1000,Vásárlás kártyával,CAPA,BARION *EXAMPLESHOP,\"000000******0000 \",,TX-0010"

        blocked(BinxCsv.parse(export(listOf(topUp, late)), huf), "ROW_OUTSIDE_PERIOD").message shouldContain "Line 9"
    }

    @Test
    fun `an amount whose sign disagrees with the debit or credit mark blocks the import`() {
        val wrongSign = transfer.replace(",T,-120000,", ",T,120000,")

        blocked(BinxCsv.parse(export(listOf(wrongSign)), huf), "ROW_SIGN_MISMATCH").message shouldContain "Line 8"
    }

    @Test
    fun `an export in another currency than the account's blocks the import`() {
        blocked(BinxCsv.parse(export(listOf(topUp), currency = "EUR"), huf), "STATEMENT_CURRENCY_MISMATCH").message shouldContain "EUR"
    }

    @Test
    fun `the same row twice in one export blocks the import`() {
        blocked(BinxCsv.parse(export(listOf(topUp, topUp)), huf), "DUPLICATE_ROW").message shouldContain "Line 9"
    }

    @Test
    fun `a row without a transaction id, a fractional amount or a short row blocks the import`() {
        blocked(BinxCsv.parse(export(listOf(topUp.removeSuffix("TX-0001"))), huf), "ROW_UNREADABLE")
        blocked(BinxCsv.parse(export(listOf(topUp.replace(",200000,", ",200000.50,"))), huf), "ROW_UNREADABLE")
        blocked(BinxCsv.parse(export(listOf(topUp.substringBeforeLast(","))), huf), "ROW_SHAPE")
    }

    @Test
    fun `a period whose end is before its start blocks the import`() {
        blocked(BinxCsv.parse(export(listOf(), start = "2026.12.31", end = "2026.10.01"), huf), "UNKNOWN_LAYOUT")
    }

    private fun blocked(
        result: StatementImport,
        code: String,
    ): hu.gergoimre.selfaccounting.core.Issue {
        result.isBlocked shouldBe true
        result.issues.map { it.code } shouldContain code
        result.issues.forEach { it.hu() }
        return result.issues.first { it.code == code }
    }

    private companion object {
        const val COLUMNS =
            "Értéknap,Könyvelés napja,Terhelés vagy jóváírás (T/J),Összeg,Tranzakció típusa,Tranzakciós kód,Partner neve," +
                "Partner bankszámlaszáma,Közlemény,Tranzakció azonosító"
    }
}
