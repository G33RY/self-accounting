package hu.gergoimre.selfaccounting.app.intake

import hu.gergoimre.selfaccounting.app.document.api.FileTypes
import hu.gergoimre.selfaccounting.app.intake.internal.MailParseException
import hu.gergoimre.selfaccounting.app.intake.internal.MimeParser
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeBodyPart
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.Properties

class MimeParserTest {
    @Test
    fun `reads sender, subject and an octet-stream PDF attachment`() {
        val mail =
            MimeParser.parse(
                TestMails.mail(
                    "Szállító <szamla@szallito.hu>",
                    "Számla",
                    listOf(Triple("szamla.pdf", "application/octet-stream", TestMails.PDF)),
                ),
            )

        mail.from shouldBe listOf("szamla@szallito.hu")
        mail.subject shouldBe "Számla"
        mail.attachments.single().fileName shouldBe "szamla.pdf"
        FileTypes.detect(mail.attachments.single().bytes, "szamla.pdf", "application/octet-stream") shouldBe FileTypes.PDF
    }

    @Test
    fun `finds the invoice inside a forwarded message attached as message-rfc822`() {
        val inner =
            TestMails.mail(
                "Szállító <szamla@szallito.hu>",
                "Számla",
                listOf(Triple("belso.pdf", "application/pdf", TestMails.PDF)),
            )
        val outer =
            MimeMessage(Session.getInstance(Properties())).apply {
                setFrom(InternetAddress("owner@example.hu"))
                subject = "Fwd: Számla"
                setContent(
                    MimeMultipart().apply {
                        addBodyPart(MimeBodyPart().apply { setText("lásd lent") })
                        addBodyPart(
                            MimeBodyPart().apply {
                                setContent(
                                    MimeMessage(Session.getInstance(Properties()), inner.inputStream()),
                                    "message/rfc822",
                                )
                            },
                        )
                    },
                )
                saveChanges()
            }
        val raw = ByteArrayOutputStream().also(outer::writeTo).toByteArray()

        MimeParser.parse(raw).attachments.map { it.fileName } shouldBe listOf("belso.pdf")
    }

    @Test
    fun `random bytes are not a message`() {
        shouldThrow<MailParseException> { MimeParser.parse(byteArrayOf(0, 1, 2)) }
    }
}
