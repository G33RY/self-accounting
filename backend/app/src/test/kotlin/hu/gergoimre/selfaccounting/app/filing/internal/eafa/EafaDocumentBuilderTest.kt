package hu.gergoimre.selfaccounting.app.filing.internal.eafa

import hu.gergoimre.selfaccounting.app.filing.api.A60LineSnapshot
import hu.gergoimre.selfaccounting.app.filing.api.VatResultSnapshot
import hu.gergoimre.selfaccounting.app.filing.api.VatRowSnapshot
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.profile.VatStatus
import hu.gergoimre.selfaccounting.core.time.DateRange
import hu.gergoimre.selfaccounting.core.vat.A60Sheet
import hu.gergoimre.selfaccounting.core.vat.VatLine
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import hu.gergoimre.selfaccounting.nav.eafa.DeclarationSummaryFigures
import hu.gergoimre.selfaccounting.nav.eafa.declaration.ModificationReference
import hu.gergoimre.selfaccounting.nav.eafa.declaration.PartnerStatus
import hu.gergoimre.selfaccounting.nav.eafa.declaration.PositionType
import hu.gergoimre.selfaccounting.nav.eafa.declaration.StatementCategory
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/**
 * The eÁFA documents built from an approved VAT return: the coding of each case follows the table in
 * docs/eafa-m2m.md ("Esetek"), and what goes to NAV must add up to the rows the owner approved.
 */
class EafaDocumentBuilderTest {
    private val start = LocalDate.of(2027, 3, 1)
    private val end = LocalDate.of(2027, 3, 31)
    private val sale = UUID.fromString("00000000-0000-7000-8000-000000000001")
    private val euSale = UUID.fromString("00000000-0000-7000-8000-000000000002")
    private val irish = UUID.fromString("00000000-0000-7000-8000-000000000003")
    private val phone = UUID.fromString("00000000-0000-7000-8000-000000000004")
    private val aam = UUID.fromString("00000000-0000-7000-8000-000000000005")

    private val documents =
        mapOf(
            InvoiceId(sale) to SourceDocument("EX-2027-0001", LocalDate.of(2027, 3, 10), "Example Kft", "87654321-2-41"),
            InvoiceId(euSale) to SourceDocument("EX-2027-0002", LocalDate.of(2027, 3, 12), "Example GmbH", null),
            InvoiceId(irish) to SourceDocument("IE-INV-0001", LocalDate.of(2027, 3, 31), "Example Ireland Ltd", null),
            InvoiceId(phone) to SourceDocument("SZ-2027-0100", LocalDate.of(2027, 3, 5), "Example Bt", "11223344-2-13"),
            InvoiceId(aam) to SourceDocument("AAM-0007", LocalDate.of(2027, 3, 6), "Example Egyéni Vállalkozó", "55667788-1-33"),
        )

    /** A VAT line of [invoiceLine], written as "<invoice id>/<line number>". */
    private fun line(
        invoiceLine: String,
        treatment: VatTreatment,
        net: Long,
        vat: Long = 0,
        rate: String = "0.27",
        euVat: String? = null,
        share: String = "1",
    ) = VatLine(
        "invoice:$invoiceLine",
        LocalDate.of(2027, 3, 15),
        treatment,
        Forint.of(net),
        BigDecimal(rate),
        Forint.of(vat),
        euVat,
        BigDecimal(share),
    )

    private val lines =
        listOf(
            line("$sale/1", VatTreatment.DOMESTIC_SALE, 400_000, 108_000),
            line("$euSale/1", VatTreatment.EU_B2B_SERVICE_SALE, 300_000, rate = "0", euVat = "DE 123456789"),
            line("$irish/1", VatTreatment.EU_SERVICE_PURCHASE, 50_000, euVat = "IE1234567X"),
            line("$phone/1", VatTreatment.DOMESTIC_PURCHASE, 100_000, 27_000),
            line("$phone/2", VatTreatment.DOMESTIC_PURCHASE, 20_000, 5_400, share = "0.5"),
            line("$aam/1", VatTreatment.NO_VAT_PURCHASE, 15_000, rate = "0"),
        )

    /** The rows the engine stores for [lines], in thousand forints: 07 108, 18 14 (13.5), 66 30 (27 + 2.7), 67 14. */
    private fun approved(
        rows: Map<String, Pair<Long, Long>> =
            mapOf(
                "07" to (400L to 108L),
                "18" to (50L to 14L),
                "66" to (120L to 30L),
                "67" to (50L to 14L),
                "91" to (300L to 0L),
                "92" to (300L to 0L),
                "36" to (450L to 122L),
                "76" to (170L to 44L),
                "82" to (0L to 0L),
                "83" to (0L to 78L),
                "84" to (0L to 78L),
                "86" to (0L to 0L),
            ),
        a60: List<A60LineSnapshot> =
            listOf(
                A60LineSnapshot(A60Sheet.SERVICES_SUPPLIED, "DE123456789", BigDecimal(300_000)),
                A60LineSnapshot(A60Sheet.SERVICES_RECEIVED, "IE1234567X", BigDecimal(50_000)),
            ),
        status: VatStatus = VatStatus.STANDARD,
    ) = ApprovedReturn(
        start,
        end,
        documents.keys.toList(),
        VatResultSnapshot(
            DateRange(start, end),
            status,
            rows.mapValues { (code, v) -> VatRowSnapshot(code, BigDecimal(v.first), BigDecimal(v.second)) },
            a60,
            BigDecimal(78),
            BigDecimal.ZERO,
            true,
            a60.isNotEmpty(),
            false,
            emptyList(),
        ),
    )

    private val owner = StatementFiler("HU12345678", "12345678-2-42", "8123456789", null, null)

    private fun build(
        approved: ApprovedReturn = approved(),
        vatLines: List<VatLine> = lines,
        current: List<InvoiceId> = documents.keys.toList(),
        filer: StatementFiler = owner,
    ) = EafaDocumentBuilder.build(
        EafaSource(approved, vatLines, current, documents, emptyList()),
        VatHeaderPlan("12345678", "MONTHLY", 1, "BASE"),
        filer,
    )

    @Test
    fun `each case gets the coding of the table in docs eafa-m2m`() {
        val draft = build()

        draft.issues.shouldBeEmpty()
        val items = draft.vat.shouldNotBeNull().items
        items.map { it.sourceDocumentId to it.standardTaxCode } shouldBe
            listOf(
                "EX-2027-0001" to "MP07",
                "EX-2027-0002" to "DH91 DH92",
                "IE-INV-0001" to "MP18 MD67",
                "SZ-2027-0100" to "MD66",
                "SZ-2027-0100" to "MD66",
                "AAM-0007" to "KL V00",
            )
        items[0].partner.status shouldBe PartnerStatus.DOMESTIC
        items[0].partner.taxNumber shouldBe "87654321"
        items[1].partner.communityVatNumber shouldBe "DE123456789"
        items[2].positions.map { it.type to it.amount.toLong() } shouldBe
            listOf(PositionType.PAYABLE to 13_500L, PositionType.DEDUCTIBLE to 13_500L)
        items[3]
            .positions
            .single()
            .deductionAmount
            .shouldBeNull()
        // A limited deduction goes on its own line, with the share and the deducted amount (spec pp. 67-69).
        items[4].positions.single().let {
            it.amount.toLong() shouldBe 5_400L
            it.deductionRate shouldBe BigDecimal("0.5")
            it.deductionAmount?.toLong() shouldBe 2_700L
        }
        items[5].positions.single().let { (it.type to it.amount.toLong()) shouldBe (PositionType.DEDUCTIBLE to 0L) }
        draft.vat.summary shouldBe DeclarationSummaryFigures(null, 78, 78, null, null)
    }

    @Test
    fun `the A60 carries the approved partner lines in thousand forints`() {
        val a60 = build().a60.shouldNotBeNull()

        a60.servicesSupplied.map { Triple(it.countryCode, it.vatNumber, it.valueThousands) } shouldBe
            listOf(Triple("DE", "123456789", 300L))
        a60.servicesReceived.map { Triple(it.countryCode, it.vatNumber, it.valueThousands) } shouldBe listOf(Triple("IE", "1234567X", 50L))
        a60.header.vatIdentificationNumber shouldBe "12345678"
    }

    @Test
    fun `analytics that do not add up to the approved rows block and build nothing`() {
        // The owner approved 109 thousand on row 07; the invoices now add up to 108.
        val rows = approved().vat.rows.mapValues { (code, row) -> row.base.toLong() to if (code == "07") 109L else row.tax.toLong() }

        val draft = build(approved(rows = rows))

        draft.vat.shouldBeNull()
        draft.issues.map { it.code } shouldContain "EAFA_ROW_MISMATCH"
        draft.issues.all { it.blocking } shouldBe true
    }

    @Test
    fun `A60 lines that differ from the approved ones block`() {
        val changed = approved(a60 = listOf(A60LineSnapshot(A60Sheet.SERVICES_SUPPLIED, "DE123456789", BigDecimal(310_000))))

        build(changed).issues.map { it.code } shouldContain "EAFA_A60_MISMATCH"
    }

    @Test
    fun `a changed invoice set blocks`() {
        build(current = documents.keys.drop(1)).issues.map { it.code } shouldContain "EAFA_INPUTS_CHANGED"
    }

    @Test
    fun `a case without a row in the table blocks`() {
        val reduced = lines + line("$sale/2", VatTreatment.DOMESTIC_SALE, 1_000, 50, rate = "0.05")

        build(vatLines = reduced).issues.map { it.code } shouldContain "EAFA_NO_TABLE_ROW"
    }

    @Test
    fun `an invoice without its number blocks`() {
        val draft =
            EafaDocumentBuilder.build(
                EafaSource(
                    approved(),
                    lines,
                    documents.keys.toList(),
                    documents + (InvoiceId(sale) to SourceDocument(null, null, "Example Kft", "87654321")),
                    emptyList(),
                ),
                VatHeaderPlan("12345678", "MONTHLY", 1, "BASE"),
                owner,
            )

        draft.issues.map { it.code } shouldContain "EAFA_SOURCE_DOCUMENT_INCOMPLETE"
    }

    @Test
    fun `a sole trader's A60 needs their name, which the app does not hold`() {
        val soleTrader = owner.copy(ownEuVatNumber = "HU68123456", taxNumber = "68123456-1-42")

        build(filer = soleTrader).issues.map { it.code } shouldContain "EAFA_A60_NAME_MISSING"
        build(filer = soleTrader.copy(taxId = "")).issues.map { it.code } shouldContain "EAFA_A60_TAX_ID_MISSING"
    }

    /** One 27% EU goods acquisition of 100 000 Ft from [euSale]'s supplier, as the engine stores it. */
    private val goodsReturn =
        approved(
            rows =
                mapOf(
                    "14" to (100L to 27L),
                    "69" to (100L to 27L),
                    "36" to (100L to 27L),
                    "76" to (100L to 27L),
                    "82" to (0L to 0L),
                    "83" to (0L to 0L),
                    "84" to (0L to 0L),
                    "86" to (0L to 0L),
                ),
            a60 = listOf(A60LineSnapshot(A60Sheet.GOODS_ACQUIRED, "DE123456789", BigDecimal(100_000))),
        )
    private val goodsLine = line("$euSale/1", VatTreatment.EU_GOODS_PURCHASE, 100_000, euVat = "DE 123456789")

    @Test
    fun `an EU goods acquisition at 27 percent is coded MP14 MD69, payable in row 14 and deductible in row 69`() {
        // Spec 2.4 codes a 27% intra-Community acquisition (of a car) "MP14 MD69". The A60 that goes with it
        // blocks the submission (next test), so the coding is checked on its own.
        EafaCases.coding(goodsLine, hasDomesticTaxNumber = false) shouldBe
            EafaCases.Coded.As(EafaCoding("MP14 MD69", payableRow = "14", deductibleRow = "69"))
        EafaCases.coding(goodsLine.copy(rate = BigDecimal("0.18")), hasDomesticTaxNumber = false) shouldBe EafaCases.Coded.NoRow
    }

    @Test
    fun `an A60 with goods acquired blocks its NAV submission, which does not build the goods list`() {
        val draft = build(goodsReturn, listOf(goodsLine))

        draft.a60.shouldBeNull()
        draft.issues.map { it.code } shouldContain "EAFA_A60_GOODS_UNSUPPORTED"
        draft.issues.single { it.code == "EAFA_A60_GOODS_UNSUPPORTED" }.blocking shouldBe true
    }

    @Test
    fun `import VAT from a customs decision has no row in the table and blocks`() {
        val customs = line("$phone/1", VatTreatment.IMPORT_VAT, 100_000, 27_000)

        build(vatLines = lines + customs).issues.map { it.code } shouldContain "EAFA_NO_TABLE_ROW"
    }

    /**
     * Row 35 (Áfa tv. 135–136. §) is the owner's own figure with no invoice behind it, and its eÁFA code is
     * confirmed only by a third-party copy of NAV's table: such a return is filed by hand.
     */
    @Test
    fun `a capital asset adjustment on row 35 blocks the NAV submission with its own reason`() {
        val rows = approved().vat.rows.mapValues { (_, r) -> r.base.toLong() to r.tax.toLong() } + ("35" to (80L to 22L))

        val draft = build(approved(rows = rows))

        draft.vat.shouldBeNull()
        draft.issues.map { it.code } shouldContain "EAFA_CAPITAL_ASSET_ADJUSTMENT"
        draft.issues.map { it.code } shouldNotContain "EAFA_ROW_MISMATCH"
        draft.issues.single { it.code == "EAFA_CAPITAL_ASSET_ADJUSTMENT" }.blocking shouldBe true
    }

    @Test
    fun `an extra deduction on row 75 or an asset purchase on row 77 also blocks the NAV submission with its own reason`() {
        val stored = approved().vat.rows.mapValues { (_, r) -> r.base.toLong() to r.tax.toLong() }
        for (extra in listOf("75" to (0L to 12L), "77" to (100L to 27L))) {
            val draft = build(approved(rows = stored + extra))

            draft.vat.shouldBeNull()
            draft.issues.map { it.code } shouldContain "EAFA_CAPITAL_ASSET_ADJUSTMENT"
            draft.issues.map { it.code } shouldNotContain "EAFA_ROW_MISMATCH"
        }
    }

    @Test
    fun `a small business exempt return has no row in the table`() {
        build(approved(status = VatStatus.SMALL_BUSINESS_EXEMPT)).issues.map { it.code } shouldContain "EAFA_EXEMPT_STATUS"
    }

    @Test
    fun `an A60 correction deletes the changed partner line and adds the new one`() {
        val previous =
            listOf(
                A60LineSnapshot(A60Sheet.SERVICES_SUPPLIED, "DE123456789", BigDecimal(280_000)),
                A60LineSnapshot(A60Sheet.SERVICES_RECEIVED, "IE1234567X", BigDecimal(50_000)),
            )
        val correction = EafaStatementBuilder.a60Correction(build().a60.shouldNotBeNull(), previous, ModificationReference("PROC-A60-1", 1))

        val supplied = correction.shouldNotBeNull().servicesSupplied
        supplied.map { Triple(it.category, it.valueThousands, it.reasons?.amount) } shouldBe
            listOf(Triple(StatementCategory.DELETE, 280L, true), Triple(StatementCategory.NEW, 300L, null))
        correction.servicesReceived.shouldBeEmpty()
        correction.header.method shouldBe "CORRECTION"
        correction.header.reference?.processingId shouldBe "PROC-A60-1"
    }

    @Test
    fun `an unchanged A60 needs no correction`() {
        val previous = approved().vat.a60

        EafaStatementBuilder.a60Correction(build().a60.shouldNotBeNull(), previous, ModificationReference("PROC-A60-1", 1)).shouldBeNull()
    }
}
