package hu.gergoimre.selfaccounting.nav.eafa.declaration

import hu.gergoimre.selfaccounting.nav.eafa.DeclarationSummaryFigures
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.math.BigDecimal
import java.time.LocalDate
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The writer's output against our golden XML (src/test/resources/eafa-golden), each reproducing one
 * NAV sample's case and coding with invented data; the golden's first comment names the sample and
 * the eVAT commit. Elements, their order, namespaces and text must match; comments and indentation
 * do not count.
 */
class EafaXmlWriterTest {
    private val march = LocalDate.of(2027, 3, 1)
    private val marchEnd = LocalDate.of(2027, 3, 31)

    private fun header(
        version: Int = 1,
        method: String = "BASE",
        navCorrection: Boolean = false,
        reference: ModificationReference? = null,
    ) = DeclarationHeader("12345678", "MONTHLY", march, marchEnd, version, method, navCorrection, reference)

    private fun summary(payable: Long) = DeclarationSummaryFigures(null, payable, payable, null, null)

    private val exampleKft = AnalyticsPartner(PartnerStatus.DOMESTIC, "Example Kft", taxNumber = "87654321")
    private val exampleGmbh = AnalyticsPartner(PartnerStatus.OTHER, "Example GmbH", communityVatNumber = "DE123456789")
    private val exampleIreland = AnalyticsPartner(PartnerStatus.OTHER, "Example Ireland Ltd", communityVatNumber = "IE1234567X")

    private fun item(
        id: String,
        partner: AnalyticsPartner,
        code: String,
        vararg positions: AnalyticsPosition,
        date: LocalDate = LocalDate.of(2027, 3, 15),
    ) = AnalyticsItem(id, date, date, partner, code, positions.toList())

    private fun payable(
        base: Long,
        tax: Long,
    ) = AnalyticsPosition(PositionType.PAYABLE, BigDecimal(base), BigDecimal(tax))

    private fun deductible(
        base: Long,
        tax: Long,
    ) = AnalyticsPosition(PositionType.DEDUCTIBLE, BigDecimal(base), BigDecimal(tax))

    @Test
    fun `case 1, a domestic sale in a base return, matches sample 008's coding`() {
        val doc =
            VatDeclarationDocument(
                header(),
                listOf(item("EX-2027-0001", exampleKft, "MP07", payable(400_000, 108_000), date = LocalDate.of(2027, 3, 10))),
                summary(108),
            )

        assertGolden("analytics-008-base-domestic-sale.xml", EafaXmlWriter.vatDeclaration(doc))
    }

    @Test
    fun `a fix NAV asked for, with its bar code, matches sample 002's header and case 3's coding`() {
        val doc =
            VatDeclarationDocument(
                header(navCorrection = true, reference = ModificationReference("EXAMPLEPROC00001", 1, "1234567890")),
                listOf(
                    item("IE-INV-0001", exampleIreland, "MP18 MD67", payable(50_000, 13_500), deductible(50_000, 13_500), date = marchEnd),
                ),
                summary(0),
            )

        assertGolden("analytics-002-nav-correction.xml", EafaXmlWriter.vatDeclaration(doc))
    }

    @Test
    fun `a correction matches sample 015's header and case 2's coding`() {
        val doc =
            VatDeclarationDocument(
                header(version = 2, method = "CORRECTION", reference = ModificationReference("EXAMPLEPROC00002", 1)),
                listOf(
                    item(
                        "EX-2027-0012",
                        exampleGmbh,
                        "DH91 DH92",
                        AnalyticsPosition(PositionType.OTHER, BigDecimal(300_000), BigDecimal.ZERO),
                        date = marchEnd,
                    ),
                ),
                summary(0),
            )

        assertGolden("analytics-015-correction.xml", EafaXmlWriter.vatDeclaration(doc))
    }

    @Test
    fun `the six cases in one return each get the coding of docs eafa-m2m`() {
        val exampleBt = AnalyticsPartner(PartnerStatus.DOMESTIC, "Example Bt", taxNumber = "11223344")
        val doc =
            VatDeclarationDocument(
                header(),
                listOf(
                    item("EX-2027-0001", exampleKft, "MP07", payable(400_000, 108_000)),
                    item(
                        "EX-2027-0002",
                        exampleGmbh,
                        "DH91 DH92",
                        AnalyticsPosition(PositionType.OTHER, BigDecimal(300_000), BigDecimal.ZERO),
                    ),
                    item("IE-INV-0001", exampleIreland, "MP18 MD67", payable(50_000, 13_500), deductible(50_000, 13_500)),
                    item(
                        "US-INV-0001",
                        AnalyticsPartner(PartnerStatus.OTHER, "Example Inc", thirdStateTaxId = "98-7654321"),
                        "MP27 MD67",
                        payable(20_000, 5_400),
                        deductible(20_000, 5_400),
                    ),
                    item("SZ-2027-0100", exampleBt, "MD66", deductible(100_000, 27_000)),
                    item(
                        "SZ-2027-0101",
                        exampleBt,
                        "MD66",
                        AnalyticsPosition(
                            PositionType.DEDUCTIBLE,
                            BigDecimal(20_000),
                            BigDecimal(5_400),
                            BigDecimal("0.5"),
                            BigDecimal(2_700),
                        ),
                    ),
                    item(
                        "AAM-0007",
                        AnalyticsPartner(PartnerStatus.DOMESTIC, "Example Egyéni Vállalkozó", taxNumber = "55667788"),
                        "KL V00",
                        deductible(15_000, 0),
                    ),
                ),
                summary(78),
            )

        assertGolden("analytics-cases-1-6.xml", EafaXmlWriter.vatDeclaration(doc))
    }

    @Test
    fun `a return with no VAT line has no item and a zero summary`() {
        assertGolden("analytics-zero-return.xml", EafaXmlWriter.vatDeclaration(VatDeclarationDocument(header(), emptyList(), summary(0))))
    }

    @Test
    fun `a self-check matches sample 006 and a repeated one sample 007`() {
        fun selfCheck(
            index: Int,
            reference: String,
            base: Long,
            original: Long,
            new: Long,
            surcharge: Long,
            repeated: Boolean,
        ) = VatDeclarationDocument(
            header(method = "SELF_CHECK", reference = ModificationReference(reference, index)),
            listOf(item("EX-2027-0001", exampleKft, "MP07", payable(base, base * 27 / 100))),
            summary(new),
            originalSummary = summary(original),
            selfCheck = SelfCheckSheet(repeated, new - original, surcharge, new - original, 0),
        )

        assertGolden(
            "analytics-006-self-check.xml",
            EafaXmlWriter.vatDeclaration(selfCheck(1, "EXAMPLEPROC00010", 500_000, 108, 135, 1, false)),
        )
        assertGolden(
            "analytics-007-repeated-self-check.xml",
            EafaXmlWriter.vatDeclaration(selfCheck(2, "EXAMPLEPROC00011", 600_000, 135, 162, 2, true)),
        )
    }

    private val statementHeader =
        StatementHeader("12345678", "BASE", "MONTHLY", march, marchEnd, 1, "8123456789", "Minta", "Elek")

    @Test
    fun `an A60 with sheet totals matches A60 sample 1`() {
        val doc =
            StatementDocument(
                statementHeader,
                listOf(StatementServiceLine("DE", "123456789", 400)),
                listOf(StatementServiceLine("IE", "1234567X", 50)),
            )

        assertGolden("a60-1-summary-values.xml", EafaXmlWriter.statement(doc))
    }

    @Test
    fun `an A60 with source documents matches A60 sample 2`() {
        val doc =
            StatementDocument(
                statementHeader,
                listOf(
                    StatementServiceLine(
                        "DE",
                        "123456789",
                        400,
                        sourceDocuments =
                            listOf(
                                StatementSourceDocument("EX-2027-0012", "DH91 DH92", BigDecimal(250_000)),
                                StatementSourceDocument("EX-2027-0013", "DH91 DH92", BigDecimal(150_000), BigDecimal("375.50"), "EUR"),
                            ),
                    ),
                ),
                listOf(
                    StatementServiceLine(
                        "IE",
                        "1234567X",
                        50,
                        sourceDocuments = listOf(StatementSourceDocument("IE-INV-0001", "MP18", BigDecimal(50_000))),
                    ),
                ),
            )

        assertGolden("a60-2-source-documents.xml", EafaXmlWriter.statement(doc))
    }

    @Test
    fun `an A60 correction deletes the old partner line and adds the new one, as A60 sample 3`() {
        val doc =
            StatementDocument(
                statementHeader.copy(method = "CORRECTION", reference = ModificationReference("EXAMPLEPROC00020", 1)),
                listOf(
                    StatementServiceLine("DE", "123456789", 400, StatementCategory.DELETE, CorrectionReasons(amount = true)),
                    StatementServiceLine("DE", "123456789", 420, StatementCategory.NEW),
                ),
                emptyList(),
            )

        assertGolden("a60-3-correction.xml", EafaXmlWriter.statement(doc))
    }

    @Test
    fun `a document NAV's XSD refuses is never returned`() {
        val bad = VatDeclarationDocument(header().copy(taxNumber = "1234"), emptyList(), summary(0))

        val e = shouldThrow<EafaXmlInvalidException> { EafaXmlWriter.vatDeclaration(bad) }

        e.reason shouldContain "1234"
    }

    @Test
    fun `the XML is one line of UTF-8, as eÁFA requires`() {
        val bytes = EafaXmlWriter.vatDeclaration(VatDeclarationDocument(header(), emptyList(), summary(0)))

        String(bytes, Charsets.UTF_8).contains('\n') shouldBe false
    }

    private fun assertGolden(
        name: String,
        actual: ByteArray,
    ) {
        val expected = requireNotNull(javaClass.classLoader.getResourceAsStream("eafa-golden/$name")) { "missing golden $name" }.readBytes()
        canonical(actual) shouldBe canonical(expected)
    }

    /** One line per element: depth, `{namespace}name` and its own text; comments and whitespace dropped. */
    private fun canonical(bytes: ByteArray): String {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val root = factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes)).documentElement
        return buildString { walk(root, 0) }
    }

    private fun StringBuilder.walk(
        element: Element,
        depth: Int,
    ) {
        val children = (0 until element.childNodes.length).map { element.childNodes.item(it) }
        val text =
            children
                .filter { it.nodeType == Node.TEXT_NODE }
                .joinToString("") { it.nodeValue }
                .trim()
        append("  ".repeat(depth)).append("{${element.namespaceURI}}${element.localName}")
        if (text.isNotEmpty()) append(" = ").append(text)
        append('\n')
        children.filterIsInstance<Element>().forEach { walk(it, depth + 1) }
    }
}
