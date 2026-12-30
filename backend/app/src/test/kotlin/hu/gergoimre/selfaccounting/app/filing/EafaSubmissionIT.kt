package hu.gergoimre.selfaccounting.app.filing

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.api.Filings
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState
import hu.gergoimre.selfaccounting.app.filing.internal.eafa.EafaSubmissionAccess
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceSource
import hu.gergoimre.selfaccounting.app.invoice.api.SourceInvoice
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.events.EventPublications
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import hu.gergoimre.selfaccounting.app.platform.jobs.ScheduledJob
import hu.gergoimre.selfaccounting.app.telegram.FakeTelegram
import hu.gergoimre.selfaccounting.app.telegram.api.TelegramPoller
import hu.gergoimre.selfaccounting.nav.FakeNavServer
import hu.gergoimre.selfaccounting.nav.FakeNavServer.Companion.eafaError
import hu.gergoimre.selfaccounting.nav.FakeNavServer.Companion.eafaResponse
import hu.gergoimre.selfaccounting.nav.TEST_SOFTWARE
import hu.gergoimre.selfaccounting.nav.common.NavHttpConfig
import hu.gergoimre.selfaccounting.nav.eafa.EafaConfig
import hu.gergoimre.selfaccounting.nav.eafa.EafaSubmissionClient
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.hamcrest.Matchers.hasItem
import org.hamcrest.Matchers.not
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.DefaultApplicationArguments
import org.springframework.boot.SpringApplication
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.net.URI
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.util.Base64
import java.util.UUID

/**
 * NAV submission end to end, against a fake eÁFA M2M server that counts every request: the owner's
 * words "it must never submit by itself", "only work after i specifically tell it to submit" and
 * "i should be able to skip the submit" (acceptance checks 1 and 3–11). All data is invented.
 */
class EafaSubmissionIT : IntegrationTest() {
    @Autowired
    lateinit var invoices: InvoiceService

    @Autowired
    lateinit var filings: Filings

    @Autowired
    lateinit var bot: TelegramPoller

    @Autowired
    lateinit var jobs: JobRequests

    @Autowired
    lateinit var publications: EventPublications

    private val november = LocalDate.parse("2026-11-01")

    /** NAV's Online Számla side is not part of these tests: no invoices come from it. */
    @TestConfiguration
    class NavFakes {
        @Bean
        @Primary
        fun noRegister(): InvoiceSource =
            object : InvoiceSource {
                override val enabled = false

                override fun fetch(
                    direction: InvoiceDirection,
                    from: LocalDate,
                    to: LocalDate,
                ): List<SourceInvoice> = emptyList()
            }

        /** The app's own client on the fake, with a short timeout so a held answer times out quickly. */
        @Bean
        @Primary
        fun quickEafa(
            props: AppProperties,
            clock: Clock,
        ): EafaSubmissionAccess =
            EafaSubmissionAccess(
                EafaSubmissionClient(
                    EafaConfig(
                        URI(props.nav.eafaBaseUrl),
                        props.nav.credentials(),
                        props.nav.software(),
                        NavHttpConfig(requestTimeout = TIMEOUT),
                    ),
                    clock,
                ),
            )
    }

    @BeforeEach
    fun start() {
        OPERATIONS.forEach(nav::reset)
        nav.requests.clear()
        telegram.calls.clear()
        scriptChain()
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
    }

    // --- acceptance check 1 -------------------------------------------------------------------

    @Test
    fun `it must never submit by itself - every job, redelivered events, a restart and 40 days make no submit call`() {
        val id = readyNovember()
        submissions() shouldBe 0

        runEveryJob()
        redeliverEveryEvent() shouldBeGreaterThan 0
        restart()
        repeat(DAYS_LATER) {
            clock.advance(Duration.ofDays(1))
            settle()
        }
        runEveryJob()

        submissions() shouldBe 0
        nav.counts()["queryDeclarationProcessingStatus"].shouldNotBeNull() shouldBeGreaterThan 0
        filings.get(id)?.state shouldBe FilingState.APPROVED
    }

    // --- acceptance check 3 -------------------------------------------------------------------

    @Test
    fun `only work after i specifically tell it to submit - approving makes no submit call, the confirmed command makes exactly one`() {
        val id = approvedNovember()
        settle()
        submissions() shouldBe 0

        untilState(id, NavSubmissionState.READY)
        submissions() shouldBe 0

        submit(id).andExpect {
            status { isOk() }
            jsonPath("$.documents[0].state") { value("SUBMITTED") }
        }

        submissions() shouldBe 1
        val filing = filings.get(id)!!
        filing.state shouldBe FilingState.SUBMITTED
        filing.submissionRef shouldBe "PROC-VAT"
        auditActions() shouldContain "EAFA_SUBMIT_COMMANDED"
        auditActions() shouldContain "EAFA_SUBMITTED"
        telegram.sent("sendMessage").last() shouldContain "NAV filed the VAT return"
    }

    // --- acceptance check 4 -------------------------------------------------------------------

    @Test
    fun `only work after i specifically tell it to submit - no confirmation, the Worker's token or a stale If-Match make no call`() {
        val id = readyNovember()
        val stale = mockMvc.currentETag("/api/v1/filings/$id")

        submit(id, confirm = null).andExpect { status { isBadRequest() } }
        submit(id, confirm = "yes").andExpect { status { isBadRequest() } }
        submit(id, authorization = serviceToken()).andExpect { status { isForbidden() } }
        // Anything that changes the filing makes the page's ETag stale.
        jdbc.sql("update filing set row_version = row_version + 1 where id = :id").param("id", id.value).update()
        submit(id, etag = stale).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("web.etag.version_mismatch") }
        }

        submissions() shouldBe 0
        state(id) shouldBe NavSubmissionState.READY
    }

    @Test
    fun `only work after i specifically tell it to submit - a button pressed in another chat makes no call`() {
        val id = readyNovember()

        press(chatId = OTHER_CHAT, data = "n:$id")
        press(chatId = OTHER_CHAT, data = "s:$id:0123456789abcdef")

        submissions() shouldBe 0
        telegram.sent("answerCallbackQuery").size shouldBe 0
    }

    // --- acceptance check 5 -------------------------------------------------------------------

    @Test
    fun `on Telegram the first button only sends the summary, the second submits once`() {
        val id = readyNovember()

        press(data = "n:$id")

        submissions() shouldBe 0
        val summary = telegram.sent("sendMessage").last()
        summary shouldContain "Submit VAT return (form 2665) 1 November 2026 – 30 November 2026 to NAV?"
        summary shouldContain "This files the return with NAV. It cannot be undone; a mistake needs a self-check."
        summary shouldContain "Yes, submit"
        val confirm = confirmButton(id, summary)

        press(data = confirm)
        submissions() shouldBe 1
        state(id) shouldBe NavSubmissionState.SUBMITTED

        press(data = confirm)
        submissions() shouldBe 1
        telegram.sent("answerCallbackQuery").last() shouldContain
            "The confirmation button has expired or was already used; press Submit to NAV… again."
    }

    @Test
    fun `on Telegram a second button pressed after 10 minutes makes no call`() {
        val id = readyNovember()
        press(data = "n:$id")
        val confirm = confirmButton(id, telegram.sent("sendMessage").last())

        clock.advance(Duration.ofMinutes(10).plusSeconds(1))
        press(data = confirm)

        submissions() shouldBe 0
        state(id) shouldBe NavSubmissionState.READY
        telegram.sent("answerCallbackQuery").last() shouldContain "press Submit to NAV… again"
    }

    // --- acceptance check 6 -------------------------------------------------------------------

    @Test
    fun `pressing Submit twice on the web makes one NAV call, the second press says already submitted`() {
        val id = readyNovember()

        submit(id).andExpect { status { isOk() } }
        submit(id).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("error.filing.nav.alreadySubmitted") }
        }

        submissions() shouldBe 1
    }

    @Test
    fun `pressing Submit on the web and then on Telegram makes one NAV call`() {
        val id = readyNovember()
        press(data = "n:$id")
        val confirm = confirmButton(id, telegram.sent("sendMessage").last())

        submit(id).andExpect { status { isOk() } }
        press(data = confirm)

        submissions() shouldBe 1
        telegram.sent("answerCallbackQuery").last() shouldContain "already"
    }

    @Test
    fun `the XML sent to NAV and NAV's receipt are documents of the return, not incoming files, each saying which it is`() {
        val id = readyNovember()
        submit(id).andExpect { status { isOk() } }
        untilState(id, NavSubmissionState.SUBMITTED)
        val (xml, receipt) =
            jdbc
                .sql("select xml_document_id, bevfeld_document_id from eafa_submission where declaration_schema = 'VAT_DECLARATION'")
                .query { rs, _ -> rs.getString(1) to rs.getString(2) }
                .single()

        mockMvc.get("/api/v1/documents/$xml").andExpect {
            status { isOk() }
            jsonPath("$.status") { value("FILING") }
            jsonPath("$.filingId") { value(id.toString()) }
            jsonPath("$.filingRole") { value("SENT_TO_NAV") }
        }
        mockMvc.get("/api/v1/documents/$receipt").andExpect {
            status { isOk() }
            jsonPath("$.status") { value("FILING") }
            jsonPath("$.filingId") { value(id.toString()) }
            jsonPath("$.filingRole") { value("NAV_RECEIPT") }
        }
        mockMvc.get("/api/v1/documents").andExpect {
            status { isOk() }
            jsonPath("$.items[*].id") { value(not(hasItem(xml))) }
            jsonPath("$.items[*].id") { value(not(hasItem(receipt))) }
        }
    }

    // The owner's words: the "overdue" alert "stays after the return was filed". Close it when the cause goes.
    @Test
    fun `a return paid and then filed through eÁFA closes its overdue alert`() {
        val id = readyNovember()
        val overdue = "dedupe_key like 'signal:DEADLINE:VAT_RETURN:2026-11-01..2026-11-30:%' and acked_at is null"
        // The deadline is for the return and its payment: paid but not filed, it is still overdue.
        mockMvc
            .post("/api/v1/filings/$id/mark-paid") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/$id"))
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect { status { isOk() } }
        settle()
        count("alert", overdue) shouldBe 1

        submit(id).andExpect { status { isOk() } }
        untilState(id, NavSubmissionState.SUBMITTED)
        settle()

        count("alert", overdue) shouldBe 0
    }

    // --- acceptance check 7 -------------------------------------------------------------------

    @Test
    fun `a submit NAV does not answer is never sent again, and NAV's status settles it as submitted`() {
        val id = readyNovember()
        nav.reset("manageDeclarationSubmission")
        nav.hold("manageDeclarationSubmission")

        submit(id).andExpect { status { isOk() } }
        state(id) shouldBe NavSubmissionState.SUBMIT_UNCONFIRMED
        alertCodes() shouldContain "EAFA_SUBMIT_UNCONFIRMED"

        nav.reset("queryDeclarationProcessingStatus")
        nav.on("queryDeclarationProcessingStatus") { status("SUBMITTED") }
        untilState(id, NavSubmissionState.SUBMITTED)

        submissions() shouldBe 1
        filings.get(id)!!.state shouldBe FilingState.SUBMITTED
    }

    @Test
    fun `a submit NAV does not answer and still shows unsubmitted tells the owner to press Submit again`() {
        val id = readyNovember()
        nav.reset("manageDeclarationSubmission")
        nav.hold("manageDeclarationSubmission")

        submit(id).andExpect { status { isOk() } }
        untilState(id, NavSubmissionState.READY)

        submissions() shouldBe 1
        alertCodes() shouldContain "EAFA_NOT_CONFIRMED"
        view(id).andExpect { jsonPath("$.canSubmit") { value(true) } }
    }

    // --- acceptance check 8 -------------------------------------------------------------------

    @Test
    fun `skipping while preparing stops NAV calls, keeps the guide and ÁNYK XML, and mark-submitted records the manual filing`() {
        val id = approvedNovember()

        post(id, "nav-submission/skip").andExpect { status { isOk() } }
        settle()
        clock.advance(Duration.ofHours(1))
        settle()

        nav.requests.size shouldBe 0
        state(id) shouldBe NavSubmissionState.SKIPPED
        stillFiledByHand(id)
    }

    @Test
    fun `skipping a checked return stops NAV calls and leaves it for filing by hand`() {
        val id = readyNovember()
        val before = nav.requests.size

        post(id, "nav-submission/skip").andExpect { status { isOk() } }
        clock.advance(Duration.ofDays(DAYS_LATER.toLong()))
        settle()

        nav.requests.size shouldBe before
        state(id) shouldBe NavSubmissionState.SKIPPED
        auditActions() shouldContain "EAFA_SKIPPED"
        stillFiledByHand(id)
    }

    @Test
    fun `skipping after NAV's check failed leaves it for filing by hand`() {
        nav.reset("queryDeclarationProcessingStatus")
        nav.on("queryDeclarationProcessingStatus") { aborted() }
        val id = approvedNovember()
        untilState(id, NavSubmissionState.ABORTED)

        post(id, "nav-submission/skip").andExpect { status { isOk() } }

        state(id) shouldBe NavSubmissionState.SKIPPED
        stillFiledByHand(id)
    }

    @Test
    fun `a skip can be undone, and the return is checked again`() {
        val id = approvedNovember()
        post(id, "nav-submission/skip").andExpect { status { isOk() } }

        post(id, "nav-submission/unskip").andExpect { status { isOk() } }
        untilState(id, NavSubmissionState.READY)

        submissions() shouldBe 0
        auditActions() shouldContain "EAFA_SKIP_UNDONE"
    }

    @Test
    fun `skipping from Telegram makes no call`() {
        val id = readyNovember()

        press(data = "k:$id")

        state(id) shouldBe NavSubmissionState.SKIPPED
        submissions() shouldBe 0
    }

    // --- acceptance check 9 -------------------------------------------------------------------

    @Test
    fun `after mark-submitted NAV submission isn't offered for that version`() {
        val id = readyNovember()

        markSubmitted(id)

        view(id).andExpect {
            jsonPath("$.canSubmit") { value(false) }
            jsonPath("$.notOffered.message") { value("You marked this return submitted by hand.") }
        }
        submit(id).andExpect { status { isConflict() } }
        post(id, "nav-submission/unskip").andExpect { status { isConflict() } }
        submissions() shouldBe 0
    }

    // --- acceptance check 10 ------------------------------------------------------------------

    @Test
    fun `analytics totals that differ from the approved rows block the return and nothing is uploaded`() {
        val id = approvedNovember()
        // The stored approved rows no longer match the invoices behind them: every row's base is 1000 thousand higher.
        jdbc
            .sql(
                "update filing set result = jsonb_set(result, '{vat,rows}', " +
                    "(select jsonb_object_agg(k, jsonb_set(v, '{base}', to_jsonb((v->>'base')::numeric + 1000))) " +
                    "from jsonb_each(result->'vat'->'rows') e(k, v))) where id = :id",
            ).param("id", id.value)
            .update() shouldBe 1

        settle()

        state(id) shouldBe NavSubmissionState.BLOCKED
        nav.counts()["manageDeclarationUpload"] shouldBe null
        issueCodes(id) shouldContain "EAFA_ROW_MISMATCH"
        alertCodes() shouldContain "EAFA_BLOCKED"
    }

    // --- acceptance check 11 ------------------------------------------------------------------

    @Test
    fun `NAV's failed check is ABORTED with a critical alert naming the invoice`() {
        nav.reset("queryDeclarationProcessingStatus")
        nav.on("queryDeclarationProcessingStatus") { aborted() }
        val id = approvedNovember()

        untilState(id, NavSubmissionState.ABORTED)

        val (severity, details) = alert("EAFA_ABORTED")
        severity shouldBe "CRITICAL"
        details shouldContain "Invoice E-2026-11: PE0002 wrong tax code"
        filings.get(id)!!.state shouldBe FilingState.APPROVED
        auditActions() shouldContain "EAFA_CHECK_FAILED"
    }

    @Test
    fun `a checked return warns 5 days before NAV drops it and is EXPIRED after 30 days`() {
        val id = readyNovember()

        clock.advance(Duration.ofDays(25).plusMinutes(5))
        settle()
        alert("EAFA_EXPIRING").first shouldBe "WARNING"
        state(id) shouldBe NavSubmissionState.READY

        clock.advance(Duration.ofDays(5))
        settle()
        state(id) shouldBe NavSubmissionState.EXPIRED
        alert("EAFA_EXPIRED").first shouldBe "WARNING"
        view(id).andExpect { jsonPath("$.canRecheck") { value(true) } }
    }

    @Test
    fun `a busy NAV (429, then 503) is retried with backoff, then given up with an alert`() {
        nav.reset("queryDeclarationVersion")
        nav.on("queryDeclarationVersion", status = 429) { eafaError("TOO_MANY_REQUESTS") }
        nav.on("queryDeclarationVersion", status = 503) { eafaError("SERVICE_UNAVAILABLE") }
        val id = approvedNovember()
        settle()

        val (attempts, wait) = retry(id)
        attempts shouldBe 1
        wait shouldBe Duration.ofMinutes(5)
        clock.advance(Duration.ofMinutes(5))
        settle()
        retry(id).first shouldBe 2
        retry(id).second shouldBe Duration.ofMinutes(10)

        repeat(RETRY_ROUNDS) {
            clock.advance(Duration.ofHours(1))
            settle()
        }

        state(id) shouldBe NavSubmissionState.GAVE_UP
        alertCodes() shouldContain "EAFA_GAVE_UP"
        nav.counts()["queryDeclarationVersion"] shouldBe 6
        nav.counts()["manageDeclarationUpload"] shouldBe null
    }

    @Test
    fun `a technical user without the VM2M rights gives up at once with a critical alert naming them`() {
        nav.reset("manageDeclarationFinalize")
        nav.on("manageDeclarationFinalize", status = 403) { eafaError("FILING_ROLE_FORBIDDEN") }
        val id = approvedNovember()
        settle()

        state(id) shouldBe NavSubmissionState.GAVE_UP
        val (severity, _) = alert("EAFA_FORBIDDEN")
        severity shouldBe "CRITICAL"
        alertMessage("EAFA_FORBIDDEN") shouldContain "VM2M Bevallás kezelés"
        nav.counts()["manageDeclarationFinalize"] shouldBe 1
    }

    @Test
    fun `a submitted return waiting for the primary user's approval in eBEV is PENDING_AUTHORIZATION with a critical alert`() {
        val id = readyNovember()
        nav.reset("queryDeclarationProcessingStatus")
        nav.on("queryDeclarationProcessingStatus") { status("SUBMITTED", ebev = "PENDING_AUTHORIZATION") }

        submit(id).andExpect { status { isOk() } }
        untilState(id, NavSubmissionState.PENDING_AUTHORIZATION)

        alert("EAFA_PENDING_AUTHORIZATION").first shouldBe "CRITICAL"
        filings.get(id)!!.state shouldBe FilingState.SUBMITTED
        submissions() shouldBe 1
    }

    // --- helpers ------------------------------------------------------------------------------

    /** November with one 27% domestic sale of 120 000 + 32 400, approved by the owner. */
    private fun approvedNovember(): FilingId {
        invoices.importFromSource(TestInvoices.sale("E-2026-11", "2026-11-03", 120_000, 32_400), "test")
        val invoice = jdbc.sql("select id from invoice where invoice_number = 'E-2026-11'").query(UUID::class.java).single()
        mockMvc
            .patch("/api/v1/invoices/$invoice") {
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$invoice"))
                contentType = MediaType.APPLICATION_JSON
                content =
                    """{"lines":[{"vatRate":0.27,"netAmount":120000,"vatAmount":32400,""" +
                    """"grossAmount":152400,"vatTreatment":"DOMESTIC_SALE"}]}"""
            }.andExpect { status { isOk() } }
        val filing = filings.versions(FilingKind.VAT_RETURN, november).first()
        mockMvc
            .post("/api/v1/filings/${filing.id}/approve") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/${filing.id}"))
            }.andExpect { status { isOk() } }
        return filing.id
    }

    private fun readyNovember(): FilingId = approvedNovember().also { untilState(it, NavSubmissionState.READY) }

    /** The status job's ticks, 5 minutes apart, until the VAT row reaches [target]. */
    private fun untilState(
        id: FilingId,
        target: NavSubmissionState,
    ) {
        repeat(MAX_TICKS) {
            settle()
            if (state(id) == target) return
            clock.advance(Duration.ofMinutes(5))
        }
        error("The VAT row is ${state(id)}, not $target, after $MAX_TICKS ticks")
    }

    private fun state(id: FilingId): NavSubmissionState =
        NavSubmissionState.valueOf(
            jdbc
                .sql("select state from eafa_submission where filing_id = :id and declaration_schema = 'VAT_DECLARATION'")
                .param("id", id.value)
                .query(String::class.java)
                .single(),
        )

    private fun retry(id: FilingId): Pair<Int, Duration> =
        jdbc
            .sql("select attempts, next_attempt_at from eafa_submission where filing_id = :id and declaration_schema = 'VAT_DECLARATION'")
            .param("id", id.value)
            .query { rs, _ -> rs.getInt(1) to Duration.between(clock.instant(), rs.getTimestamp(2).toInstant()) }
            .single()

    private fun issueCodes(id: FilingId): String =
        jdbc
            .sql("select issues::text from eafa_submission where filing_id = :id and declaration_schema = 'VAT_DECLARATION'")
            .param("id", id.value)
            .query(String::class.java)
            .single()

    private fun submissions(): Int = nav.counts()["manageDeclarationSubmission"] ?: 0

    private fun submit(
        id: FilingId,
        confirm: String? = "SUBMIT",
        etag: String? = null,
        authorization: String? = null,
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/filings/$id/nav-submission/submit") {
            idempotencyKey()
            ifMatch(etag ?: mockMvc.currentETag("/api/v1/filings/$id"))
            contentType = MediaType.APPLICATION_JSON
            content = confirm?.let { """{"confirm":"$it"}""" } ?: "{}"
            authorization?.let { header(HttpHeaders.AUTHORIZATION, it) }
        }

    private fun post(
        id: FilingId,
        path: String,
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/filings/$id/$path") {
            idempotencyKey()
            ifMatch(mockMvc.currentETag("/api/v1/filings/$id"))
        }

    private fun view(id: FilingId): ResultActionsDsl = mockMvc.get("/api/v1/filings/$id/nav-submission").andExpect { status { isOk() } }

    private fun markSubmitted(id: FilingId) {
        mockMvc
            .post("/api/v1/filings/$id/mark-submitted") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/$id"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"submissionRef":"ERK-2026-001"}"""
            }.andExpect { status { isOk() } }
        filings.get(id)!!.state shouldBe FilingState.SUBMITTED
    }

    /** Skipped: the filing stays APPROVED with its guide and ÁNYK XML, and mark-submitted records the manual filing. */
    private fun stillFiledByHand(id: FilingId) {
        filings.get(id)!!.state shouldBe FilingState.APPROVED
        mockMvc.get("/api/v1/filings/$id/guide").andExpect { status { isOk() } }
        mockMvc.get("/api/v1/filings/$id/anyk-xml").andExpect { status { isOk() } }
        markSubmitted(id)
        submissions() shouldBe 0
    }

    private fun press(
        chatId: Long = OWNER_CHAT,
        data: String,
    ) {
        telegram.queueCallback(nextUpdate++, chatId = chatId, data = data)
        bot.pollOnce()
    }

    private var nextUpdate = 1000L

    private fun confirmButton(
        id: FilingId,
        message: String,
    ): String = Regex("\"callback_data\":\"(s:$id:[0-9a-f]{16})\"").find(message)!!.groupValues[1]

    private fun auditActions(): List<String> =
        jdbc
            .sql("select action from audit_log")
            .query(String::class.java)
            .list()
            .filterNotNull()

    private fun alertCodes(): List<String> =
        jdbc
            .sql("select code from alert")
            .query(String::class.java)
            .list()
            .filterNotNull()

    /** The severity and the listed details of the one alert with [code]. */
    private fun alert(code: String): Pair<String, String> =
        jdbc
            .sql("select severity, details::text from alert where code = :code")
            .param("code", code)
            .query { rs, _ -> rs.getString(1) to rs.getString(2) }
            .single()

    private fun alertMessage(code: String): String =
        jdbc
            .sql("select message from alert where code = :code")
            .param("code", code)
            .query(String::class.java)
            .single()

    /** Every scheduled job once, as if each had come due. */
    private fun runEveryJob() {
        context.getBeansOfType(ScheduledJob::class.java).values.forEach { jobs.request(it.name) }
        settle()
    }

    /** Every event the app ever published, delivered to its listeners again; how many. */
    private fun redeliverEveryEvent(): Int {
        val again =
            ownerJdbc
                .sql(
                    "insert into event_publication " +
                        "(id, listener_id, event_type, serialized_event, publication_date, status, completion_attempts) " +
                        "select gen_random_uuid(), listener_id, event_type, serialized_event, publication_date, 'FAILED', 1 " +
                        "from event_publication_archive",
                ).update()
        publications.resubmitOutstanding()
        settle()
        return again
    }

    /** What a restart runs: every start-up runner, and the ready event. */
    private fun restart() {
        val args = DefaultApplicationArguments()
        context.getBeansOfType(ApplicationRunner::class.java).values.forEach { it.run(args) }
        context.publishEvent(
            ApplicationReadyEvent(SpringApplication(), arrayOf(), context as ConfigurableApplicationContext, Duration.ZERO),
        )
        settle()
    }

    private fun scriptChain() {
        nav.on("queryDeclarationVersion") { eafaResponse("QueryDeclarationVersionResponse") }
        nav.on("manageDeclarationUpload") {
            eafaResponse(
                "ManageDeclarationUploadResponse",
                "<declarationUploadId>UPLOAD-VAT</declarationUploadId>" +
                    "<declarationUploadValidFrom>2026-12-27T10:00:00.000Z</declarationUploadValidFrom>" +
                    "<declarationUploadValidTo>2026-12-30T10:00:00.000Z</declarationUploadValidTo>",
            )
        }
        nav.on("manageDeclarationPartition") { request ->
            eafaResponse(
                "ManageDeclarationPartitionResponse",
                "<declarationUploadId>UPLOAD-VAT</declarationUploadId><partition>${FakeNavServer.tag(request, "partition")}</partition>",
            )
        }
        nav.on("manageDeclarationFinalize") {
            eafaResponse("ManageDeclarationFinalizeResponse", "<declarationProcessingId>PROC-VAT</declarationProcessingId>")
        }
        nav.on("queryDeclarationProcessingStatus") { status("FINISHED") }
        nav.on("manageDeclarationSubmission") {
            eafaResponse(
                "ManageDeclarationSubmissionResponse",
                "<contentHash cryptoType=\"SHA3-512\">HASH1</contentHash>" +
                    "<declarationSummary><eardata:sumAccountedTax>32</eardata:sumAccountedTax>" +
                    "<eardata:sumPayableTax>32</eardata:sumPayableTax></declarationSummary>" +
                    "<bevfeldData>$BEVFELD</bevfeldData>",
            )
        }
        nav.on("queryDeclarationData") {
            eafaResponse(
                "QueryDeclarationDataResponse",
                "<declarationData><contentHash cryptoType=\"SHA3-512\">HASH1</contentHash>" +
                    "<declarationSchema>VAT_DECLARATION</declarationSchema><BevfeldData>$BEVFELD</BevfeldData>" +
                    "<originalRequestVersion>1.0</originalRequestVersion></declarationData>",
            )
        }
    }

    private companion object {
        val nav = FakeNavServer("/analyticsService/v2")
        val telegram = FakeTelegram()

        const val OWNER_CHAT = 4242L
        const val OTHER_CHAT = 9999L
        const val DAYS_LATER = 40
        const val MAX_TICKS = 20
        const val RETRY_ROUNDS = 6
        val TIMEOUT: Duration = Duration.ofSeconds(1)
        val BEVFELD: String = Base64.getEncoder().encodeToString("<BEVFELD>invented receipt</BEVFELD>".toByteArray())

        val OPERATIONS =
            listOf(
                "queryDeclarationVersion",
                "manageDeclarationUpload",
                "manageDeclarationPartition",
                "manageDeclarationFinalize",
                "queryDeclarationProcessingStatus",
                "manageDeclarationSubmission",
                "queryDeclarationData",
            )

        fun status(
            state: String,
            ebev: String? = null,
            messages: String = "",
        ): String =
            eafaResponse(
                "QueryDeclarationProcessingStatusResponse",
                "<declarationProcessingStatus>" +
                    "<declarationStatus><declarationStatusCode>$state</declarationStatusCode></declarationStatus>" +
                    messages +
                    "<declarationUploadId>UPLOAD-VAT</declarationUploadId>" +
                    "<contentHash cryptoType=\"SHA3-512\">HASH1</contentHash>" +
                    "<declarationSchema>VAT_DECLARATION</declarationSchema><originalRequestVersion>1.0</originalRequestVersion>" +
                    (ebev?.let { "<ebevStatus><ebevProcessingStatusCode>$it</ebevProcessingStatusCode></ebevStatus>" } ?: "") +
                    "</declarationProcessingStatus>",
            )

        fun aborted(): String =
            status(
                "ABORTED",
                messages =
                    "<businessValidationMessages><validationResultCode>ERROR</validationResultCode>" +
                        "<validationErrorCode>PE0002</validationErrorCode><message>wrong tax code</message>" +
                        "<pointer><lineNumber>1</lineNumber></pointer></businessValidationMessages>",
            )

        @JvmStatic
        @DynamicPropertySource
        fun navAndTelegram(registry: DynamicPropertyRegistry) {
            // Invented credentials of a fictional technical user; Online Számla is never reached (NavFakes).
            registry.add("app.nav.base-url") { "http://127.0.0.1:9/invoiceService/v3" }
            registry.add("app.nav.login") { "testlogin01" }
            registry.add("app.nav.password") { "test-password" }
            registry.add("app.nav.sign-key") { "ab-cdef-0123456789abcdef0123TEST" }
            registry.add("app.nav.exchange-key") { "0123456789ABCDEF" }
            registry.add("app.nav.software-id") { TEST_SOFTWARE.softwareId }
            registry.add("app.nav.software-dev-tax-number") { TEST_SOFTWARE.softwareDevTaxNumber }
            registry.add("app.nav.eafa-base-url") { nav.baseUrl.toString() }
            registry.add("app.telegram.bot-token") { "123:SECRET" }
            registry.add("app.telegram.chat-id") { OWNER_CHAT.toString() }
            registry.add("app.telegram.api-base-url") { telegram.url }
        }
    }
}
