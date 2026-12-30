package hu.gergoimre.selfaccounting.app.intake

import hu.gergoimre.selfaccounting.app.IntegrationTest
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.http.HttpHeaders
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.UUID

/**
 * The 20 MiB request limits against the real Tomcat (MockMvc skips the container's multipart
 * parsing): exactly 20 MiB is accepted, one byte more is 413, for e-mail intake and uploads alike.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "app.scheduling.enabled=false",
        "app.storage.kind=local",
        "app.telegram.bot-token=",
        "app.anthropic.api-key=",
        "app.owner-tax-id=8123456789",
        "app.nav.tax-number=12345676-1-42",
    ],
)
class RequestSizeLimitsIT : IntegrationTest() {
    @LocalServerPort
    var port: Int = 0

    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()

    @Test
    fun `an e-mail of exactly 20 MiB is accepted`() {
        val response = postMail(mailOfSize(LIMIT))
        response.statusCode() shouldBe 202
        count("question", "kind = 'EMAIL_WITHOUT_ATTACHMENT'") shouldBe 1
    }

    @Test
    fun `an e-mail one byte over 20 MiB is rejected with 413`() {
        postMail(mailOfSize(LIMIT + 1)).statusCode() shouldBe 413
    }

    @Test
    fun `an over-limit e-mail sent without Content-Length is rejected with 413`() {
        val body = mailOfSize(LIMIT + 1)
        val request =
            HttpRequest
                .newBuilder(URI.create("http://localhost:$port/api/v1/intake/email"))
                .header(HttpHeaders.AUTHORIZATION, serviceToken())
                .header("Content-Type", "message/rfc822")
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .timeout(Duration.ofMinutes(1))
                .POST(HttpRequest.BodyPublishers.ofInputStream { ByteArrayInputStream(body) })
                .build()
        http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode() shouldBe 413
    }

    @Test
    fun `an uploaded file of exactly 20 MiB is accepted and stored`() {
        val response = upload(pdfOfSize(LIMIT))
        response.statusCode() shouldBe 200
        count("document", "size_bytes = $LIMIT") shouldBe 1
    }

    @Test
    fun `an uploaded file one byte over 20 MiB is rejected with 413`() {
        upload(pdfOfSize(LIMIT + 1)).statusCode() shouldBe 413
        count("document") shouldBe 0
    }

    private fun postMail(body: ByteArray): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI.create("http://localhost:$port/api/v1/intake/email"))
                .header(HttpHeaders.AUTHORIZATION, serviceToken())
                .header("Content-Type", "message/rfc822")
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .timeout(Duration.ofMinutes(1))
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun upload(file: ByteArray): HttpResponse<String> {
        val boundary = "----self-accounting-test-boundary"
        val partHeader =
            "--$boundary\r\nContent-Disposition: form-data; " +
                "name=\"files\"; filename=\"big.pdf\"\r\nContent-Type: application/pdf\r\n\r\n"
        val body =
            ByteArrayOutputStream()
                .apply {
                    write(partHeader.toByteArray())
                    write(file)
                    write("\r\n--$boundary--\r\n".toByteArray())
                }.toByteArray()
        return http.send(
            HttpRequest
                .newBuilder(URI.create("http://localhost:$port/api/v1/documents"))
                .header(HttpHeaders.AUTHORIZATION, personToken())
                .header("Content-Type", "multipart/form-data; boundary=$boundary")
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .timeout(Duration.ofMinutes(1))
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )
    }

    companion object {
        private const val LIMIT = 20 * 1024 * 1024

        /** A real message padded in the multipart epilogue (after the closing boundary), which readers ignore. */
        fun mailOfSize(size: Int): ByteArray {
            val mail = TestMails.mail("szallito@example.com", "Nagy levél")
            require(mail.size < size)
            return mail + ByteArray(size - mail.size) { if (it % 78 == 77) '\n'.code.toByte() else 'x'.code.toByte() }
        }

        fun pdfOfSize(size: Int): ByteArray = TestMails.PDF + ByteArray(size - TestMails.PDF.size) { ' '.code.toByte() }
    }
}
