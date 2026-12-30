package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.filing.events.FilingFiguresChange
import hu.gergoimre.selfaccounting.app.filing.events.FilingFiguresChanged
import hu.gergoimre.selfaccounting.app.platform.events.DomainEvents
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate

/** Tells the other modules that what the returns owe or what is paid on them changed ([FilingFiguresChanged]). */
@Component
class FilingFigures(
    private val events: DomainEvents,
    private val tx: TransactionTemplate,
) {
    /** Joins the change's transaction when there is one. */
    fun changed(change: FilingFiguresChange) {
        tx.executeWithoutResult { events.publish { stamp -> FilingFiguresChanged(change, stamp.eventId, stamp.occurredAt) } }
    }
}
