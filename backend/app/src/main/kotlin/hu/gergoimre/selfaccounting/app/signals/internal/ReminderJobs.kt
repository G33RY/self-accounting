package hu.gergoimre.selfaccounting.app.signals.internal

import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.Job
import hu.gergoimre.selfaccounting.app.platform.jobs.JobOutcome
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import hu.gergoimre.selfaccounting.app.platform.jobs.Schedule
import hu.gergoimre.selfaccounting.core.Text
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration

/** The 09:00 reminders. A missed one is caught up while its reminder window lasts. */
@Configuration
class ReminderJobs {
    @Bean
    fun statementUploadReminderJob(reminders: Reminders) =
        reminder("statement-upload-reminder", "0 0 9 1-3 * *", Duration.ofDays(1)) {
            Catalog.text("job.result.remindersSent", "count" to reminders.statementUpload())
        }

    /** 1–5 of January, April, July and October: last quarter's export of each quarterly account (BinX). */
    @Bean
    fun quarterlyStatementReminderJob(reminders: Reminders) =
        reminder("quarterly-statement-reminder", "0 0 9 1-5 1,4,7,10 *", Duration.ofDays(1)) {
            Catalog.text("job.result.remindersSent", "count" to reminders.quarterlyStatementUpload())
        }

    /** Mondays: the invoices only Claude has read, older than three days. */
    @Bean
    fun unverifiedInvoicesReminderJob(reminders: Reminders) =
        reminder("unverified-invoices-reminder", "0 0 9 * * MON", UNTIL_NEXT_MONDAY) {
            Catalog.text("job.result.remindersSent", "count" to if (reminders.unverifiedInvoices()) 1 else 0)
        }

    @Bean
    fun yearChangeChecklistJob(yearChange: YearChangeReminder) =
        reminder("year-change-checklist", "0 0 9 * 1 *", Duration.ofDays(1)) {
            Catalog.text("job.result.alertsRaised", "count" to yearChange.yearChange())
        }

    private fun reminder(
        name: String,
        cron: String,
        catchUp: Duration,
        body: () -> Text,
    ) = Job(name, Schedule.Cron(cron), TIMEOUT, RetryPolicy.DAILY_JOB, catchUp) {
        JobOutcome.Done(body())
    }

    private companion object {
        val TIMEOUT: Duration = Duration.ofMinutes(2)

        /** A weekly reminder missed is still worth sending until the next one is due. */
        val UNTIL_NEXT_MONDAY: Duration = Duration.ofDays(6)
    }
}
