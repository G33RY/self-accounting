package hu.gergoimre.selfaccounting.app.intake.internal

import jakarta.mail.Address
import jakarta.mail.MessagingException
import jakarta.mail.Multipart
import jakarta.mail.Part
import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeUtility
import java.io.ByteArrayInputStream
import java.util.Properties

data class MailAttachment(
    val fileName: String?,
    val contentType: String,
    val bytes: ByteArray,
    val inline: Boolean,
)

data class ParsedMail(
    val from: List<String>,
    /** Sender, Reply-To and Return-Path: a forwarded NAV notice may keep NAV only in one of these. */
    val otherSenders: List<String>,
    val subject: String?,
    val messageId: String?,
    val attachments: List<MailAttachment>,
    val textBody: String?,
)

class MailParseException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/** Reads a raw RFC 822 message with Jakarta Mail (Angus), collecting every attached file at any nesting depth. */
object MimeParser {
    private const val MAX_DEPTH = 10

    fun parse(raw: ByteArray): ParsedMail =
        try {
            val message = MimeMessage(Session.getInstance(Properties()), ByteArrayInputStream(raw))
            // Jakarta Mail accepts any bytes as a header-less body; a real message always has From (RFC 5322 3.6).
            if (message.getHeader("From") == null) throw MailParseException("Not a mail message: no From header")
            val attachments = mutableListOf<MailAttachment>()
            val texts = mutableListOf<String>()
            walk(message, attachments, texts, 0)
            ParsedMail(
                from = addresses(message.from),
                otherSenders =
                    addresses(arrayOf(message.sender).filterNotNull().toTypedArray()) +
                        addresses(message.replyTo) +
                        (message.getHeader("Return-Path")?.toList() ?: emptyList()).map { it.trim('<', '>', ' ').lowercase() },
                subject = message.subject,
                messageId = message.messageID,
                attachments = attachments,
                textBody = texts.firstOrNull(),
            )
        } catch (e: MessagingException) {
            throw MailParseException("Not a readable MIME message: ${e.message}", e)
        }

    private fun walk(
        part: Part,
        attachments: MutableList<MailAttachment>,
        texts: MutableList<String>,
        depth: Int,
    ) {
        if (depth > MAX_DEPTH) return
        val content = part.content
        when {
            content is Multipart -> {
                for (i in 0 until content.count) walk(content.getBodyPart(i), attachments, texts, depth + 1)
            }

            // A forwarded mail arrives as an attached message/rfc822; its attachments count too.
            part.isMimeType("message/rfc822") && content is Part -> {
                walk(content, attachments, texts, depth + 1)
            }

            isFile(part) -> {
                attachments +=
                    MailAttachment(
                        fileName = part.fileName?.let { runCatching { MimeUtility.decodeText(it) }.getOrDefault(it) },
                        contentType =
                            part.contentType
                                .substringBefore(';')
                                .trim()
                                .lowercase(),
                        bytes = part.inputStream.readAllBytes(),
                        inline = Part.INLINE.equals(part.disposition, ignoreCase = true),
                    )
            }

            part.isMimeType("text/plain") && content is String -> {
                texts += content
            }
        }
    }

    private fun isFile(part: Part): Boolean =
        Part.ATTACHMENT.equals(part.disposition, ignoreCase = true) || part.fileName != null ||
            part.isMimeType("application/pdf") || part.isMimeType("application/xml") || part.isMimeType("text/xml")

    private fun addresses(list: Array<Address>?): List<String> =
        list.orEmpty().map { (it as? InternetAddress)?.address?.lowercase() ?: it.toString().lowercase() }
}
