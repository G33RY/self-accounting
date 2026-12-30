package hu.gergoimre.selfaccounting.app.filing.internal.eafa

import hu.gergoimre.selfaccounting.app.filing.api.EafaSubmitCommands
import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.nav.eafa.DeclarationSchema
import hu.gergoimre.selfaccounting.nav.eafa.EafaSubmissionClient
import hu.gergoimre.selfaccounting.nav.eafa.SubmitCommand
import org.springframework.context.event.EventListener

// Deliberately broken classes for EafaArchitectureTest: each breaks one "never submits by itself" rule.
// They live in test sources only and are never Spring beans.

/** Files a return from a job: what the rules forbid. */
class RogueSubmittingJob(
    private val client: EafaSubmissionClient,
) {
    fun run() {
        client.submit(SubmitCommand("PROC-1", DeclarationSchema.VAT_DECLARATION))
    }
}

/** Reaches the submit command from an event listener. */
class RogueSubmittingListener(
    private val commands: EafaSubmitCommands,
) {
    @EventListener
    fun on(event: Any) {
        commands.offerFromTelegram(FilingId(java.util.UUID(0, 0)), event.toString())
    }
}

/** A preparing class that holds the client that can file. */
class RoguePreparation(
    val access: EafaSubmissionAccess,
)
