package hu.gergoimre.selfaccounting.app.filing.manual

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.filing.internal.manual.AnykXmlWriter
import hu.gergoimre.selfaccounting.app.filing.internal.manual.Form2665
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.profile.VatStatus
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.time.DateRange
import hu.gergoimre.selfaccounting.core.vat.VatPeriodResult
import hu.gergoimre.selfaccounting.core.vat.VatReturnRow
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import java.time.LocalDate

class AnykXmlWriterTest {
    private val november = DateRange(LocalDate.parse("2026-11-01"), LocalDate.parse("2026-11-30"))

    /** The return's figures are in thousand forints; the engine holds them in forints. */
    private fun thousands(value: Long) = Money.ofUnits(value.toBigDecimal(), Forint.THOUSAND, Forint.HUF)

    private fun row(
        code: String,
        base: Long,
        tax: Long,
    ) = code to VatReturnRow(code, thousands(base), thousands(tax))

    /** A month with a domestic sale, a domestic purchase and an EU service bought (reverse charge). */
    private val result =
        VatPeriodResult(
            period = november,
            vatStatus = VatStatus.STANDARD,
            rows =
                mapOf(
                    row("07", 147, 40),
                    row("18", 20, 5),
                    row("36", 167, 45),
                    row("66", 10, 3),
                    row("67", 0, 5),
                    row("76", 10, 8),
                    row("83", 0, 37),
                    row("84", 0, 37),
                    row("91", 30, 0),
                    row("92", 30, 0),
                ),
            a60 = emptyList(),
            payable = thousands(37),
            carryForward = thousands(0),
            returnRequired = true,
            a60Required = true,
            exemptStatusBox = false,
            issues = emptyList(),
        )

    @Test
    fun `the 2665A XML matches the golden file`() {
        val xml = AnykXmlWriter.vat(november.start, november.end!!, result, "H", "12345676142", "8123456789")

        xml shouldBe javaClass.getResource("/anyk/2665A-golden.xml")!!.readText()
    }

    @Test
    fun `deducted VAT a storno takes back fills row 31 column c and its a field, without a base (2665 guide 2026 p60)`() {
        val february = DateRange(LocalDate.parse("2026-02-01"), LocalDate.parse("2026-02-28"))
        val storno =
            result.copy(
                period = february,
                rows = mapOf(row("31", 0, 27), row("36", 0, 27)),
                a60 = emptyList(),
            )

        val xml = AnykXmlWriter.vat(february.start, february.end!!, storno, "H", "12345676142", "8123456789")

        xml shouldContain """<mezo eazon="0B0001C0031CA">27</mezo>"""
        xml shouldContain """<mezo eazon="0B0001C0031AA">27</mezo>"""
        xml shouldNotContain "0B0001C0031BA"
    }

    /**
     * Field ids from NAV's `2665_mezoazonositok.xlsx` (2026.01.01): rows 12–14 on sheet 01-01 and
     * rows 69–70 on sheet 01-02, column b the base and c the tax.
     */
    @Test
    fun `EU goods acquired and customs import VAT fill rows 12 to 14, 69 and 70 under NAV's field ids`() {
        val goods =
            result.copy(
                rows =
                    mapOf(
                        row("12", 20, 1),
                        row("13", 50, 9),
                        row("14", 100, 27),
                        row("36", 170, 37),
                        row("69", 170, 37),
                        row("70", 40, 11),
                        row("76", 210, 48),
                    ),
            )

        val xml = AnykXmlWriter.vat(november.start, november.end!!, goods, "H", "12345676142", "8123456789")

        xml shouldContain """<mezo eazon="0B0001C0012BA">20</mezo>"""
        xml shouldContain """<mezo eazon="0B0001C0012CA">1</mezo>"""
        xml shouldContain """<mezo eazon="0B0001C0013BA">50</mezo>"""
        xml shouldContain """<mezo eazon="0B0001C0013CA">9</mezo>"""
        xml shouldContain """<mezo eazon="0B0001C0014BA">100</mezo>"""
        xml shouldContain """<mezo eazon="0B0001C0014CA">27</mezo>"""
        xml shouldContain """<mezo eazon="0C0001C0069BA">170</mezo>"""
        xml shouldContain """<mezo eazon="0C0001C0069CA">37</mezo>"""
        xml shouldContain """<mezo eazon="0C0001C0070BA">40</mezo>"""
        xml shouldContain """<mezo eazon="0C0001C0070CA">11</mezo>"""
        // Row 70's "a" field is import VAT assigned by another importer (sheet 2665A-03), not this case.
        xml shouldNotContain "0C0001C0070AA"
    }

    /** Field ids from NAV's `2665_mezoazonositok.xlsx` (2026.01.01): [01_01]B35 and [01_01]C35. */
    @Test
    fun `a capital asset adjustment fills row 35 under NAV's field ids`() {
        val adjusted = result.copy(rows = mapOf(row("35", 80, 22), row("36", 80, 22)))

        val xml = AnykXmlWriter.vat(november.start, november.end!!, adjusted, "H", "12345676142", "8123456789")

        xml shouldContain """<mezo eazon="0B0001C0035BA">80</mezo>"""
        xml shouldContain """<mezo eazon="0B0001C0035CA">22</mezo>"""
    }

    @Test
    fun `an extra deduction fills row 75's tax only and an asset purchase row 77, under NAV's field ids`() {
        val adjusted = result.copy(rows = mapOf(row("75", 0, 12), row("76", 100, 39), row("77", 100, 27)))

        val xml = AnykXmlWriter.vat(november.start, november.end!!, adjusted, "H", "12345676142", "8123456789")

        xml shouldContain """<mezo eazon="0D0001C0075CA">12</mezo>"""
        xml shouldNotContain "0D0001C0075BA"
        xml shouldContain """<mezo eazon="0D0001C0077BA">100</mezo>"""
        xml shouldContain """<mezo eazon="0D0001C0077CA">27</mezo>"""
    }

    @Test
    fun `the rule book's 2026 template is the one the field ids were taken from`() {
        val inForce =
            RuleBook.DEFAULT
                .forYear(2026)
                .anykTemplates
                .getValue("2665")
                .value

        inForce shouldBe Form2665.TEMPLATE
        Form2665.templateChanged(inForce).shouldBeNull()
    }

    @Test
    fun `a newer template in the rule book blocks the export until the field ids are checked again`() {
        val issue = Form2665.templateChanged(Form2665.TEMPLATE.copy(version = "3.0", published = LocalDate.parse("2027-02-01")))!!

        issue.code shouldBe "ANYK_TEMPLATE_CHANGED"
        issue.blocking shouldBe true
        issue.params["builtFor"] shouldBe "2.0"
        issue.params["version"] shouldBe "3.0"
    }

    @Test
    fun `no template means no XML but no template-change issue either`() {
        Form2665.templateChanged(null).shouldBeNull()
    }
}
