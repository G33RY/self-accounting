package hu.gergoimre.selfaccounting.nav.eafa

import hu.gergoimre.selfaccounting.nav.FakeNavServer
import hu.gergoimre.selfaccounting.nav.FakeNavServer.Companion.assertValidEafaRequest
import hu.gergoimre.selfaccounting.nav.FakeNavServer.Companion.eafaError
import hu.gergoimre.selfaccounting.nav.FakeNavServer.Companion.eafaResponse
import hu.gergoimre.selfaccounting.nav.FakeNavServer.Companion.tag
import hu.gergoimre.selfaccounting.nav.TEST_SOFTWARE
import hu.gergoimre.selfaccounting.nav.common.NavApiException
import hu.gergoimre.selfaccounting.nav.common.NavCredentials
import hu.gergoimre.selfaccounting.nav.common.NavCrypto
import hu.gergoimre.selfaccounting.nav.common.NavHttpConfig
import hu.gergoimre.selfaccounting.nav.common.NavTransportException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPInputStream

class EafaSubmissionClientTest {
    private val nav = FakeNavServer("/analyticsService/v2")
    private val credentials =
        NavCredentials("testlogin01", "test-password", "ab-cdef-0123456789abcdef0123TEST", "0123456789ABCDEF", "12345676")
    private val counter = AtomicInteger()
    private val config = EafaConfig(nav.baseUrl, credentials, TEST_SOFTWARE)

    private fun client(
        maxPartitionBytes: Int = EafaSubmissionClient.MAX_PARTITION_BYTES,
        http: NavHttpConfig = NavHttpConfig(),
    ) = EafaSubmissionClient(
        config = config.copy(http = http),
        clock = Clock.fixed(Instant.parse("2026-12-27T10:00:00Z"), ZoneOffset.UTC),
        requestIds = { "REQ${counter.incrementAndGet()}" },
        maxPartitionBytes = maxPartitionBytes,
    )

    private val xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><data:VatDeclarationData>invented</data:VatDeclarationData>".toByteArray()
    private val document =
        UploadDocument(DeclarationSchema.VAT_DECLARATION, LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 31), xml)

    @AfterEach
    fun stop() = nav.close()

    /** Bytes gzip cannot shrink, so the partition count follows from their length. */
    private fun incompressible(size: Int) = ByteArray(size).also { java.util.Random(1).nextBytes(it) }

    private fun scriptUpload(uploadId: String = "UPLOAD1") {
        nav.on("manageDeclarationUpload") {
            eafaResponse(
                "ManageDeclarationUploadResponse",
                "<declarationUploadId>$uploadId</declarationUploadId>" +
                    "<declarationUploadValidFrom>2026-12-27T10:00:00.000Z</declarationUploadValidFrom>" +
                    "<declarationUploadValidTo>2026-12-30T10:00:00.000Z</declarationUploadValidTo>",
            )
        }
        nav.on("manageDeclarationPartition") { request ->
            eafaResponse(
                "ManageDeclarationPartitionResponse",
                "<declarationUploadId>$uploadId</declarationUploadId><partition>${tag(request, "partition")}</partition>",
            )
        }
    }

    @Test
    fun `an upload announces the SHA3-512 of the XML before compression, then sends it gzipped as one multipart partition`() {
        scriptUpload()

        val upload = client().upload(document)

        upload.uploadId shouldBe "UPLOAD1"
        val start = nav.requestsFor("manageDeclarationUpload").single()
        assertValidEafaRequest(start)
        tag(start, "partitionCount") shouldBe "1"
        tag(start, "contentHash") shouldBe NavCrypto.sha3x512(xml)
        start.contains("cryptoType=\"SHA3-512\"") shouldBe true
        tag(start, "declarationSchema") shouldBe "VAT_DECLARATION"
        tag(start, "xsdVersion") shouldBe "eardata_2.0"
        tag(start, "requestPeriodStart") shouldBe "2027-03-01"
        tag(start, "requestPeriodEnd") shouldBe "2027-03-31"

        val partition = nav.recordedFor("manageDeclarationPartition").single()
        partition.contentType!! shouldStartWith "multipart/form-data; boundary="
        partition.parts shouldHaveSize 2
        partition.parts[0].headers["content-type"] shouldBe "application/xml"
        partition.parts[1].headers["content-type"] shouldBe "application/octet-stream"
        assertValidEafaRequest(partition.body)
        tag(partition.body, "declarationUploadId") shouldBe "UPLOAD1"
        tag(partition.body, "partition") shouldBe "1"
        GZIPInputStream(ByteArrayInputStream(partition.parts[1].bytes)).readAllBytes() shouldBe xml
    }

    @Test
    fun `a partition is signed with the hash of its octet stream appended, as APIGW 2_4_1 describes`() {
        scriptUpload()

        client().upload(document)

        val partition = nav.recordedFor("manageDeclarationPartition").single()
        val chunkHash = NavCrypto.sha3x512(partition.parts[1].bytes)
        tag(partition.body, "requestSignature") shouldBe NavCrypto.sha3x512("REQ2" + "20261227100000" + credentials.signKey + chunkHash)
    }

    @Test
    fun `a compressed document larger than one partition is split into numbered partitions sent in order`() {
        scriptUpload()
        val big = document.copy(xml = incompressible(4000))

        client(maxPartitionBytes = 1500).upload(big)

        val parts = nav.recordedFor("manageDeclarationPartition")
        parts shouldHaveSize 3
        tag(nav.requestsFor("manageDeclarationUpload").single(), "partitionCount") shouldBe parts.size.toString()
        parts.map { tag(it.body, "partition") } shouldContainExactly (1..parts.size).map { it.toString() }
        val joined = parts.map { it.parts[1].bytes }.reduce(ByteArray::plus)
        GZIPInputStream(ByteArrayInputStream(joined)).readAllBytes() shouldBe big.xml
    }

    @Test
    fun `a document needing more than 16 partitions is refused before anything is sent`() {
        val big = document.copy(xml = incompressible(40_000))

        shouldThrow<IllegalArgumentException> { client(maxPartitionBytes = 1000).upload(big) }

        nav.requests shouldHaveSize 0
    }

    @Test
    fun `finalize asks for no preliminary confirmation and returns the processing ID`() {
        nav.on("manageDeclarationFinalize") {
            eafaResponse("ManageDeclarationFinalizeResponse", "<declarationProcessingId>PROC1</declarationProcessingId>")
        }

        client().finalize("UPLOAD1") shouldBe "PROC1"

        val request = nav.requestsFor("manageDeclarationFinalize").single()
        assertValidEafaRequest(request)
        tag(request, "declarationUploadId") shouldBe "UPLOAD1"
        tag(request, "preliminaryConfirmation") shouldBe "false"
    }

    @Test
    fun `the processing status carries NAV's state, its messages with their analytics line, and the eBEV state`() {
        nav.on("queryDeclarationProcessingStatus") {
            eafaResponse(
                "QueryDeclarationProcessingStatusResponse",
                "<declarationProcessingStatus>" +
                    "<declarationStatus><declarationStatusCode>FINISHED</declarationStatusCode>" +
                    "<declarationStatusMessage>done</declarationStatusMessage></declarationStatus>" +
                    "<businessValidationMessages><validationResultCode>WARN</validationResultCode>" +
                    "<validationErrorCode>PE0001</validationErrorCode><message>tax code differs</message>" +
                    "<pointer><lineNumber>2</lineNumber></pointer></businessValidationMessages>" +
                    "<longRunWarningStatus><longRunWarningStatusCode>POST_EVALUATED</longRunWarningStatusCode>" +
                    "<longRunWarningStatusMessage>ok</longRunWarningStatusMessage></longRunWarningStatus>" +
                    "<declarationUploadId>UPLOAD1</declarationUploadId>" +
                    "<contentHash cryptoType=\"SHA3-512\">ABC</contentHash>" +
                    "<declarationSchema>VAT_DECLARATION</declarationSchema><originalRequestVersion>1.0</originalRequestVersion>" +
                    "<ebevStatus><ebevProcessingStatusCode>EBEV_READY</ebevProcessingStatusCode></ebevStatus>" +
                    "</declarationProcessingStatus>",
            )
        }

        val status = client().processingStatus("PROC1", DeclarationSchema.VAT_DECLARATION)

        assertValidEafaRequest(nav.requestsFor("queryDeclarationProcessingStatus").single())
        status.state shouldBe "FINISHED"
        status.messages.single().resultCode shouldBe "WARN"
        status.messages.single().errorCode shouldBe "PE0001"
        status.messages
            .single()
            .pointer
            ?.line shouldBe 2
        status.longRunWarning shouldBe "POST_EVALUATED"
        status.ebev shouldBe "EBEV_READY"
    }

    @Test
    fun `the version query returns NAV's highest version with its processing ID, or none`() {
        nav.on("queryDeclarationVersion") {
            eafaResponse(
                "QueryDeclarationVersionResponse",
                "<declarationVersion><declarationPeriodStart>2027-03-01</declarationPeriodStart>" +
                    "<declarationPeriodEnd>2027-03-31</declarationPeriodEnd><declarationMethod>BASE</declarationMethod>" +
                    "<declarationFrequency>MONTHLY</declarationFrequency><navCorrection>false</navCorrection>" +
                    "<version>2</version><declarationProcessingId>PROC2</declarationProcessingId></declarationVersion>",
            )
        }
        nav.on("queryDeclarationVersion") { eafaResponse("QueryDeclarationVersionResponse") }
        val query =
            VersionQuery(DeclarationSchema.VAT_DECLARATION, LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 31), "BASE", "MONTHLY", false)

        client().highestVersion(query) shouldBe DeclarationVersion(2, null, null, "PROC2")
        client().highestVersion(query).shouldBeNull()

        val request = nav.requestsFor("queryDeclarationVersion").first()
        assertValidEafaRequest(request)
        tag(request, "declarationMethod") shouldBe "BASE"
        tag(request, "declarationFrequency") shouldBe "MONTHLY"
    }

    @Test
    fun `the A60 version query uses the statement parameters`() {
        nav.on("queryDeclarationVersion") { eafaResponse("QueryDeclarationVersionResponse") }

        client().highestVersion(
            VersionQuery(DeclarationSchema.A60, LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 31), "BASE", "MONTHLY", false),
        )

        val request = nav.requestsFor("queryDeclarationVersion").single()
        assertValidEafaRequest(request)
        tag(request, "statementMethod") shouldBe "BASE"
        tag(request, "statementFrequency") shouldBe "MONTHLY"
    }

    @Test
    fun `submitting returns NAV's content hash, summary in thousands and the BEVFELD receipt`() {
        val bevfeld = "<BEVFELD>invented receipt</BEVFELD>".toByteArray()
        nav.on("manageDeclarationSubmission") {
            eafaResponse(
                "ManageDeclarationSubmissionResponse",
                "<contentHash cryptoType=\"SHA3-512\">HASH1</contentHash>" +
                    "<declarationSummary><eardata:sumAccountedTax>14</eardata:sumAccountedTax>" +
                    "<eardata:sumPayableTax>14</eardata:sumPayableTax></declarationSummary>" +
                    "<bevfeldData>${Base64.getEncoder().encodeToString(bevfeld)}</bevfeldData>",
            )
        }

        val receipt = client().submit(SubmitCommand("PROC1", DeclarationSchema.VAT_DECLARATION))

        val request = nav.requestsFor("manageDeclarationSubmission").single()
        assertValidEafaRequest(request)
        tag(request, "declarationProcessingId") shouldBe "PROC1"
        tag(request, "declarationSchema") shouldBe "VAT_DECLARATION"
        receipt.contentHash shouldBe "HASH1"
        receipt.summary?.accountedTax shouldBe 14L
        receipt.summary?.payableTax shouldBe 14L
        receipt.bevfeld shouldBe bevfeld
    }

    @Test
    fun `the BEVFELD receipt of a submitted return can be read again`() {
        val bevfeld = "<BEVFELD>again</BEVFELD>".toByteArray()
        nav.on("queryDeclarationData") {
            eafaResponse(
                "QueryDeclarationDataResponse",
                "<declarationData><contentHash cryptoType=\"SHA3-512\">HASH1</contentHash>" +
                    "<declarationSchema>VAT_DECLARATION</declarationSchema>" +
                    "<BevfeldData>${Base64.getEncoder().encodeToString(bevfeld)}</BevfeldData>" +
                    "<originalRequestVersion>1.0</originalRequestVersion></declarationData>",
            )
        }

        client().bevfeld("PROC1", DeclarationSchema.VAT_DECLARATION) shouldBe bevfeld
        assertValidEafaRequest(nav.requestsFor("queryDeclarationData").single())
    }

    @Test
    fun `NAV's refusals keep their HTTP status and error code for the caller's retry decision`() {
        nav.on("queryDeclarationProcessingStatus", status = 429) { eafaError("TOO_MANY_REQUESTS") }
        nav.on("manageDeclarationFinalize", status = 500) { eafaError("FILING_ROLE_FORBIDDEN") }

        val tooMany = shouldThrow<NavApiException> { client().processingStatus("PROC1", DeclarationSchema.VAT_DECLARATION) }
        val forbidden = shouldThrow<NavApiException> { client().finalize("UPLOAD1") }

        tooMany.httpStatus shouldBe 429
        tooMany.errorCode shouldBe "TOO_MANY_REQUESTS"
        forbidden.errorCode shouldBe "FILING_ROLE_FORBIDDEN"
    }

    @Test
    fun `a submit NAV does not answer in time fails as a transport error, in one attempt`() {
        nav.hold("manageDeclarationSubmission")

        shouldThrow<NavTransportException> {
            client(http = NavHttpConfig(requestTimeout = Duration.ofMillis(300)))
                .submit(SubmitCommand("PROC1", DeclarationSchema.VAT_DECLARATION))
        }

        nav.requestsFor("manageDeclarationSubmission") shouldHaveSize 1
    }
}
