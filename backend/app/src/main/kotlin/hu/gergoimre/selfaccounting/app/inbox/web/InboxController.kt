package hu.gergoimre.selfaccounting.app.inbox.web

import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.platform.web.idempotency.RequiresIdempotencyKey
import hu.gergoimre.selfaccounting.app.audit.api.AuditAuthorities
import hu.gergoimre.selfaccounting.app.audit.api.AuditEntry
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.inbox.api.Alert
import hu.gergoimre.selfaccounting.app.inbox.api.AlertId
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.InboxAuthorities
import hu.gergoimre.selfaccounting.app.inbox.api.Question
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionId
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionService
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionStatus
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.web.PageResponse
import hu.gergoimre.selfaccounting.app.platform.web.Pages
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

data class AnswerRequest(
    val answer: String,
)

@RestController
@RequestMapping("/api/v1")
class InboxController(
    private val questions: QuestionService,
    private val alerts: AlertService,
    private val audit: AuditLog,
) {
    @HasAuthority(InboxAuthorities.READ)
    @GetMapping("/questions")
    fun questions(
        @RequestParam(required = false) status: QuestionStatus?,
    ): List<Question> = questions.list(status)

    @RequiresIdempotencyKey
    @HasAuthority(InboxAuthorities.WRITE)
    @PostMapping("/questions/{id}/answer")
    fun answer(
        @PathVariable id: UUID,
        @RequestBody request: AnswerRequest,
    ): Question = questions.answer(QuestionId(id), request.answer, via = "WEB", actor = Actor.current())

    @HasAuthority(InboxAuthorities.READ)
    @GetMapping("/alerts")
    fun alerts(
        @RequestParam(defaultValue = "false") includeAcked: Boolean,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(defaultValue = "${Pages.DEFAULT_SIZE}") size: Int,
    ): PageResponse<Alert> = alerts.page(includeAcked, cursor, size)

    @RequiresIdempotencyKey
    @HasAuthority(InboxAuthorities.WRITE)
    @PostMapping("/alerts/{id}/ack")
    fun ack(
        @PathVariable id: UUID,
    ): Alert = alerts.ack(AlertId(id), Actor.current())

    @HasAuthority(AuditAuthorities.READ)
    @GetMapping("/audit-log")
    fun auditLog(
        @RequestParam(required = false) cursor: String?,
        @RequestParam(defaultValue = "${Pages.DEFAULT_SIZE}") size: Int,
    ): PageResponse<AuditEntry> = audit.page(cursor, size)
}
