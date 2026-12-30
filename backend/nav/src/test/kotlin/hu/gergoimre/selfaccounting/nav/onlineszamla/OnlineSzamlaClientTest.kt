package hu.gergoimre.selfaccounting.nav.onlineszamla

import hu.gergoimre.selfaccounting.nav.FakeNavServer
import hu.gergoimre.selfaccounting.nav.TEST_SOFTWARE
import hu.gergoimre.selfaccounting.nav.FakeNavServer.Companion.assertValidApiRequest
import hu.gergoimre.selfaccounting.nav.FakeNavServer.Companion.osaResponse
import hu.gergoimre.selfaccounting.nav.FakeNavServer.Companion.tag
import hu.gergoimre.selfaccounting.nav.Samples
import hu.gergoimre.selfaccounting.nav.common.NavApiException
import hu.gergoimre.selfaccounting.nav.common.NavCredentials
import hu.gergoimre.selfaccounting.nav.common.NavCrypto
import hu.gergoimre.selfaccounting.nav.common.NavTransportException
import hu.gergoimre.selfaccounting.nav.common.NavValidationMessage
import hu.gergoimre.selfaccounting.nav.common.NavValidationPointer
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

class OnlineSzamlaClientTest {
    private val nav = FakeNavServer()
    private val credentials = NavCredentials(
        login = "testlogin01",
        password = "test-password",
        signKey = "ab-cdef-0123456789abcdef0123TEST",
        exchangeKey = "0123456789ABCDEF",
        taxNumber = "12345676",
    )
    private val now = Instant.parse("2026-12-27T10:00:00Z")
    private val counter = AtomicInteger()
    private val client = OnlineSzamlaClient(
        config = OnlineSzamlaConfig(nav.baseUrl, credentials, TEST_SOFTWARE),
        clock = Clock.fixed(now, ZoneOffset.UTC),
        requestIds = { "REQ${counter.incrementAndGet()}" },
    )

    @AfterEach
    fun stop() = nav.close()

    private fun encryptedToken(token: String): String {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(credentials.exchangeKey.toByteArray(), "AES"))
        return Base64.getEncoder().encodeToString(cipher.doFinal(token.toByteArray()))
    }

    private fun tokenReply(token: String = "token-123") = osaResponse(
        "TokenExchangeResponse",
        body = "<encodedExchangeToken>${encryptedToken(token)}</encodedExchangeToken>" +
            "<tokenValidityFrom>2026-12-27T10:00:00.000Z</tokenValidityFrom><tokenValidityTo>2026-12-27T10:05:00.000Z</tokenValidityTo>",
    )

    @Test
    fun `every request carries the NAV header, the password hash and a signature over requestId, UTC timestamp and signing key`() {
        nav.on("tokenExchange") { tokenReply() }

        client.tokenExchange()

        val request = nav.requestsFor("tokenExchange").single()
        assertValidApiRequest(request)
        tag(request, "requestId") shouldBe "REQ1"
        tag(request, "timestamp") shouldBe "2026-12-27T10:00:00.000Z"
        tag(request, "requestVersion") shouldBe "3.0"
        tag(request, "headerVersion") shouldBe "1.0"
        tag(request, "passwordHash") shouldBe NavCrypto.sha512("test-password")
        request shouldContain "cryptoType=\"SHA-512\""
        request shouldContain "cryptoType=\"SHA3-512\""
        tag(request, "requestSignature") shouldBe NavCrypto.sha3x512("REQ1" + "20261227100000" + credentials.signKey)
        tag(request, "softwareId") shouldBe "HU12345676-TEST001"
        tag(request, "softwareDevTaxNumber") shouldBe "12345676"
        request.contains(credentials.password) shouldBe false
        request.contains(credentials.signKey) shouldBe false
    }

    @Test
    fun `tokenExchange decrypts the token with the exchange key`() {
        nav.on("tokenExchange") { tokenReply("b1aca173-d9e8-4561-9237-0511eed99eaa2P0ZHLXBRI2U") }

        val token = client.tokenExchange()

        token.token shouldBe "b1aca173-d9e8-4561-9237-0511eed99eaa2P0ZHLXBRI2U"
        token.validTo shouldBe Instant.parse("2026-12-27T10:05:00Z")
        token.toString().contains(token.token) shouldBe false
    }

    @Test
    fun `manageInvoice sends the decrypted token and signs the operations with their SHA3-512 index hashes`() {
        nav.on("tokenExchange") { tokenReply("token-xyz") }
        nav.on("manageInvoice") { osaResponse("ManageInvoiceResponse", body = "<transactionId>TX0001</transactionId>") }
        val invoice = Samples.bytes("data-tagorszagi-devizas-szamla.xml")
        val storno = Samples.bytes("data-modositas-es-ervenytelenites-1.xml")

        val transactionId = client.manageInvoice(
            listOf(InvoiceSubmission(InvoiceOperation.CREATE, invoice), InvoiceSubmission(InvoiceOperation.STORNO, storno)),
        )

        transactionId shouldBe "TX0001"
        val request = nav.requestsFor("manageInvoice").single()
        assertValidApiRequest(request)
        tag(request, "exchangeToken") shouldBe "token-xyz"
        val sent = Regex("<(?:\\w+:)?invoiceData>([^<]+)<").findAll(request).map { it.groupValues[1] }.toList()
        sent shouldContainExactly listOf(Base64.getEncoder().encodeToString(invoice), Base64.getEncoder().encodeToString(storno))
        val requestId = tag(request, "requestId")!!
        tag(request, "requestSignature") shouldBe NavCrypto.requestSignature(
            requestId,
            now,
            credentials.signKey,
            listOf(NavCrypto.operationHash("CREATE", sent[0]), NavCrypto.operationHash("STORNO", sent[1])),
        )
    }

    @Test
    fun `manageInvoice is not retried when NAV answers with a server error, so an invoice is never reported twice`() {
        nav.on("tokenExchange") { tokenReply() }
        nav.on("manageInvoice", status = 500) {
            osaResponse("GeneralErrorResponse", funcCode = "ERROR", errorCode = "OPERATION_FAILED", message = "Váratlan hiba")
        }

        val error = shouldThrow<NavApiException> {
            client.manageInvoice(listOf(InvoiceSubmission(InvoiceOperation.CREATE, Samples.bytes("data-tagorszagi-devizas-szamla.xml"))))
        }

        error.errorCode shouldBe "OPERATION_FAILED"
        nav.requestsFor("manageInvoice") shouldHaveSize 1
    }

    @Test
    fun `NAV error responses become a typed exception with funcCode, errorCode, message and technical validation messages`() {
        nav.on("queryTaxpayer", status = 400) {
            osaResponse(
                "GeneralErrorResponse",
                funcCode = "ERROR",
                errorCode = "INVALID_REQUEST_SIGNATURE",
                message = "Helytelen kérés aláírás",
                body = "<technicalValidationMessages><common:validationResultCode>ERROR</common:validationResultCode>" +
                    "<common:validationErrorCode>SCHEMA_VIOLATION</common:validationErrorCode>" +
                    "<common:message>bad</common:message></technicalValidationMessages>",
            )
        }

        val error = shouldThrow<NavApiException> { client.queryTaxpayer("12345678") }

        error.operation shouldBe "queryTaxpayer"
        error.httpStatus shouldBe 400
        error.funcCode shouldBe "ERROR"
        error.errorCode shouldBe "INVALID_REQUEST_SIGNATURE"
        error.navMessage shouldBe "Helytelen kérés aláírás"
        error.technicalValidationMessages shouldContainExactly listOf(NavValidationMessage("ERROR", "SCHEMA_VIOLATION", "bad"))
        nav.requestsFor("queryTaxpayer") shouldHaveSize 1
    }

    @Test
    fun `a transient server error on a query comes back after one request as the client's error, for the caller to retry`() {
        nav.on("queryTaxpayer", status = 500) { osaResponse("GeneralErrorResponse", funcCode = "ERROR", errorCode = "OPERATION_FAILED") }

        val error = shouldThrow<NavApiException> { client.queryTaxpayer("12345678") }

        error.httpStatus shouldBe 500
        error.errorCode shouldBe "OPERATION_FAILED"
        nav.requestsFor("queryTaxpayer") shouldHaveSize 1
    }

    @Test
    fun `a server error that describes the request is not retried`() {
        nav.on("queryInvoiceData", status = 500) {
            osaResponse("GeneralErrorResponse", funcCode = "ERROR", errorCode = "MULTIPLE_QUERY_RESULT_FOUND")
        }

        shouldThrow<NavApiException> { client.queryInvoiceData("A1", InvoiceDirection.OUTBOUND) }
            .errorCode shouldBe "MULTIPLE_QUERY_RESULT_FOUND"
        nav.requestsFor("queryInvoiceData") shouldHaveSize 1
    }

    @Test
    fun `NAV's rate limit answer comes back after one request as the client's error`() {
        nav.on("queryTaxpayer", status = 429) { "" }

        val error = shouldThrow<NavApiException> { client.queryTaxpayer("12345678") }

        error.httpStatus shouldBe 429
        nav.requestsFor("queryTaxpayer") shouldHaveSize 1
    }

    @Test
    fun `a connection NAV drops without answering is one attempt and a transport error`() {
        nav.dropConnection("queryTaxpayer")

        shouldThrow<NavTransportException> { client.queryTaxpayer("12345678") }

        nav.requestsFor("queryTaxpayer") shouldHaveSize 1
    }

    @Test
    fun `a 70-day range is split into two 35-day windows and every page of each is read`() {
        repeat(4) {
            nav.on("queryInvoiceDigest") { request ->
                val from = tag(request, "dateFrom")!!
                val page = tag(request, "page")!!
                osaResponse(
                    "QueryInvoiceDigestResponse",
                    body = """
                    <invoiceDigestResult><currentPage>$page</currentPage><availablePage>2</availablePage>
                      <invoiceDigest><invoiceNumber>INV-$from-$page</invoiceNumber><invoiceOperation>CREATE</invoiceOperation><invoiceCategory>NORMAL</invoiceCategory>
                        <invoiceIssueDate>$from</invoiceIssueDate><supplierTaxNumber>11111111</supplierTaxNumber><supplierName>Szállító Kft</supplierName>
                        <invoiceNetAmountHUF>1000</invoiceNetAmountHUF><insDate>2026-03-01T10:00:00.000Z</insDate></invoiceDigest>
                    </invoiceDigestResult>
                    """.trimIndent(),
                )
            }
        }

        val digests = client.queryAllInvoiceDigests(InvoiceDirection.INBOUND, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 11))

        digests.map { it.invoiceNumber } shouldContainExactly listOf(
            "INV-2026-01-01-1", "INV-2026-01-01-2", "INV-2026-02-05-1", "INV-2026-02-05-2",
        )
        val requests = nav.requestsFor("queryInvoiceDigest")
        requests.forEach(::assertValidApiRequest)
        requests.map { Triple(tag(it, "dateFrom"), tag(it, "dateTo"), tag(it, "page")) } shouldContainExactly listOf(
            Triple("2026-01-01", "2026-02-04", "1"),
            Triple("2026-01-01", "2026-02-04", "2"),
            Triple("2026-02-05", "2026-03-11", "1"),
            Triple("2026-02-05", "2026-03-11", "2"),
        )
        requests.forEach { tag(it, "invoiceDirection") shouldBe "INBOUND" }
    }

    @Test
    fun `the receipt-time sync splits a 40-day range into windows and lists an invoice on a shared boundary once`() {
        repeat(2) {
            nav.on("queryInvoiceDigest") {
                osaResponse(
                    "QueryInvoiceDigestResponse",
                    body = "<invoiceDigestResult><currentPage>1</currentPage><availablePage>1</availablePage>" +
                        "<invoiceDigest><invoiceNumber>EDGE-1</invoiceNumber><invoiceOperation>CREATE</invoiceOperation>" +
                        "<invoiceCategory>NORMAL</invoiceCategory>" +
                        "<invoiceIssueDate>2026-01-01</invoiceIssueDate><supplierTaxNumber>11111111</supplierTaxNumber>" +
                        "<supplierName>Szállító Kft</supplierName>" +
                        "<insDate>2026-02-05T00:00:00.000Z</insDate></invoiceDigest></invoiceDigestResult>",
                )
            }
        }
        val from = Instant.parse("2026-01-01T00:00:00Z")

        val digests = client.queryAllInvoiceDigestsByInsDate(InvoiceDirection.INBOUND, from, from.plus(Duration.ofDays(40)))

        digests.map { it.invoiceNumber } shouldContainExactly listOf("EDGE-1")
        val requests = nav.requestsFor("queryInvoiceDigest")
        requests.forEach(::assertValidApiRequest)
        requests.map { tag(it, "dateTimeFrom") to tag(it, "dateTimeTo") } shouldContainExactly listOf(
            "2026-01-01T00:00:00.000Z" to "2026-02-05T00:00:00.000Z",
            "2026-02-05T00:00:00.000Z" to "2026-02-10T00:00:00.000Z",
        )
    }

    @Test
    fun `queryInvoiceData unpacks gzip-compressed invoice data and keeps NAV's audit data`() {
        val plain = Samples.bytes("data-tagorszagi-devizas-szamla.xml")
        val gzipped = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(plain) } }.toByteArray()
        nav.on("queryInvoiceData") {
            osaResponse(
                "QueryInvoiceDataResponse",
                body = """
                <invoiceDataResult>
                  <invoiceData>${Base64.getEncoder().encodeToString(gzipped)}</invoiceData>
                  <auditData><insdate>2021-05-16T08:00:00.000Z</insdate><insCusUser>user</insCusUser><source>MGM</source>
                    <transactionId>TX42</transactionId><index>1</index><originalRequestVersion>3.0</originalRequestVersion></auditData>
                  <compressedContentIndicator>true</compressedContentIndicator>
                </invoiceDataResult>
                """.trimIndent(),
            )
        }

        val result = client.queryInvoiceData(
            "2021/00345",
            InvoiceDirection.INBOUND,
            supplierTaxNumber = "99999999",
            operation = InvoiceOperation.CREATE,
        )!!

        val invoice = result.single()
        invoice.invoiceNumber shouldBe "2021/00345"
        invoice.direction shouldBe InvoiceDirection.INBOUND
        invoice.operation shouldBe InvoiceOperation.CREATE
        invoice.audit shouldBe AuditData(Instant.parse("2021-05-16T08:00:00Z"), "TX42", 1, null, "MGM", "3.0")
        result.invoiceDataXml shouldBe plain
        val request = nav.requestsFor("queryInvoiceData").single()
        assertValidApiRequest(request)
        tag(request, "supplierTaxNumber") shouldBe "99999999"
    }

    @Test
    fun `queryInvoiceData returns null when NAV has no such invoice`() {
        nav.on("queryInvoiceData") { osaResponse("QueryInvoiceDataResponse") }

        client.queryInvoiceData("NOPE", InvoiceDirection.OUTBOUND).shouldBeNull()
    }

    @Test
    fun `transaction status lists each invoice's processing state and NAV's warnings`() {
        nav.on("queryTransactionStatus") {
            osaResponse(
                "QueryTransactionStatusResponse",
                body = """
                <processingResults>
                  <processingResult><index>1</index><invoiceStatus>DONE</invoiceStatus>
                    <businessValidationMessages><validationResultCode>WARN</validationResultCode><validationErrorCode>INCORRECT_CITY_ZIPCODE</validationErrorCode>
                      <message>Hibás irányítószám</message><pointer><tag>customerAddress</tag><value>1234</value><line>2</line></pointer></businessValidationMessages>
                    <compressedContentIndicator>false</compressedContentIndicator></processingResult>
                  <processingResult><index>2</index><invoiceStatus>ABORTED</invoiceStatus>
                    <technicalValidationMessages><common:validationResultCode>ERROR</common:validationResultCode><common:validationErrorCode>SCHEMA_VIOLATION</common:validationErrorCode><common:message>x</common:message></technicalValidationMessages>
                    <compressedContentIndicator>false</compressedContentIndicator></processingResult>
                  <originalRequestVersion>3.0</originalRequestVersion>
                </processingResults>
                """.trimIndent(),
            )
        }

        val status = client.queryTransactionStatus("TX1")

        status.isFinal shouldBe true
        status.results.map { it.status } shouldContainExactly listOf(InvoiceProcessingStatus.DONE, InvoiceProcessingStatus.ABORTED)
        status.results[0].businessMessages shouldContainExactly listOf(
            NavValidationMessage(
                "WARN",
                "INCORRECT_CITY_ZIPCODE",
                "Hibás irányítószám",
                NavValidationPointer("customerAddress", "1234", 2, null),
            ),
        )
        status.results[1].technicalMessages.single().errorCode shouldBe "SCHEMA_VIOLATION"
        assertValidApiRequest(nav.requestsFor("queryTransactionStatus").single())
    }

    @Test
    fun `chain digest lists the base invoice and its storno`() {
        nav.on("queryInvoiceChainDigest") {
            osaResponse(
                "QueryInvoiceChainDigestResponse",
                body = """
                <invoiceChainDigestResult><currentPage>1</currentPage><availablePage>1</availablePage>
                  <invoiceChainElement><invoiceChainDigest><invoiceNumber>A1</invoiceNumber><invoiceOperation>CREATE</invoiceOperation>
                    <supplierTaxNumber>12345676</supplierTaxNumber><customerTaxNumber>10773381</customerTaxNumber><insDate>2026-12-27T09:00:00.000Z</insDate></invoiceChainDigest>
                    <invoiceLines><maxLineNumber>1</maxLineNumber></invoiceLines></invoiceChainElement>
                  <invoiceChainElement><invoiceChainDigest><invoiceNumber>A2</invoiceNumber><invoiceOperation>STORNO</invoiceOperation>
                    <supplierTaxNumber>12345676</supplierTaxNumber><insDate>2026-12-27T09:05:00.000Z</insDate></invoiceChainDigest>
                    <invoiceReferenceData><originalInvoiceNumber>A1</originalInvoiceNumber><modifyWithoutMaster>false</modifyWithoutMaster><modificationIndex>1</modificationIndex></invoiceReferenceData></invoiceChainElement>
                </invoiceChainDigestResult>
                """.trimIndent(),
            )
        }

        val chain = client.queryAllInvoiceChainDigests("A1", InvoiceDirection.OUTBOUND)

        chain.map { it.invoiceNumber to it.operation } shouldContainExactly listOf(
            "A1" to InvoiceOperation.CREATE,
            "A2" to InvoiceOperation.STORNO,
        )
        chain[1].originalInvoiceNumber shouldBe "A1"
        chain[1].modificationIndex shouldBe 1
        assertValidApiRequest(nav.requestsFor("queryInvoiceChainDigest").single())
    }

    @Test
    fun `queryTaxpayer returns name, tax number parts and addresses`() {
        nav.on("queryTaxpayer") {
            osaResponse(
                "QueryTaxpayerResponse",
                body = """
                <infoDate>2026-01-01T00:00:00.000Z</infoDate><taxpayerValidity>true</taxpayerValidity>
                <taxpayerData><taxpayerName>Teszt Kft</taxpayerName>
                  <taxNumberDetail><base:taxpayerId xmlns:base="http://schemas.nav.gov.hu/OSA/3.0/base">12345678</base:taxpayerId><base:vatCode xmlns:base="http://schemas.nav.gov.hu/OSA/3.0/base">2</base:vatCode><base:countyCode xmlns:base="http://schemas.nav.gov.hu/OSA/3.0/base">41</base:countyCode></taxNumberDetail>
                  <incorporation>ORGANIZATION</incorporation>
                  <taxpayerAddressList><taxpayerAddressItem><taxpayerAddressType>HQ</taxpayerAddressType>
                    <taxpayerAddress xmlns:base="http://schemas.nav.gov.hu/OSA/3.0/base"><base:countryCode>HU</base:countryCode><base:postalCode>1111</base:postalCode><base:city>Budapest</base:city><base:streetName>Fő</base:streetName><base:publicPlaceCategory>utca</base:publicPlaceCategory><base:number>1</base:number></taxpayerAddress>
                  </taxpayerAddressItem></taxpayerAddressList>
                </taxpayerData>
                """.trimIndent(),
            )
        }

        val taxpayer = client.queryTaxpayer("12345678")

        taxpayer.valid shouldBe true
        taxpayer.taxNumberDetail shouldBe HuTaxNumber("12345678", "2", "41")
        taxpayer.incorporation shouldBe TaxpayerIncorporation.ORGANIZATION
        taxpayer.addresses.single() shouldBe TaxpayerAddress("HQ", Address("HU", "1111", "Budapest", null, "Fő utca 1"))
    }
}
