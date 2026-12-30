package hu.gergoimre.selfaccounting.nav.integration

import hu.gergoimre.selfaccounting.nav.common.NavApiException
import hu.gergoimre.selfaccounting.nav.common.NavValidationMessage
import hu.gergoimre.selfaccounting.nav.eafa.EafaClient
import hu.gergoimre.selfaccounting.nav.eafa.EafaClient.Companion.isMissingPermission
import hu.gergoimre.selfaccounting.nav.eafa.InvoiceTaxCodes
import hu.gergoimre.selfaccounting.nav.onlineszamla.Address
import hu.gergoimre.selfaccounting.nav.onlineszamla.CustomerVatStatus
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceDataCodec
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceDataMapper
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceDigest
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceDirection
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceOperation
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceProcessingStatus
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceSubmission
import hu.gergoimre.selfaccounting.nav.onlineszamla.LineAmounts
import hu.gergoimre.selfaccounting.nav.onlineszamla.LineModificationReference
import hu.gergoimre.selfaccounting.nav.onlineszamla.LineOperation
import hu.gergoimre.selfaccounting.nav.onlineszamla.ModificationReference
import hu.gergoimre.selfaccounting.nav.onlineszamla.NavInvoice
import hu.gergoimre.selfaccounting.nav.onlineszamla.OnlineSzamlaClient
import hu.gergoimre.selfaccounting.nav.onlineszamla.TaxpayerInfo
import hu.gergoimre.selfaccounting.nav.onlineszamla.TransactionStatus
import hu.gergoimre.selfaccounting.nav.onlineszamla.VatRate
import hu.gergoimre.selfaccounting.nav.xml.osa.data.CustomerVatStatusType
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.TestMethodOrder
import org.junit.jupiter.api.fail
import java.math.BigDecimal
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * Live run against the NAV TEST environment: seeds four invoices for the technical user's taxpayer (NAV_TAX_NUMBER), reads them back
 * through every query, then asks eÁFA what it made of them. Runs only with `-PnavIntegration` and only
 * when `~/.config/self-accounting/nav-test.env` exists. Writes a report (no secrets) to
 * build/reports/nav-integration.txt.
 */
@Tag("nav-integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
class NavTestEnvironmentTest {
    private val budapest = ZoneId.of("Europe/Budapest")
    private val today = LocalDate.now(budapest)
    private val runId = ZonedDateTime.now(budapest).format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))
    private val report = mutableListOf<String>()

    private lateinit var env: NavTestEnv
    private lateinit var osa: OnlineSzamlaClient
    private lateinit var self: TaxpayerInfo
    private lateinit var domesticCustomer: TaxpayerInfo
    private val seeded = linkedMapOf<String, Pair<SeedInvoice, InvoiceOperation>>()

    private fun number(n: Int) = "SA-TEST-$runId-$n"

    @BeforeAll
    fun setUp() {
        val loaded = NavTestEnv.load()
        Assumptions.assumeTrue(loaded != null, "no ${NavTestEnv.FILE}: NAV TEST integration skipped")
        env = loaded!!
        env.requireTestEnvironment()
        osa = OnlineSzamlaClient(env.onlineSzamla(), Clock.systemUTC())
        report += "NAV TEST run $runId (issue date $today)"
    }

    @AfterAll
    fun writeReport() {
        if (report.isEmpty()) return
        val text = report.joinToString("\n")
        println(text)
        val file = Path.of("build/reports/nav-integration.txt")
        Files.createDirectories(file.parent)
        Files.writeString(file, text + "\n")
    }

    @Test
    @Order(1)
    fun `tokenExchange returns a decryptable token`() {
        val token = osa.tokenExchange()
        (token.token.length > 10) shouldBe true
        token.validTo.isAfter(token.validFrom) shouldBe true
        report += "tokenExchange: OK, valid ${token.validFrom} .. ${token.validTo}"
    }

    @Test
    @Order(2)
    fun `queryTaxpayer finds our own taxpayer and the domestic test customer`() {
        self = osa.queryTaxpayer(env.taxNumber)
        report += "queryTaxpayer ${env.taxNumber}: valid=${self.valid}, name=${self.name}, " +
            "incorporation=${self.incorporation}, " +
            "taxNumber=${self.taxNumberDetail}, " +
            "addresses=${self.addresses.map { it.type + " " + it.address.postalCode + " " + it.address.city }}"
        domesticCustomer = osa.queryTaxpayer(CUSTOMER_TAX_NUMBER)
        report += "queryTaxpayer $CUSTOMER_TAX_NUMBER: valid=${domesticCustomer.valid}, name=${domesticCustomer.name}, " +
            "taxNumber=${domesticCustomer.taxNumberDetail}"
        domesticCustomer.valid shouldBe true
    }

    @Test
    @Order(3)
    fun `seed a domestic 27 percent service, an EU EUFAD37 service and an AAM sale, all accepted by NAV`() {
        val supplier = party(self, "HU${env.taxNumber}")
        val customer = party(domesticCustomer, null)
        val euCustomer = SeedParty("Muster GmbH", null, Address("DE", "10115", "Berlin", null, "Invalidenstraße 1"), "DE888888888")
        val invoices = listOf(
            SeedInvoice(
                number(1), today, today, supplier, customer, CustomerVatStatusType.DOMESTIC,
                listOf(
                    SeedLine("Szoftverfejlesztés (teszt)", BigDecimal.ONE, BigDecimal("100000"), SeedRate.Percentage(BigDecimal("0.27"))),
                ),
            ),
            SeedInvoice(
                number(2), today, today, supplier, euCustomer, CustomerVatStatusType.OTHER,
                listOf(
                    SeedLine(
                        "Software development (test)",
                        BigDecimal.TEN,
                        BigDecimal("100"),
                        SeedRate.OutOfScope("EUFAD37", "Áfa tv. 37. § (1)"),
                    ),
                ),
                currency = SeedCurrency("EUR", BigDecimal("400")),
            ),
            SeedInvoice(
                number(3), today, today, supplier.copy(individualExemption = true), null, CustomerVatStatusType.PRIVATE_PERSON,
                listOf(
                    SeedLine("Tanácsadás (teszt)", BigDecimal.ONE, BigDecimal("50000"), SeedRate.Exemption("AAM", "Alanyi adómentes")),
                ),
            ),
        )
        submitAndAwait(invoices.map { it to InvoiceOperation.CREATE })
    }

    @Test
    @Order(4)
    fun `seed a STORNO of the domestic invoice, accepted by NAV`() {
        val original = seeded[number(1)]?.first ?: fail("invoice ${number(1)} was not seeded")
        val storno = SeedInvoice(
            number(4), today, original.deliveryDate, original.supplier, original.customer, original.customerStatus,
            original.lines.map { it.copy(quantity = it.quantity.negate(), modifiesLine = original.lines.size + 1) },
            reference = original.invoiceNumber to 1,
        )
        submitAndAwait(listOf(storno to InvoiceOperation.STORNO))
    }

    @Test
    @Order(5)
    fun `digest and data queries return every seeded invoice exactly as it was sent`() {
        check(seeded.size == 4) { "seeding did not complete; ${seeded.keys}" }
        val digests = osa.queryAllInvoiceDigests(InvoiceDirection.OUTBOUND, today, today)
            .filter { it.invoiceNumber in seeded }
            .associateBy { it.invoiceNumber }
        digests.keys shouldBe seeded.keys
        val fetched = seeded.mapValues { (number, sent) ->
            val digest: InvoiceDigest = digests.getValue(number)
            digest.operation shouldBe sent.second
            digest.supplierTaxNumber shouldBe env.taxNumber
            val result = osa.queryInvoiceData(digest, InvoiceDirection.OUTBOUND) ?: fail("queryInvoiceData found no $number")
            val invoice = result.single()
            val expected = InvoiceDataMapper
                .toNavInvoices(InvoiceDataCodec.decode(sent.first.toXml(), compressed = false), InvoiceDirection.OUTBOUND)
                .single()
                .copy(operation = sent.second, audit = invoice.audit)
            invoice shouldBe expected
            report += "round trip $number: ${digest.operation}, net HUF ${digest.netAmountHuf}, VAT HUF ${digest.vatAmountHuf}, " +
                "inserted ${digest.insertedAt}, transaction ${invoice.audit?.transactionId}, " +
                "identical=${result.invoiceDataXml.contentEquals(sent.first.toXml())}"
            invoice
        }

        val domestic = fetched.getValue(number(1))
        val domesticBuyer = domestic.customer!!
        domesticBuyer.vatStatus shouldBe CustomerVatStatus.DOMESTIC
        domesticBuyer.taxNumber!!.taxpayerId shouldBe CUSTOMER_TAX_NUMBER
        rate(domestic) shouldBe VatRate.Percentage(BigDecimal("0.27"))
        domestic.summary.vatAmountHuf!! shouldBeEqualComparingTo BigDecimal("27000")

        val eu = fetched.getValue(number(2))
        val euBuyer = eu.customer!!
        euBuyer.vatStatus shouldBe CustomerVatStatus.OTHER
        euBuyer.communityVatNumber shouldBe "DE888888888"
        eu.currency shouldBe "EUR"
        rate(eu) shouldBe VatRate.OutOfScope("EUFAD37", "Áfa tv. 37. § (1)")
        eu.summary.netAmountHuf!! shouldBeEqualComparingTo BigDecimal("400000")

        val aam = fetched.getValue(number(3))
        val privateBuyer = aam.customer!!
        privateBuyer.vatStatus shouldBe CustomerVatStatus.PRIVATE_PERSON
        privateBuyer.name shouldBe null
        aam.supplier.individualExemption shouldBe true
        rate(aam) shouldBe VatRate.Exemption("AAM", "Alanyi adómentes")

        val storno = fetched.getValue(number(4))
        storno.operation shouldBe InvoiceOperation.STORNO
        storno.modification shouldBe ModificationReference(number(1), modifyWithoutMaster = false, modificationIndex = 1)
        storno.lines.single().modificationReference shouldBe LineModificationReference(2, LineOperation.CREATE)
        storno.summary.grossAmountHuf!! shouldBeEqualComparingTo BigDecimal("-127000")
    }

    @Test
    @Order(6)
    fun `the chain digest of the domestic invoice lists the invoice and its storno`() {
        val chain = osa.queryAllInvoiceChainDigests(number(1), InvoiceDirection.OUTBOUND)
        report += "chain ${number(1)}: " +
            "${chain.map { "${it.invoiceNumber} ${it.operation} index=${it.modificationIndex} maxLine=${it.maxLineNumber}" }}"
        chain.map { it.invoiceNumber to it.operation }.toSet() shouldBe setOf(
            number(1) to InvoiceOperation.CREATE,
            number(4) to InvoiceOperation.STORNO,
        )
    }

    @Test
    @Order(7)
    fun `eÁFA tax code catalogue for today`() = eafa("queryTaxCodeCatalog") { client ->
        val catalog = client.queryTaxCodeCatalog(today)
        report += "eÁFA queryTaxCodeCatalog $today: ${catalog.taxCodes.size} codes, valid ${catalog.validFrom} .. ${catalog.validTo}"
        catalog.taxCodes.filter { code -> code.descriptions.values.any { RELEVANT.containsMatchIn(it) } }.take(40).forEach { code ->
            report += "  ${code.standardTaxCode} payable=${code.payable} deductible=${code.deductible} sheet=${code.mandatorySubpage} " +
                "lines=${code.declarationLines.map { it.lineNumber }} :: ${code.descriptions["HU"]}"
        }
        (catalog.taxCodes.isNotEmpty()) shouldBe true
    }

    @Test
    @Order(8)
    fun `eÁFA tax codes of the seeded invoices`() = eafa("queryInvoiceTaxCode") { client ->
        check(seeded.isNotEmpty()) { "nothing was seeded" }
        seeded.keys.forEach { number ->
            val result = awaitTaxCodes(client, number)
            report += "eÁFA queryInvoiceTaxCode $number: known=${result.invoice != null}, codes=" +
                result.taxCodes.map { c ->
                    "${c.standardTaxCode}@line${c.lineNumber} ${c.positions.map { "${it.type} base=${it.taxBase} tax=${it.taxAmount}" }}"
                } +
                ", warnings=${result.warnings.map(::describe)}"
        }
    }

    @Test
    @Order(9)
    fun `eÁFA declaration list for the last 35 days`() = eafa("queryDeclarationList") { client ->
        val list = client.queryDeclarationList(today.minusDays(34), today)
        report += "eÁFA queryDeclarationList ${today.minusDays(34)} .. $today: ${list.size} item(s) " +
            "${list.map { "${it.schema} ${it.periodStart}..${it.periodEnd} v${it.version}" }}"
    }

    private fun submitAndAwait(invoices: List<Pair<SeedInvoice, InvoiceOperation>>) {
        val transactionId = osa.manageInvoice(invoices.map { (invoice, operation) -> InvoiceSubmission(operation, invoice.toXml()) })
        val status = awaitFinal(transactionId)
        status.results.forEach { r ->
            val (invoice, operation) = invoices[r.index - 1]
            report += "manageInvoice ${invoice.invoiceNumber} ($operation): transaction $transactionId, ${r.status}"
            (r.technicalMessages + r.businessMessages).forEach { report += "  ${describe(it)}" }
        }
        status.results.filter { it.status != InvoiceProcessingStatus.DONE }.takeIf { it.isNotEmpty() }?.let { rejected ->
            val details = rejected.map {
                invoices[it.index - 1].first.invoiceNumber + " " + it.status + " " +
                    (it.technicalMessages + it.businessMessages).map(::describe)
            }
            fail("NAV did not accept: $details")
        }
        invoices.forEach { (invoice, operation) -> seeded[invoice.invoiceNumber] = invoice to operation }
    }

    private fun awaitFinal(transactionId: String): TransactionStatus {
        var delayMs = 2_000L
        repeat(40) {
            val status = osa.queryTransactionStatus(transactionId)
            if (status.isFinal) return status
            Thread.sleep(delayMs)
            delayMs = minOf(delayMs * 3 / 2, 10_000L)
        }
        fail("transaction $transactionId was still not final after polling")
    }

    /** eÁFA builds its view of an invoice asynchronously; give it a little while before reporting an empty answer. */
    private fun awaitTaxCodes(client: EafaClient, number: String): InvoiceTaxCodes {
        var result = client.queryInvoiceTaxCode(number, InvoiceDirection.OUTBOUND)
        repeat(6) {
            if (result.invoice != null) return result
            Thread.sleep(10_000L)
            result = client.queryInvoiceTaxCode(number, InvoiceDirection.OUTBOUND)
        }
        return result
    }

    /**
     * Runs an eÁFA query. A missing eÁFA right or a rejection by NAV's gateway firewall is recorded and
     * stops the test as skipped (nothing to fix in this code: the owner must grant the right or call from
     * a network NAV accepts); an unsupported requestVersion "1.0" is retried once with "2.0" and reported.
     */
    private fun eafa(operation: String, block: (EafaClient) -> Unit) {
        try {
            block(EafaClient(env.eafa(), Clock.systemUTC()))
        } catch (e: NavApiException) {
            when {
                e.gatewaySupportId != null -> {
                    report += "eÁFA $operation: REJECTED BY NAV's GATEWAY before reaching eÁFA " +
                        "(support ID ${e.gatewaySupportId}); not a permission or request error"
                    Assumptions.abort<Unit>(
                        "eÁFA $operation: NAV's gateway rejected the request from this network, support ID ${e.gatewaySupportId}",
                    )
                }
                e.isMissingPermission -> {
                    report += "eÁFA $operation: NO PERMISSION (${e.errorCode}: ${e.navMessage})"
                    Assumptions.abort<Unit>("eÁFA $operation refused for missing permission: ${e.errorCode}")
                }
                e.errorCode == "INVALID_REQUEST_VERSION" || e.errorCode == "REQUEST_VERSION_NOT_ALLOWED" -> {
                    report += "eÁFA $operation: requestVersion 1.0 refused (${e.errorCode}); retrying with 2.0"
                    block(EafaClient(env.eafa(requestVersion = "2.0"), Clock.systemUTC()))
                }
                else -> {
                    report += "eÁFA $operation: FAILED ${e.message}"
                    throw e
                }
            }
        }
    }

    private fun party(info: TaxpayerInfo, communityVatNumber: String?): SeedParty {
        val address = (info.addresses.firstOrNull { it.type == "HQ" } ?: info.addresses.firstOrNull())?.address
            ?: fail("NAV has no address for taxpayer ${info.taxNumber}")
        return SeedParty(
            name = info.name ?: fail("NAV has no name for taxpayer ${info.taxNumber}"),
            taxNumber = info.taxNumberDetail ?: fail("NAV has no tax number detail for taxpayer ${info.taxNumber}"),
            address = address,
            communityVatNumber = communityVatNumber,
        )
    }

    private fun rate(invoice: NavInvoice): VatRate = invoice.lines.single().amounts.shouldBeInstanceOf<LineAmounts.Normal>().vatRate

    private fun describe(m: NavValidationMessage) =
        "${m.resultCode} ${m.errorCode.orEmpty()}: ${m.message.orEmpty()}" +
            (m.pointer?.let { " [tag=${it.tag} value=${it.value} line=${it.line}]" } ?: "")

    companion object {
        /** Magyar Telekom Nyrt., a long-standing public tax number, used as the domestic B2B test customer. */
        private const val CUSTOMER_TAX_NUMBER = "10773381"

        private val RELEVANT = Regex("27|37|[Aa]lanyi|AAM|[Kk]özösségi", RegexOption.IGNORE_CASE)
    }
}
