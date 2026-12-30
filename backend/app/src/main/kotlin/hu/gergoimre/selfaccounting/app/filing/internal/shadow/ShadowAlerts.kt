package hu.gergoimre.selfaccounting.app.filing.internal.shadow

import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.PaymentSignalStatus
import hu.gergoimre.selfaccounting.app.filing.api.ShadowComparison
import hu.gergoimre.selfaccounting.app.filing.api.ShadowStatus
import hu.gergoimre.selfaccounting.app.inbox.api.AlertDraft
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.platform.common.contentKey
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.settings.api.ManagedFrom
import hu.gergoimre.selfaccounting.core.Text
import org.springframework.stereotype.Component

/** A WARNING alert per shadow return that differs, listing the differences; closed once it no longer does. */
@Component
class ShadowAlerts(
    private val managedFrom: ManagedFrom,
    private val comparer: ShadowComparer,
    private val alerts: AlertService,
) {
    /** Raises the alerts of the returns in the window that differ and closes the ones no longer true; how many were raised. */
    fun check(): Int {
        val shadowFrom = managedFrom.shadowFrom() ?: return 0
        val from = managedFrom.get() ?: return 0
        return comparer.compare(comparer.window(shadowFrom, from)).count(::raiseIfDifferent)
    }

    /** The return's alert follows its differences ([AlertService.follow]): a changed set is a new alert, none closes it. */
    private fun raiseIfDifferent(c: ShadowComparison): Boolean {
        val topic = "$ALERT_KEY:${c.kind}:${c.periodStart}:"
        val state = if (c.status == ShadowStatus.DIFFERENCE) draft(c, topic + differenceHash(c)) else null
        return alerts.follow(topic, state) != null
    }

    private fun draft(
        c: ShadowComparison,
        key: String,
    ): AlertDraft {
        val count = c.differences.size + c.payments.count { it.status == PaymentSignalStatus.DIFFERENCE }
        val text =
            Catalog.text(
                if (c.accountant?.verification ==
                    FiguresVerification.AI_UNVERIFIED
                ) {
                    "alert.SHADOW_DIFFERENCE.aiRead"
                } else {
                    "alert.SHADOW_DIFFERENCE"
                },
                "kind" to c.kind,
                "periodStart" to c.periodStart,
                "periodEnd" to c.periodEnd,
                "count" to count,
            )
        return AlertDraft("SHADOW_DIFFERENCE", Severity.WARNING, text, key, "filing", c.filingId, details(c))
    }

    private fun details(c: ShadowComparison): List<Text> =
        c.differences.map { d ->
            val params = listOf("app" to d.app, "accountant" to d.accountant, "difference" to d.difference)
            when (c.kind) {
                FilingKind.VAT_RETURN -> {
                    Catalog.text("shadow.difference.vat.${d.key.substringAfter('.')}", listOf("row" to d.key.substringBefore('.')) + params)
                }

                FilingKind.CONTRIBUTIONS_2658 -> {
                    Catalog.text("shadow.difference.contribution", listOf("figure" to d.key) + params)
                }

                FilingKind.HIPA -> {
                    Catalog.text("shadow.difference.hipa", params)
                }
            }
        } +
            c.payments.filter { it.status == PaymentSignalStatus.DIFFERENCE }.map {
                Catalog.text(
                    "shadow.difference.payment",
                    "taxType" to it.taxType,
                    "paidOn" to it.paidOn,
                    "paid" to it.paid,
                    "payable" to it.shadowPayable,
                )
            }

    private fun differenceHash(c: ShadowComparison): String =
        contentKey(
            (
                c.differences.map { "${it.key}=${it.app.toPlainString()}/${it.accountant.toPlainString()}" } +
                    c.payments
                        .filter { it.status == PaymentSignalStatus.DIFFERENCE }
                        .map { "pay:${it.taxType}=${it.shadowPayable.amount.toPlainString()}/${it.paid?.amount?.toPlainString()}" }
            ).joinToString("|").toByteArray(),
        )

    private companion object {
        const val ALERT_KEY = "shadow-difference"
    }
}
