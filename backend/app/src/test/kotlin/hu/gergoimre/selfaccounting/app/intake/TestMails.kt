package hu.gergoimre.selfaccounting.app.intake

import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeBodyPart
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import java.io.ByteArrayOutputStream
import java.util.Properties

/** Builds raw RFC 822 messages for intake tests. */
object TestMails {
    val PDF: ByteArray = "%PDF-1.4\n%test invoice\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF\n".toByteArray()

    fun mail(
        from: String,
        subject: String,
        attachments: List<Triple<String, String, ByteArray>> = emptyList(),
        messageId: String = "<${subject.hashCode()}@test>",
        inlineImage: Boolean = false,
    ): ByteArray {
        val message =
            object : MimeMessage(Session.getInstance(Properties())) {
                override fun updateMessageID() = setHeader("Message-ID", messageId)
            }
        message.setFrom(InternetAddress(from))
        message.setRecipients(jakarta.mail.Message.RecipientType.TO, "szamla@example.hu")
        message.setSubject(subject, "UTF-8")
        val multipart = MimeMultipart()
        multipart.addBodyPart(MimeBodyPart().apply { setText("Szia, csatolva.", "UTF-8") })
        attachments.forEach { (name, type, bytes) ->
            multipart.addBodyPart(
                MimeBodyPart().apply {
                    setContent(bytes, type)
                    fileName = name
                    disposition = jakarta.mail.Part.ATTACHMENT
                },
            )
        }
        if (inlineImage) {
            multipart.addBodyPart(
                MimeBodyPart().apply {
                    setContent(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3), "image/jpeg")
                    disposition = jakarta.mail.Part.INLINE
                },
            )
        }
        message.setContent(multipart)
        message.saveChanges()
        return ByteArrayOutputStream().also(message::writeTo).toByteArray()
    }
}
