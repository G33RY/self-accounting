package hu.gergoimre.selfaccounting.app.bank

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.idempotencyKey
import org.junit.jupiter.api.AfterEach
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.multipart

/**
 * The app with the deployment's account list from BANK_ACCOUNTS_FILE: the repository's example file,
 * a monthly Revolut and a quarterly BinX account. Every name, account number and id in the exports
 * here is made up.
 */
@TestPropertySource(properties = ["app.bank-accounts-file=${BinxIntegrationTest.EXAMPLE_FILE}"])
open class BinxIntegrationTest : IntegrationTest() {
    /**
     * The tests share one database with contexts that have only the built-in Revolut account; a BinX
     * import left behind would rightly stop their start (an account with imports cannot leave the list).
     */
    @AfterEach
    fun leaveNoBinxAccountBehind() = truncateAllTables()

    protected fun accountId(code: String): String =
        bankAccounts
            .list()
            .single { it.code == code }
            .id
            .toString()

    protected fun upload(
        text: String,
        code: String = BINX,
        name: String = "BinX_tranzakcio_export.csv",
    ): ResultActionsDsl =
        mockMvc.multipart("/api/v1/bank-imports") {
            idempotencyKey()
            file(MockMultipartFile("file", name, "text/csv", text.toByteArray()))
            param("accountId", accountId(code))
        }

    /** A BinX export of [start]..[end] (yyyy.MM.dd) with [rows], as the bank writes it: BOM, CRLF. */
    protected fun binxExport(
        rows: List<String>,
        start: String = "2026.10.01",
        end: String = "2026.12.26",
    ): String =
        (
            listOf(
                "Konverziós számla száma,HU00 0000 0000 0000 0000 0000 0001",
                "E-pénz rendelkezési számla száma,00000000-00000000-00000002",
                "Időszak kezdete,$start",
                "Időszak vége,$end",
                "Devizanem,HUF",
                ",",
                COLUMNS,
            ) + rows
        ).joinToString("\r\n", prefix = "﻿", postfix = "\r\n")

    companion object {
        const val EXAMPLE_FILE = "../../deploy/bank-accounts.example.json"
        const val BINX = "binx-huf"
        const val REVOLUT = "revolut-pro-huf"
        const val COLUMNS =
            "Értéknap,Könyvelés napja,Terhelés vagy jóváírás (T/J),Összeg,Tranzakció típusa,Tranzakciós kód,Partner neve," +
                "Partner bankszámlaszáma,Közlemény,Tranzakció azonosító"

        const val TOP_UP =
            "2026.10.02,2026.10.02,J,200000,Azonnali forint átutalás jóváírása,CDPT,Example Owner," +
                "HU00 0000 0000 0000 0000 0000 0009,Feltöltés,TX-0001"
        const val TRANSFER =
            "2026.10.05,2026.10.05,T,-120000,E-pénz visszaváltás azonnali forint átutalással,DMCT,Example Supplier Kft," +
                "00000000-11111111-22222222,INV-2026-001,TX-0002"
        const val FEE = "2026.10.05,2026.10.05,T,-150,Tranzakciós díj,CHRG,Tranzakciós díj,,,TX-0002"
        const val CARD = "2026.10.09,2026.10.09,T,-4990,Vásárlás kártyával,CAPA,BARION *EXAMPLESHOP,\"000000******0000 \",,TX-0003"
    }
}
