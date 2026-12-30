package hu.gergoimre.selfaccounting.app.fx.internal

import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import org.springframework.boot.restclient.RestClientCustomizer
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.w3c.dom.Element
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import java.io.StringReader
import java.math.BigDecimal
import java.net.http.HttpClient
import java.time.Duration
import java.time.LocalDate
import java.time.format.DateTimeParseException
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/** One MNB official rate: [rate] forints per [unit] units of [currency] (JPY is quoted per 100). */
data class MnbRate(
    val date: LocalDate,
    val currency: String,
    val unit: Int,
    val rate: BigDecimal,
)

class MnbException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * MNB exchange-rate web service (SOAP 1.1, plain HTTP only). The result element holds a second XML
 * document as escaped text, and rates use a decimal comma.
 */
@Component
class MnbClient(
    props: AppProperties,
    builder: RestClient.Builder,
    customizers: List<RestClientCustomizer>,
) {
    private val config = props.mnb
    private val client: RestClient =
        run {
            val http = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build()
            customizers.forEach { it.customize(builder) }
            builder.requestFactory(JdkClientHttpRequestFactory(http).apply { setReadTimeout(config.timeout) }).build()
        }

    fun getExchangeRates(
        from: LocalDate,
        to: LocalDate,
        currencies: List<String>,
    ): List<MnbRate> {
        val envelope =
            """<?xml version="1.0" encoding="utf-8"?>
            |<soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/" xmlns:web="http://www.mnb.hu/webservices/">
            |<soap:Body><web:GetExchangeRates><web:startDate>$from</web:startDate><web:endDate>$to</web:endDate>
            |<web:currencyNames>${currencies.joinToString(",")}</web:currencyNames></web:GetExchangeRates></soap:Body></soap:Envelope>
            """.trimMargin()
        val response =
            try {
                client
                    .post()
                    .uri(config.url)
                    .contentType(MediaType("text", "xml", Charsets.UTF_8))
                    .header("SOAPAction", "\"http://www.mnb.hu/webservices/MNBArfolyamServiceSoap/GetExchangeRates\"")
                    .body(envelope)
                    .retrieve()
                    .body(String::class.java)
            } catch (e: RestClientException) {
                throw MnbException("MNB request failed: ${e.message}", e)
            } ?: throw MnbException("MNB returned no body")
        return parseResponse(response)
    }

    companion object {
        private val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(10)

        fun parseResponse(soap: String): List<MnbRate> {
            val outer = parseXml(soap)
            val result =
                outer.getElementsByTagNameNS("http://www.mnb.hu/webservices/", "GetExchangeRatesResult").item(0)
                    ?: throw MnbException("No GetExchangeRatesResult in the MNB response")
            val inner = result.textContent.trim()
            if (inner.isEmpty()) return emptyList()
            val days = parseXml(inner).getElementsByTagName("Day")
            return (0 until days.length).flatMap { i -> dayRates(days.item(i) as Element) }
        }

        /** The rates of one `Day` element of MNB's answer. */
        private fun dayRates(day: Element): List<MnbRate> {
            val date =
                try {
                    LocalDate.parse(day.getAttribute("date"))
                } catch (e: DateTimeParseException) {
                    throw MnbException("Bad MNB date '${day.getAttribute("date")}'", e)
                }
            val rates = day.getElementsByTagName("Rate")
            return (0 until rates.length).map { j -> rate(date, rates.item(j) as Element) }
        }

        private fun rate(
            date: LocalDate,
            rate: Element,
        ): MnbRate {
            val text = rate.textContent.trim().replace(',', '.')
            return MnbRate(
                date = date,
                currency = rate.getAttribute("curr"),
                unit = rate.getAttribute("unit").toIntOrNull() ?: throw MnbException("Bad unit on $date ${rate.getAttribute("curr")}"),
                rate = text.toBigDecimalOrNull() ?: throw MnbException("Bad rate '$text' on $date ${rate.getAttribute("curr")}"),
            )
        }

        private fun parseXml(text: String): org.w3c.dom.Document =
            try {
                val factory =
                    DocumentBuilderFactory.newInstance().apply {
                        isNamespaceAware = true
                        setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
                        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                    }
                factory.newDocumentBuilder().parse(InputSource(StringReader(text)))
            } catch (e: SAXException) {
                throw MnbException("Unreadable MNB XML: ${e.message}", e)
            }
    }
}
