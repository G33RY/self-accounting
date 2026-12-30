package hu.gergoimre.selfaccounting.app.calendar.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditSubject
import hu.gergoimre.selfaccounting.app.audit.api.AuditSubjects
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import org.springframework.stereotype.Component

/** Names a deadline in the audit log by its kind and period, read from its key (`VAT_RETURN:2026-10-01..2026-10-31`). */
@Component
class ObligationAuditSubjects : AuditSubjects {
    override val types = setOf("obligation")

    override fun subjects(
        type: String,
        refs: Set<String>,
    ): Map<String, AuditSubject> =
        refs
            .mapNotNull { ref -> KEY.matchEntire(ref)?.let { ref to it.destructured } }
            .associate { (ref, parts) ->
                val (kind, start, end) = parts
                ref to AuditSubject(Catalog.text("audit.subject.obligation", "kind" to kind, "start" to start, "end" to end))
            }

    private companion object {
        val KEY = Regex("([A-Z_]+):(\\d{4}-\\d{2}-\\d{2})\\.\\.(\\d{4}-\\d{2}-\\d{2})")
    }
}
