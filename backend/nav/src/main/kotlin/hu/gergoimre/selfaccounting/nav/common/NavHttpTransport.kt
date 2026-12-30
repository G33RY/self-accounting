package hu.gergoimre.selfaccounting.nav.common

import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** Timeouts for NAV calls. NAV's absolute server timeout is 60 s (Online Számla spec §1.6). */
data class NavHttpConfig(
    val connectTimeout: Duration = DEFAULT_CONNECT_TIMEOUT,
    val requestTimeout: Duration = DEFAULT_REQUEST_TIMEOUT,
) {
    private companion object {
        val DEFAULT_CONNECT_TIMEOUT: Duration = Duration.ofSeconds(10)

        /** Above NAV's own 60 s server timeout, so NAV answers before the client gives up. */
        val DEFAULT_REQUEST_TIMEOUT: Duration = Duration.ofSeconds(70)
    }
}

class NavHttpResponse(
    val status: Int,
    val body: ByteArray,
)

/**
 * POSTs XML to NAV in exactly one attempt. It never waits or retries: a failed call fails its caller,
 * and the caller's own retry decides when to try again (in the app, the nav-sync job and its RetryPolicy).
 */
class NavHttpTransport(
    private val config: NavHttpConfig = NavHttpConfig(),
    private val httpClient: HttpClient = HttpClient.newBuilder().connectTimeout(config.connectTimeout).build(),
) {
    /**
     * Sends the request once and returns NAV's response, whatever its status: the caller turns NAV's
     * error XML into a [NavApiException]. Throws [NavTransportException] when no response arrives.
     */
    fun post(
        uri: URI,
        body: ByteArray,
    ): NavHttpResponse = send(uri, "application/xml", body)

    /**
     * Sends a `multipart/form-data` request of two parts: the request [xml] (`application/xml`) and
     * the [file] bytes (`application/octet-stream`), as eÁFA's file uploads require (spec 2.4, p. 24;
     * APIGW 2.5). NAV names neither form field; `body` and `file` are the names NAV's own sample
     * client (eVAT repository, `nav_efa_m2m_ps`) uses.
     */
    fun postMultipart(
        uri: URI,
        xml: ByteArray,
        file: ByteArray,
        fileName: String,
    ): NavHttpResponse {
        val boundary = "nav-" + NavRequestAuth.randomRequestId()
        val body =
            java.io.ByteArrayOutputStream().apply {
                fun text(s: String) = write(s.toByteArray(Charsets.UTF_8))
                text("--$boundary\r\nContent-Disposition: form-data; name=\"body\"\r\nContent-Type: application/xml\r\n\r\n")
                write(xml)
                text("\r\n--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$fileName\"\r\n")
                text("Content-Type: application/octet-stream\r\n\r\n")
                write(file)
                text("\r\n--$boundary--\r\n")
            }
        return send(uri, "multipart/form-data; boundary=$boundary", body.toByteArray())
    }

    private fun send(
        uri: URI,
        contentType: String,
        body: ByteArray,
    ): NavHttpResponse {
        val request =
            HttpRequest
                .newBuilder(uri)
                .timeout(config.requestTimeout)
                .header("Content-Type", contentType)
                .header("Accept", "application/xml")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build()
        val response =
            try {
                httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray())
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw NavTransportException("interrupted while calling NAV", e)
            } catch (e: IOException) {
                throw NavTransportException("NAV request to ${uri.path} failed: ${e.message}", e)
            }
        return NavHttpResponse(response.statusCode(), response.body() ?: ByteArray(0))
    }
}
