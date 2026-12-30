package hu.gergoimre.selfaccounting.app.intake

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.intake.internal.EmailIntakeService
import hu.gergoimre.selfaccounting.app.intake.internal.IntakeMails
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.doThrow
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.post
import java.time.Duration

class EmailIntakeIT : IntegrationTest() {
    /** Real unless a test makes processing fail. */
    @MockitoSpyBean
    lateinit var receiver: EmailIntakeService

    @Autowired
    lateinit var intakeMails: IntakeMails

    private fun <T> anyArg(): T = ArgumentMatchers.any<T>()

    private val invoiceMail =
        TestMails.mail(
            "Szállító Kft <szamla@szallito.hu>",
            "Számla 2026/124",
            listOf(Triple("szamla.pdf", "application/pdf", TestMails.PDF)),
        )

    @Test
    fun `a mail whose processing fails is still accepted, kept, and processed by the retry sweep`() {
        doThrow(IllegalStateException("database restarting"))
            .doCallRealMethod()
            .`when`(receiver)
            .receive(anyArg(), anyArg(), anyArg(), anyArg())

        postMail(invoiceMail).andExpect {
            status { isAccepted() }
            jsonPath("$.status") { value("RECEIVED") }
            jsonPath("$.result") { doesNotExist() }
        }
        count("intake_mail", "status = 'RECEIVED' and attempts = 1 and last_error = 'database restarting'") shouldBe 1
        count("document") shouldBe 0

        // Policy `intake`: the first retry a minute later.
        clock.advance(Duration.ofSeconds(59))
        intakeMails.retryDue() shouldBe 0
        clock.advance(Duration.ofSeconds(1))
        intakeMails.retryDue() shouldBe 1

        count("intake_mail", "status = 'PROCESSED' and next_attempt_at is null") shouldBe 1
        count("document") shouldBe 1
    }

    @Test
    fun `a body that is not a mail fails at once with an alert and is never retried`() {
        postMail("just some text".toByteArray()).andExpect {
            status { isAccepted() }
            jsonPath("$.status") { value("FAILED") }
        }

        count("intake_mail", "status = 'FAILED' and next_attempt_at is null") shouldBe 1
        count("alert", "code = 'INTAKE_FAILED'") shouldBe 1
        clock.advance(Duration.ofDays(1))
        intakeMails.retryDue() shouldBe 0
    }

    @Test
    fun `a mail that keeps failing ends failed with one alert after the policy's last attempt`() {
        doThrow(IllegalStateException("storage down")).`when`(receiver).receive(anyArg(), anyArg(), anyArg(), anyArg())

        postMail(invoiceMail).andExpect { status { isAccepted() } }
        // Policy `intake`: 5 attempts, 1 min doubling.
        for (wait in listOf(1L, 2L, 4L, 8L)) {
            clock.advance(Duration.ofMinutes(wait))
            intakeMails.retryDue() shouldBe 1
        }

        count("intake_mail", "status = 'FAILED' and attempts = 5 and next_attempt_at is null") shouldBe 1
        count("alert", "code = 'INTAKE_FAILED'") shouldBe 1
    }

    private fun postMail(
        raw: ByteArray,
        envelopeFrom: String? = null,
    ) = mockMvc.post("/api/v1/intake/email") {
        // As the e-mail Worker, the only caller allowed here.
        header(HttpHeaders.AUTHORIZATION, serviceToken())
        idempotencyKey()

        contentType =
            org.springframework.http.MediaType
                .parseMediaType("message/rfc822")
        content = raw
        envelopeFrom?.let { header("X-Envelope-From", it) }
    }

    @Test
    fun `a forwarded invoice PDF becomes one document even when the same mail arrives twice`() {
        val raw =
            TestMails.mail(
                "Szállító Kft <szamla@szallito.hu>",
                "Számla 2026/123",
                listOf(Triple("szamla.pdf", "application/octet-stream", TestMails.PDF)),
            )

        postMail(raw, "szamla@szallito.hu").andExpect {
            status { isAccepted() }
            jsonPath("$.result.documentIds.length()") { value(1) }
            jsonPath("$.result.navNotice") { value(false) }
        }
        // The same bytes again (no intake key) are the same mail: stored once, processed once.
        postMail(raw).andExpect {
            status { isAccepted() }
            jsonPath("$.status") { value("PROCESSED") }
            jsonPath("$.result") { doesNotExist() }
        }
        count("intake_mail") shouldBe 1

        count("document") shouldBe 1
        jdbc
            .sql(
                "select email_from || '|' || email_subject || '|' || mime_type || '|' || status from document",
            ).query(String::class.java)
            .single() shouldBe
            "szamla@szallito.hu|Számla 2026/123|application/pdf|RECEIVED"
    }

    @Test
    fun `a NAV notice raises a critical alert and stores no document`() {
        val raw =
            TestMails.mail(
                "NAV <ertesites@nav.gov.hu>",
                "Értesítés tárhelyre érkezett dokumentumról",
                listOf(Triple("level.pdf", "application/pdf", TestMails.PDF)),
            )

        postMail(raw).andExpect {
            status { isAccepted() }
            jsonPath("$.result.navNotice") { value(true) }
        }

        count("document") shouldBe 0
        count("alert", "code = 'NAV_NOTICE' and severity = 'CRITICAL'") shouldBe 1
    }

    @Test
    fun `a mail from a NAV subdomain forwarded by the owner is still recognised from its envelope sender`() {
        val raw = TestMails.mail("Tulajdonos <owner@example.hu>", "Fwd: értesítés")

        postMail(raw, envelopeFrom = "noreply@ugyfelkapu.nav.gov.hu").andExpect { jsonPath("$.result.navNotice") { value(true) } }

        count("alert", "code = 'NAV_NOTICE'") shouldBe 1
    }

    @Test
    fun `mail from another state sender raises a warning, stores no document and reaches Telegram`() {
        val raw =
            TestMails.mail(
                "Ügyfélkapu+ <noreply@kau.gov.hu>",
                "Új dokumentum a tárhelyén",
                listOf(Triple("level.pdf", "application/pdf", TestMails.PDF)),
            )

        postMail(raw).andExpect {
            status { isAccepted() }
            jsonPath("$.result.navNotice") { value(false) }
            jsonPath("$.result.govNotice") { value(true) }
        }
        postMail(raw)

        count("document") shouldBe 0
        count("question") shouldBe 0
        count("alert", "code = 'GOV_NOTICE' and severity = 'WARNING' and message like 'A government notice arrived%'") shouldBe 1
        count("notification", "dedupe_key like 'alert:%'") shouldBe 1
    }

    @Test
    fun `nav-gov-hu stays the critical NAV notice even though it is also under gov-hu`() {
        postMail(TestMails.mail("NAV <ertesites@nav.gov.hu>", "Értesítés")).andExpect { jsonPath("$.result.govNotice") { value(false) } }

        count("alert", "code = 'NAV_NOTICE' and severity = 'CRITICAL'") shouldBe 1
        count("alert", "code = 'GOV_NOTICE'") shouldBe 0
    }

    @Test
    fun `a look-alike domain is not a state sender`() {
        postMail(TestMails.mail("Csaló <info@notgov.hu>", "Számla", listOf(Triple("szamla.pdf", "application/pdf", TestMails.PDF))))
            .andExpect { jsonPath("$.result.govNotice") { value(false) } }

        count("alert") shouldBe 0
        count("document") shouldBe 1
    }

    @Test
    fun `a mail with only a signature image asks the owner instead of storing anything`() {
        val raw = TestMails.mail("Valaki <valaki@example.com>", "Kérdés a számláról", inlineImage = true)

        postMail(raw).andExpect {
            status { isAccepted() }
            jsonPath("$.result.questionId") { isString() }
        }

        count("document") shouldBe 0
        count("question", "kind = 'EMAIL_WITHOUT_ATTACHMENT' and status = 'OPEN'") shouldBe 1
    }

    @Test
    fun `an unreadable body is refused with 400`() {
        postMail(ByteArray(0)).andExpect { status { isBadRequest() } }
    }
}
