package hu.gergoimre.selfaccounting.app.signals.internal

import hu.gergoimre.selfaccounting.app.bank.api.BankAccounts
import hu.gergoimre.selfaccounting.app.bank.api.StatementCadence
import hu.gergoimre.selfaccounting.app.inbox.api.NotificationService
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.i18n.Messages
import hu.gergoimre.selfaccounting.core.time.DateRange
import hu.gergoimre.selfaccounting.core.time.Quarter
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.YearMonth
import java.time.temporal.IsoFields

/** The owner-facing nudges. Each one is keyed so that running a job twice sends nothing new. */
@Component
class Reminders(
    private val notifications: NotificationService,
    private val accounts: BankAccounts,
    private val invoices: Invoices,
    private val messages: Messages,
    private val props: AppProperties,
    private val clock: Clock,
) {
    /**
     * Weekly: when an invoice only Claude has read is older than [UNVERIFIED_AFTER], one message
     * listing them with links. Keyed by ISO week, so a second run in the week sends nothing.
     */
    fun unverifiedInvoices(): Boolean {
        val now = OffsetDateTime.now(clock)
        val stale = invoices.unverifiedSince(now.minus(UNVERIFIED_AFTER))
        if (stale.isEmpty()) return false
        val base = props.publicUrl.trimEnd('/')
        val text =
            buildString {
                append(
                    "🧾 ${messages.forOwner(
                        "telegram.reminder.unverifiedInvoices",
                        "count" to stale.size,
                        "days" to UNVERIFIED_AFTER.toDays(),
                    )}\n",
                )
                stale.take(MAX_LISTED).forEach {
                    append("• ${it.supplierName ?: "–"} ${it.invoiceNumber ?: "–"}: $base/documents/invoice/${it.id}\n")
                }
                if (stale.size > MAX_LISTED) append(messages.forOwner("alert.more", "count" to stale.size - MAX_LISTED))
            }
        val week = now.get(IsoFields.WEEK_BASED_YEAR).toString() + "-W" + now.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)
        return notifications.notify("unverified-invoices:$week", text.trimEnd())
    }

    /** 1–3 of the month: remind to upload last month's statement of each monthly account until one is imported this month. */
    fun statementUpload(): Int {
        val today = LocalDate.now(clock)
        val month = YearMonth.from(today)
        var sent = 0
        accounts.list().filter { it.statements == StatementCadence.MONTHLY }.forEach { account ->
            val importedThisMonth = accounts.importedSince(account.id, month.atDay(1).atStartOfDay(clock.zone).toInstant())
            if (!importedThisMonth &&
                notifications.notify(
                    "statement-upload:${account.code}:$today",
                    "🏦 " +
                        messages.forOwner("telegram.reminder.statementUpload", "account" to account.name, "month" to month.minusMonths(1)),
                )
            ) {
                sent++
            }
        }
        return sent
    }

    /**
     * 1–5 of the quarter's first month: remind to upload the previous quarter's export of each account
     * with quarterly statements (BinX) until its imports cover that quarter. Keyed by account and day.
     */
    fun quarterlyStatementUpload(): Int {
        val today = LocalDate.now(clock)
        val quarter = Quarter.of(today).previous()
        return accounts
            .list()
            .filter { it.statements == StatementCadence.QUARTERLY }
            .filterNot { accounts.covers(it.id, DateRange(quarter.firstDay, quarter.lastDay)) }
            .count { account ->
                notifications.notify(
                    "statement-upload:${account.code}:$today",
                    "🏦 " +
                        messages.forOwner(
                            "telegram.reminder.quarterlyStatementUpload",
                            "account" to account.name,
                            "quarter" to "${quarter.firstDay}..${quarter.lastDay}",
                        ),
                )
            }
    }

    companion object {
        val UNVERIFIED_AFTER: java.time.Duration = java.time.Duration.ofDays(3)
        private const val MAX_LISTED = 10
    }
}
