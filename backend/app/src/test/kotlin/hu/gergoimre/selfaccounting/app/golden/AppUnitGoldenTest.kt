package hu.gergoimre.selfaccounting.app.golden

import hu.gergoimre.selfaccounting.app.fx.internal.MnbClient
import hu.gergoimre.selfaccounting.app.intake.TestMails
import hu.gergoimre.selfaccounting.app.intake.internal.MimeParser
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.nav.internal.NavInvoiceSource
import hu.gergoimre.selfaccounting.golden.Golden
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceDataCodec
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceDataMapper
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceOperation
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceDirection as NavDirection

/**
 * Golden values without a database (docs/spring-platform-adoption.md §10 step 0 (e), (f), (g)):
 * NAV samples as the app stores them, intake mails as parsed, and the recorded MNB answer.
 */
class AppUnitGoldenTest {
    private val navSamples = Path.of("../nav/src/test/resources/nav-samples")

    @Test
    fun `NAV samples map to the same app invoices`() {
        for (sample in listOf(
            "data-belfoldi-egyszerusitett-szamla.xml",
            "data-belfoldi-ertekesites-tobb-afa-tipus.xml",
            "data-modositas-es-ervenytelenites-1.xml",
            "data-tagorszagi-devizas-szamla.xml",
        )) {
            val xml = Files.readAllBytes(navSamples.resolve(sample))
            val data = InvoiceDataCodec.decode(xml, compressed = false)
            Golden.verify(
                "app/nav-source/${sample.removeSuffix(".xml")}",
                InvoiceDirection.entries.associateWith { direction ->
                    val navDirection = NavDirection.valueOf(direction.name)
                    InvoiceDataMapper.toNavInvoices(data, navDirection).map {
                        NavInvoiceSource.toSource(it, InvoiceOperation.CREATE, direction, xml, "TX-1")
                    }
                },
            )
        }
    }

    @Test
    fun `intake mails parse the same`() {
        Golden.verify(
            "app/intake/mails",
            mapOf(
                "pdf" to
                    MimeParser.parse(
                        TestMails.mail(
                            "Szállító Kft <szamla@szallito.hu>",
                            "Számla 2026/11",
                            listOf(Triple("szamla.pdf", "application/pdf", TestMails.PDF)),
                        ),
                    ),
                "octetStream" to
                    MimeParser.parse(
                        TestMails.mail(
                            "Szállító <szamla@szallito.hu>",
                            "Számla",
                            listOf(Triple("szamla.pdf", "application/octet-stream", TestMails.PDF)),
                        ),
                    ),
                "twoAttachmentsAndInlineImage" to
                    MimeParser.parse(
                        TestMails.mail(
                            "NAV <noreply@nav.gov.hu>",
                            "Értesítés ÁNYK",
                            listOf(
                                Triple("a.pdf", "application/pdf", TestMails.PDF),
                                Triple("b.xml", "application/xml", "<x>1</x>".toByteArray()),
                            ),
                            inlineImage = true,
                        ),
                    ),
                "noAttachments" to MimeParser.parse(TestMails.mail("owner@example.hu", "csak szöveg")),
            ),
        )
    }

    @Test
    fun `the recorded MNB answer parses to the same rates`() {
        val recorded = javaClass.getResource("/mnb/get-exchange-rates-2026-12-17_23.xml")!!.readText()
        Golden.verify("app/mnb/rates-2026-12-17_23", MnbClient.parseResponse(recorded))
    }
}
