package hu.gergoimre.selfaccounting.nav.eafa

import hu.gergoimre.selfaccounting.nav.FakeNavServer
import hu.gergoimre.selfaccounting.nav.FakeNavServer.Companion.assertValidEafaRequest
import hu.gergoimre.selfaccounting.nav.FakeNavServer.Companion.eafaResponse
import hu.gergoimre.selfaccounting.nav.FakeNavServer.Companion.osaResponse
import hu.gergoimre.selfaccounting.nav.FakeNavServer.Companion.tag
import hu.gergoimre.selfaccounting.nav.TEST_SOFTWARE
import hu.gergoimre.selfaccounting.nav.common.NavApiException
import hu.gergoimre.selfaccounting.nav.common.NavCredentials
import hu.gergoimre.selfaccounting.nav.common.NavCrypto
import hu.gergoimre.selfaccounting.nav.common.NavValidationMessage
import hu.gergoimre.selfaccounting.nav.eafa.EafaClient.Companion.isMissingPermission
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceDirection
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger

class EafaClientTest {
    private val nav = FakeNavServer("/analyticsService/v2")
    private val credentials =
        NavCredentials(
            "testlogin01",
            "test-password",
            "ab-cdef-0123456789abcdef0123TEST",
            "0123456789ABCDEF",
            "12345676",
        )
    private val counter = AtomicInteger()
    private val client =
        EafaClient(
            config = EafaConfig(nav.baseUrl, credentials, TEST_SOFTWARE),
            clock = Clock.fixed(Instant.parse("2026-12-27T10:00:00Z"), ZoneOffset.UTC),
            requestIds = { "REQ${counter.incrementAndGet()}" },
        )

    @AfterEach
    fun stop() = nav.close()

    @Test
    fun `requests are signed like Online Számla queries and carry eÁFA's request version 1_0`() {
        nav.on("queryTaxCodeCatalog") { eafaResponse("QueryTaxCodeCatalogResponse") }

        client.queryTaxCodeCatalog(LocalDate.of(2026, 12, 1))

        val request = nav.requestsFor("queryTaxCodeCatalog").single()
        assertValidEafaRequest(request)
        tag(request, "requestVersion") shouldBe "1.0"
        tag(request, "taxpointDate") shouldBe "2026-12-01"
        tag(request, "requestSignature") shouldBe NavCrypto.sha3x512("REQ1" + "20261227100000" + credentials.signKey)
        tag(request, "passwordHash") shouldBe NavCrypto.sha512("test-password")
    }

    @Test
    fun `tax code catalogue lists each code with its descriptions and declaration lines`() {
        nav.on("queryTaxCodeCatalog") {
            eafaResponse(
                "QueryTaxCodeCatalogResponse",
                "<taxCodeCatalog><validFrom>2026-01-01</validFrom>" +
                    "<taxCodes><standardTaxCode>F27</standardTaxCode><transactionCode>T1</transactionCode>" +
                    "<payableTaxCode>true</payableTaxCode><deductibleTaxCode>false</deductibleTaxCode>" +
                    "<taxCodeDescription><localization>HU</localization>" +
                    "<description>27%-os értékesítés</description></taxCodeDescription>" +
                    "<taxCodeDescription><localization>EN</localization><description>Supply at 27%</description></taxCodeDescription>" +
                    "<taxCodeDescription><localization>DE</localization><description>27 %</description></taxCodeDescription>" +
                    "<declarationLineData><declarationLineNumber>5</declarationLineNumber>" +
                    "<declarationFieldData><fieldId>0065C0005CA</fieldId><fieldType>NET_AMOUNT</fieldType></declarationFieldData>" +
                    "</declarationLineData>" +
                    "</taxCodes></taxCodeCatalog>",
            )
        }

        val catalog = client.queryTaxCodeCatalog(LocalDate.of(2026, 12, 1))

        catalog.validFrom shouldBe LocalDate.of(2026, 1, 1)
        val code = catalog.taxCodes.single()
        code.standardTaxCode shouldBe "F27"
        code.payable shouldBe true
        code.descriptions["EN"] shouldBe "Supply at 27%"
        code.declarationLines shouldContainExactly listOf(DeclarationLine(5, listOf(DeclarationField("0065C0005CA", "NET_AMOUNT"))))
    }

    @Test
    fun `invoice tax codes come with their payable position and NAV's VAT-relevant warnings`() {
        nav.on("queryInvoiceTaxCode") {
            eafaResponse(
                "QueryInvoiceTaxCodeResponse",
                "<invoiceDigest><invoiceNumber>SA-1</invoiceNumber><invoiceOperation>CREATE</invoiceOperation>" +
                    "<invoiceCategory>NORMAL</invoiceCategory>" +
                    "<invoiceIssueDate>2026-12-27</invoiceIssueDate><supplierTaxNumber>12345676</supplierTaxNumber>" +
                    "<supplierName>Teszt</supplierName>" +
                    "<invoiceNetAmountHUF>100000</invoiceNetAmountHUF><insDate>2026-12-27T09:00:00.000Z</insDate></invoiceDigest>" +
                    "<taxCodeInformation><standardTaxCode>F27</standardTaxCode>" +
                    "<taxPosition><eardata:positionType>PAYABLE</eardata:positionType><eardata:taxBase>100000</eardata:taxBase>" +
                    "<eardata:taxAmount>27000</eardata:taxAmount></taxPosition>" +
                    "<lineNumber>1</lineNumber></taxCodeInformation>" +
                    "<vatRelevantWarning><validationResultCode>WARN</validationResultCode><validationErrorCode>W1</validationErrorCode>" +
                    "<message>m</message></vatRelevantWarning>",
            )
        }

        val result = client.queryInvoiceTaxCode("SA-1", InvoiceDirection.OUTBOUND)

        result.invoice!!.invoiceNumber shouldBe "SA-1"
        val code = result.taxCodes.single()
        code.standardTaxCode shouldBe "F27"
        code.lineNumber shouldBe 1
        code.positions.single().type shouldBe "PAYABLE"
        code.positions.single().taxAmount!! shouldBeEqualComparingTo BigDecimal("27000")
        result.warnings shouldContainExactly listOf(NavValidationMessage("WARN", "W1", "m"))
        val request = nav.requestsFor("queryInvoiceTaxCode").single()
        assertValidEafaRequest(request)
        tag(request, "invoiceItemLine") shouldBe "true"
    }

    @Test
    fun `an invoice eÁFA does not know gives an empty answer`() {
        nav.on("queryInvoiceTaxCode") { eafaResponse("QueryInvoiceTaxCodeResponse") }

        val result = client.queryInvoiceTaxCode("NOPE", InvoiceDirection.OUTBOUND)

        result.invoice.shouldBeNull()
        result.taxCodes shouldHaveSize 0
    }

    @Test
    fun `a 40-day declaration list query is sent as two windows of at most 35 days`() {
        nav.on("queryDeclarationList") { eafaResponse("QueryDeclarationListResponse", "<declarationList/><statementList/>") }

        client.queryDeclarationList(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 10)) shouldHaveSize 0

        val requests = nav.requestsFor("queryDeclarationList")
        requests.forEach(::assertValidEafaRequest)
        requests.map { tag(it, "taxpointDateFrom") to tag(it, "taxpointDateTo") } shouldContainExactly
            listOf(
                "2026-11-01" to "2026-12-05",
                "2026-12-06" to "2026-12-10",
            )
    }

    @Test
    fun `a rejection by NAV's gateway firewall keeps the support ID NAV's helpdesk asks for`() {
        nav.on("queryTaxCodeCatalog") {
            "<html><head><title>Request Rejected</title></head><body>The requested URL was rejected. " +
                "Please consult with your administrator.<br><br>" +
                "Your support ID is: 15853867670641866984<br><br><a href='javascript:history.back();'>[Go Back]</a></body></html>"
        }

        val error = shouldThrow<NavApiException> { client.queryTaxCodeCatalog(LocalDate.of(2026, 12, 1)) }

        error.gatewaySupportId shouldBe "15853867670641866984"
        error.errorCode.shouldBeNull()
        error.isMissingPermission shouldBe false
        nav.requestsFor("queryTaxCodeCatalog") shouldHaveSize 1
    }

    @Test
    fun `a missing eÁFA right is reported as a permission error`() {
        nav.on("queryDeclarationList", status = 403) {
            osaResponse("GeneralErrorResponse", funcCode = "ERROR", errorCode = "FORBIDDEN", message = "nincs jogosultság")
                .replace(FakeNavServer.API_NS, FakeNavServer.EAR_API_NS)
                .replace(Regex("<software>.*</software>"), "")
        }

        val error = shouldThrow<NavApiException> { client.queryDeclarationList(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 2)) }

        error.errorCode shouldBe "FORBIDDEN"
        error.isMissingPermission shouldBe true
    }
}
