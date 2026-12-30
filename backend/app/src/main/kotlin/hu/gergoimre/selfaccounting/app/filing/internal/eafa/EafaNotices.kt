package hu.gergoimre.selfaccounting.app.filing.internal.eafa

import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingButtons
import hu.gergoimre.selfaccounting.app.filing.api.NavDocument
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.Button
import hu.gergoimre.selfaccounting.app.inbox.api.NotificationService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.i18n.Messages
import hu.gergoimre.selfaccounting.core.Text
import org.springframework.stereotype.Component
import java.time.OffsetDateTime

/**
 * What the owner hears about a NAV submission: the alerts of a failed or stuck one, and the Telegram
 * messages that offer the submit command. Every message names the filing and links to its page.
 */
@Component
class EafaNotices(
    private val alerts: AlertService,
    private val notifications: NotificationService,
    private val messages: Messages,
    private val props: AppProperties,
) {
    /** NAV checked every document of [filing]: the owner may now submit, or skip. */
    fun ready(
        filing: Filing,
        rows: List<EafaRow>,
    ) {
        val text =
            buildString {
                append("🧾 ${messages.forOwner("telegram.eafa.ready", filing.labelParams())}\n")
                rows.firstOrNull { it.document == NavDocument.VAT_DECLARATION }?.summary?.let {
                    append(
                        "${messages.forOwner(
                            "telegram.eafa.figures",
                            "payable" to (it.payableTax ?: 0),
                            "carry" to (it.transferableTax ?: 0),
                        )}\n",
                    )
                }
                rows.flatMap { it.messages }.filter { it.level != ERROR }.forEach {
                    append("• ${it.level} ${it.code.orEmpty()} ${it.invoiceNumber?.let { n -> "($n)" }.orEmpty()} ${it.text.orEmpty()}\n")
                }
                append(messages.forOwner("telegram.eafa.notYetFiled"))
                append("\n${link(filing)}")
            }
        notifications.notify(
            "eafa-ready:${filing.id}:${rows.joinToString(",") { it.processingId.orEmpty() }}",
            text,
            listOf(
                listOf(Button("📤 ${messages.forOwner("telegram.button.navSubmit")}", FilingButtons.navSubmit(filing.id))),
                listOf(Button(messages.forOwner("telegram.button.navSkip"), FilingButtons.navSkip(filing.id))),
            ),
        )
    }

    /** The summary of the first Telegram button with the second, single-use one that alone submits. */
    fun confirmSubmit(
        filing: Filing,
        rows: List<EafaRow>,
        form: String,
        token: String,
        expiresAt: OffsetDateTime,
        dedupeKey: String,
    ) {
        val text =
            buildString {
                append(
                    "⚠️ ${messages.forOwner(
                        "telegram.eafa.confirm",
                        filing.labelParams("expiresAt" to expiresAt.toLocalTime().withNano(0)),
                    )}\n",
                )
                rows.forEach { row ->
                    append("• ${messages.forOwner("telegram.eafa.document.${row.document}")}: ")
                    append("${row.xmlSha3?.take(HASH_SHOWN).orEmpty()}…\n")
                }
                rows.firstOrNull { it.document == NavDocument.VAT_DECLARATION }?.summary?.let {
                    append(
                        "${messages.forOwner(
                            "telegram.eafa.figures",
                            "payable" to (it.payableTax ?: 0),
                            "carry" to (it.transferableTax ?: 0),
                        )}\n",
                    )
                }
                append(messages.forOwner("filing.nav.irreversible"))
                append("\n${link(filing)}")
            }
        notifications.notify(
            dedupeKey,
            text,
            listOf(
                listOf(
                    Button(
                        "✅ ${messages.forOwner("telegram.button.navSubmitConfirm", filing.labelParams("form" to form))}",
                        FilingButtons.confirmNavSubmit(filing.id, token),
                    ),
                ),
            ),
        )
    }

    /** NAV filed the return; told once per row, whether the command or a later status query found it filed. */
    fun submitted(
        filing: Filing,
        row: EafaRow,
    ) {
        notifications.notify(
            "eafa-submitted:${row.id}",
            "✅ ${messages.forOwner(
                "telegram.eafa.submitted.${row.document}",
                filing.labelParams("processingId" to row.processingId),
            )}\n${link(filing)}",
        )
    }

    fun raise(
        filing: Filing,
        row: EafaRow,
        code: String,
        severity: Severity,
        details: List<Text> = emptyList(),
        vararg params: Pair<String, Any?>,
    ) {
        alerts.raise(
            code,
            severity,
            Catalog.text("alert.$code", filing.labelParams("document" to row.document, *params)),
            "${code.lowercase()}:${row.id}:${row.processingId.orEmpty()}",
            "filing",
            filing.id,
            details,
        )
    }

    private fun link(filing: Filing) = "${props.publicUrl.trimEnd('/')}/filings/${filing.id}"

    private companion object {
        const val ERROR = "ERROR"
        const val HASH_SHOWN = 16
    }
}
