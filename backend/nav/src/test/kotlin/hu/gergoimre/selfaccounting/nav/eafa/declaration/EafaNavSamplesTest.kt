package hu.gergoimre.selfaccounting.nav.eafa.declaration

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Compares our golden XML with NAV's own sample files, which stay outside the repository (the eVAT
 * repository has no licence). Off by default: run with `-PnavSamples` and `EAFA_NAV_SAMPLES_DIR` set
 * to the `eVAT-M2M` folder of a checkout of github.com/nav-gov-hu/eVAT (commit
 * 7966acdd6104403f635046f486e97ef759ca9dde). For each pair the header's elements and the coding of
 * the reproduced analytics line (element names, `standardTaxCode`, `positionType`) must match.
 */
@Tag("nav-samples")
class EafaNavSamplesTest {
    private val dir = File(requireNotNull(System.getenv("EAFA_NAV_SAMPLES_DIR")) { "set EAFA_NAV_SAMPLES_DIR" })

    private fun parse(file: File): Element =
        DocumentBuilderFactory
            .newInstance()
            .apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(file)
            .documentElement

    private fun golden(name: String) = parse(File(requireNotNull(javaClass.classLoader.getResource("eafa-golden/$name")).toURI()))

    private fun Element.children() = (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>()

    private fun Element.first(name: String): Element = requireNotNull(descendants().firstOrNull { it.localName == name }) { "no $name" }

    private fun Element.descendants(): Sequence<Element> =
        sequence {
            children().forEach {
                yield(it)
                yieldAll(it.descendants())
            }
        }

    /** The element names of a block, skipping what the golden deliberately leaves out (ledger data, addresses, refund code). */
    private fun skeleton(block: Element): List<String> =
        block
            .descendants()
            .map { it.localName }
            .filterNot { it in OPTIONAL }
            .toList()

    private fun coding(item: Element) =
        listOf(item.first("standardTaxCode").textContent) +
            item
                .descendants()
                .filter { it.localName == "positionType" }
                .map { it.textContent }
                .toList()

    private fun item(
        root: Element,
        line: Int,
    ) = root.descendants().first { it.localName == "vatAnalyticsItem" && it.first("lineNumber").textContent == "$line" }

    private fun assertSameCase(
        golden: String,
        sample: String,
        sampleLine: Int?,
        header: String = "declarationInfo",
    ) {
        val ours = golden(golden)
        val nav = parse(File(dir, sample))
        skeleton(ours.first(header)) shouldBe skeleton(nav.first(header))
        if (sampleLine != null) {
            val ourItem = ours.descendants().first { it.localName == "vatAnalyticsItem" }
            skeleton(ourItem).filterNot { it == "domesticTaxData" || it == "taxNumber" } shouldBe
                skeleton(item(nav, sampleLine)).filterNot { it == "domesticTaxData" || it == "taxNumber" }
            coding(ourItem) shouldBe coding(item(nav, sampleLine))
        }
    }

    @Test
    fun `our analytics goldens reproduce the header and line coding of NAV's samples`() {
        assertSameCase(
            "analytics-008-base-domestic-sale.xml",
            "sample xml 2.0/008 - Fizetendő - 07,08,09,A88/008 - Fizetendo_07_08_09_A88_Analitika.xml",
            11,
        )
        assertSameCase(
            "analytics-002-nav-correction.xml",
            "sample xml 2.0/001 - 002 - Javítás + faktorálási szerződés/002 - Javítás - alapbevallás javítása.xml",
            12,
        )
        assertSameCase("analytics-015-correction.xml", "sample xml 2.0/014 - 015 - Helyesbítés/015 - Helyesbítés.xml", 22)
        assertSameCase(
            "analytics-006-self-check.xml",
            "sample xml 2.0/005 - 006 - 007 - Ismételt önellenőrzés/006 - Ismételt önellenőrzés - önellenőrzés.xml",
            null,
        )
        assertSameCase(
            "analytics-007-repeated-self-check.xml",
            "sample xml 2.0/005 - 006 - 007 - Ismételt önellenőrzés/007 - Ismételt önellenőrzés.xml",
            null,
        )
    }

    @Test
    fun `our self-check goldens carry the same 04 sheet as NAV's samples`() {
        for ((ours, sample) in listOf(
            "analytics-006-self-check.xml" to "006 - Ismételt önellenőrzés - önellenőrzés.xml",
            "analytics-007-repeated-self-check.xml" to "007 - Ismételt önellenőrzés.xml",
        )) {
            val nav = parse(File(dir, "sample xml 2.0/005 - 006 - 007 - Ismételt önellenőrzés/$sample"))
            skeleton(golden(ours).first("sheetList")) shouldBe skeleton(nav.first("sheetList"))
            skeleton(golden(ours).first("originalDeclarationSummary")) shouldBe skeleton(nav.first("originalDeclarationSummary"))
        }
    }

    @Test
    fun `our A60 goldens use the statement header and service sheets of NAV's A60 samples`() {
        val base = "A60 sample XML"
        for ((ours, sample) in listOf(
            "a60-1-summary-values.xml" to "1. Alapnyilatkozat összesítő értékekkel/1_Alapnyilatkozat_összesítő_értékekkel_Analitika.xml",
            "a60-2-source-documents.xml" to
                "2. Alapnyilatkozat forrásdokumentumokkal/2_Alapnyilatkozat_forrásdokumentumokkal_Analitika.xml",
            "a60-3-correction.xml" to "3. Helyesbítés az 1. példához/3_Helyesbítés_az_1_példához_Analitika.xml",
        )) {
            val nav = parse(File(dir, "$base/$sample"))
            val mine = golden(ours)
            // NAV's samples are filed by a company; ours by a sole trader, who adds the name and adóazonosító jel.
            skeleton(mine.first("statementInfo")).filterNot { it in SOLE_TRADER } shouldBe skeleton(nav.first("statementInfo"))
            // Every element on our service lines appears in NAV's sample; a source document's currency fields
            // appear there on goods lines only, as the sheets share one SourceDocumentItemType (spec p. 140).
            val navNames = nav.descendants().map { it.localName }.toSet()
            for (sheet in listOf("intraCommunitySupplyOfServicesItem", "intraCommunityAcquisitionsOfServicesItem")) {
                val ourLine = mine.descendants().firstOrNull { it.localName == sheet } ?: continue
                (ourLine.descendants().map { it.localName }.toSet() - navNames) shouldBe emptySet()
            }
        }
    }

    private companion object {
        val OPTIONAL =
            setOf("generalLedgerInformation", "glAccountId", "glPostingDate", "glTransactionId", "ownTaxCode", "refundEntitlementCode") +
                setOf("partnerAddress", "simpleAddress", "detailedAddress", "countryCode", "region", "postalCode", "city", "streetName") +
                setOf("publicPlaceCategory", "number", "building", "staircase", "floor", "door", "lotNumber", "additionalAddressDetail")
        val SOLE_TRADER = setOf("taxIdentificationNumber", "surName", "firstName")
    }
}
