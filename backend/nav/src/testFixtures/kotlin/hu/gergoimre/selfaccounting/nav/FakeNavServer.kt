package hu.gergoimre.selfaccounting.nav

import com.sun.net.httpserver.HttpServer
import hu.gergoimre.selfaccounting.nav.common.NavSoftware
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import javax.xml.XMLConstants
import javax.xml.transform.stream.StreamSource
import javax.xml.validation.SchemaFactory

/** A fictional developer: tax number 12345676 (check digit valid), software suffix TEST001. */
val TEST_SOFTWARE = NavSoftware(softwareId = "HU12345676-TEST001", softwareDevTaxNumber = "12345676")

/**
 * A local HTTP server standing in for NAV: it records every request and answers from scripted
 * replies, one per call, in order. The last reply for an operation repeats when the script runs out.
 */
class FakeNavServer(
    private val servicePath: String = "/invoiceService/v3",
) : AutoCloseable {
    data class Reply(
        val status: Int,
        val body: String,
    )

    /** One request as NAV would see it; [body] is the XML (for a multipart request, its XML part). */
    class Recorded(
        val operation: String,
        val contentType: String?,
        val bytes: ByteArray,
    ) {
        val parts: List<Part> = contentType?.let(::boundaryOf)?.let { multipartParts(bytes, it) }.orEmpty()
        val body: String get() = String(parts.firstOrNull()?.bytes ?: bytes, Charsets.UTF_8)
    }

    /** One part of a multipart/form-data request. */
    class Part(
        val headers: Map<String, String>,
        val bytes: ByteArray,
    )

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val scripts = ConcurrentHashMap<String, ConcurrentLinkedQueue<(Recorded) -> Reply>>()
    private val last = ConcurrentHashMap<String, (Recorded) -> Reply>()
    private val release = CountDownLatch(1)
    val requests = CopyOnWriteArrayList<Recorded>()

    init {
        // A thread per request, so a held operation does not stop the others. Not an Executors pool: the
        // app's ArchitectureTest bans those, and it scans this test-fixtures jar with the production classes.
        server.executor = Executor { Thread(it, "fake-nav").apply { isDaemon = true }.start() }
        server.createContext(servicePath) { exchange ->
            val operation = exchange.requestURI.path.removePrefix("$servicePath/")
            val recorded = Recorded(operation, exchange.requestHeaders.getFirst("Content-Type"), exchange.requestBody.readAllBytes())
            requests += recorded
            val handler = scripts[operation]?.poll()?.also { last[operation] = it } ?: last[operation]
            val reply = handler?.invoke(recorded) ?: Reply(NOT_SCRIPTED, "")
            if (reply === DROPPED_CONNECTION) {
                exchange.close()
                return@createContext
            }
            if (reply === HELD) {
                // Answers only when the test ends, so the client's own timeout fires first.
                release.await(HOLD_LIMIT_SECONDS, TimeUnit.SECONDS)
                exchange.close()
                return@createContext
            }
            val bytes = reply.body.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/xml")
            exchange.sendResponseHeaders(reply.status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) exchange.responseBody.use { it.write(bytes) }
            exchange.close()
        }
        server.start()
    }

    val baseUrl: URI get() = URI("http://127.0.0.1:${server.address.port}$servicePath")

    fun on(
        operation: String,
        status: Int = 200,
        body: (request: String) -> String,
    ) {
        scripts.computeIfAbsent(operation) { ConcurrentLinkedQueue() }.add { request -> Reply(status, body(request.body)) }
    }

    /** Answers [operation] with a reply chosen from the request, e.g. a different status per tax number. */
    fun answer(
        operation: String,
        reply: (request: String) -> Reply,
    ) {
        scripts.computeIfAbsent(operation) { ConcurrentLinkedQueue() }.add { request -> reply(request.body) }
    }

    /** Forgets every scripted reply and recorded request, for a server shared by a test class. */
    fun reset() {
        scripts.clear()
        last.clear()
        requests.clear()
    }

    /** Reads the next [operation] request, then closes the connection without answering. */
    fun dropConnection(operation: String) {
        scripts.computeIfAbsent(operation) { ConcurrentLinkedQueue() }.add { DROPPED_CONNECTION }
    }

    /** Reads the next [operation] request and does not answer until the server closes: the caller times out. */
    fun hold(operation: String) {
        scripts.computeIfAbsent(operation) { ConcurrentLinkedQueue() }.add { HELD }
    }

    /** Forgets the scripted replies of [operation], so the next ones apply at once. */
    fun reset(operation: String) {
        scripts.remove(operation)
        last.remove(operation)
    }

    fun requestsFor(operation: String): List<String> = requests.filter { it.operation == operation }.map { it.body }

    fun recordedFor(operation: String): List<Recorded> = requests.filter { it.operation == operation }

    /** How many requests each operation received. */
    fun counts(): Map<String, Int> = requests.groupingBy { it.operation }.eachCount()

    override fun close() {
        release.countDown()
        server.stop(0)
    }

    companion object {
        private val DROPPED_CONNECTION = Reply(0, "")
        private val HELD = Reply(0, "held")
        private const val HOLD_LIMIT_SECONDS = 120L

        /** The answer to an operation the test scripted no reply for. */
        private const val NOT_SCRIPTED = 404

        /** The blank line that ends a multipart part's headers. */
        private const val HEADER_END = "\r\n\r\n"

        const val API_NS = "http://schemas.nav.gov.hu/OSA/3.0/api"
        const val COMMON_NS = "http://schemas.nav.gov.hu/NTCA/1.0/common"

        private fun boundaryOf(contentType: String): String? =
            contentType
                .takeIf { it.startsWith("multipart/", ignoreCase = true) }
                ?.split(';')
                ?.map { it.trim() }
                ?.firstOrNull { it.startsWith("boundary=") }
                ?.removePrefix("boundary=")
                ?.trim('"')

        private fun multipartParts(
            body: ByteArray,
            boundary: String,
        ): List<Part> {
            val text = String(body, Charsets.ISO_8859_1)
            return text
                .split("--$boundary")
                .drop(1)
                .filterNot { it.startsWith("--") }
                .map { raw ->
                    val content = raw.removePrefix("\r\n")
                    val headerEnd = content.indexOf(HEADER_END)
                    val headers =
                        content
                            .substring(0, headerEnd)
                            .lines()
                            .filter { it.contains(':') }
                            .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
                    Part(headers, content.substring(headerEnd + HEADER_END.length).removeSuffix("\r\n").toByteArray(Charsets.ISO_8859_1))
                }
        }

        /** An Online Számla API response with header, result and software blocks. */
        fun osaResponse(
            root: String,
            funcCode: String = "OK",
            body: String = "",
            errorCode: String? = null,
            message: String? = null,
        ): String =
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                "<$root xmlns=\"$API_NS\" xmlns:common=\"$COMMON_NS\">" +
                "<common:header><common:requestId>RESP1</common:requestId><common:timestamp>2026-12-27T10:00:00.000Z</common:timestamp>" +
                "<common:requestVersion>3.0</common:requestVersion><common:headerVersion>1.0</common:headerVersion></common:header>" +
                "<common:result><common:funcCode>$funcCode</common:funcCode>" +
                (errorCode?.let { "<common:errorCode>$it</common:errorCode>" } ?: "") +
                (message?.let { "<common:message>$it</common:message>" } ?: "") +
                "</common:result>" +
                "<software><softwareId>HU12345676-TEST001</softwareId><softwareName>x</softwareName>" +
                "<softwareOperation>LOCAL_SOFTWARE</softwareOperation>" +
                "<softwareMainVersion>1</softwareMainVersion><softwareDevName>x</softwareDevName>" +
                "<softwareDevContact>x</softwareDevContact>" +
                "<softwareDevCountryCode>HU</softwareDevCountryCode><softwareDevTaxNumber>1</softwareDevTaxNumber></software>" +
                body +
                "</$root>"

        fun tag(
            xml: String,
            localName: String,
        ): String? = Regex("<(?:\\w+:)?$localName(?:\\s[^>]*)?>([^<]*)</(?:\\w+:)?$localName>").find(xml)?.groupValues?.get(1)

        const val EAR_API_NS = "http://schemas.nav.gov.hu/EAR/2.0/api"

        /** An eÁFA M2M API response with header and result blocks. */
        fun eafaResponse(
            root: String,
            body: String = "",
        ): String =
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                "<$root xmlns=\"$EAR_API_NS\" xmlns:common=\"$COMMON_NS\" xmlns:eardata=\"http://schemas.nav.gov.hu/EAR/2.0/data\"" +
                " xmlns:earbase=\"http://schemas.nav.gov.hu/EAR/2.0/base\">" +
                "<common:header><common:requestId>RESP1</common:requestId><common:timestamp>2026-12-27T10:00:00.000Z</common:timestamp>" +
                "<common:requestVersion>1.0</common:requestVersion><common:headerVersion>1.0</common:headerVersion></common:header>" +
                "<common:result><common:funcCode>OK</common:funcCode></common:result>" +
                body +
                "</$root>"

        /** An eÁFA `GeneralErrorResponse` with [errorCode], as NAV sends it for a refused request. */
        fun eafaError(
            errorCode: String,
            message: String = "refused",
        ): String =
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                "<GeneralErrorResponse xmlns=\"$EAR_API_NS\" xmlns:common=\"$COMMON_NS\">" +
                "<common:header><common:requestId>RESP1</common:requestId><common:timestamp>2026-12-27T10:00:00.000Z</common:timestamp>" +
                "<common:requestVersion>1.0</common:requestVersion><common:headerVersion>1.0</common:headerVersion></common:header>" +
                "<common:result><common:funcCode>ERROR</common:funcCode><common:errorCode>$errorCode</common:errorCode>" +
                "<common:message>$message</common:message></common:result>" +
                "</GeneralErrorResponse>"

        private fun schema(vararg paths: String) =
            SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI).newSchema(
                paths
                    .map {
                        val url = FakeNavServer::class.java.classLoader.getResource(it)!!
                        StreamSource(url.openStream(), url.toExternalForm())
                    }.toTypedArray(),
            )

        private val apiSchema by lazy {
            schema("xsd/ntca/common.xsd", "xsd/osa/invoiceBase.xsd", "xsd/osa/invoiceData.xsd", "xsd/osa/invoiceApi.xsd")
        }

        private val eafaSchema by lazy {
            schema("xsd/ntca/common.xsd", "xsd/ear/earBase.xsd", "xsd/ear/earData.xsd", "xsd/ear/earAPI.xsd", "xsd/ear/statementData.xsd")
        }

        /** Throws when a request we sent is not valid against NAV's invoiceApi.xsd. */
        fun assertValidApiRequest(xml: String) {
            apiSchema.newValidator().validate(StreamSource(xml.byteInputStream()))
        }

        /** Throws when a request we sent is not valid against NAV's earAPI.xsd. */
        fun assertValidEafaRequest(xml: String) {
            eafaSchema.newValidator().validate(StreamSource(xml.byteInputStream()))
        }
    }
}
