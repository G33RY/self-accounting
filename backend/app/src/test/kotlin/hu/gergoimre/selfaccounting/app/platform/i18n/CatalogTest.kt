package hu.gergoimre.selfaccounting.app.platform.i18n

import com.tngtech.archunit.core.importer.ClassFileImporter
import hu.gergoimre.platform.core.error.ErrorType
import hu.gergoimre.platform.core.money.MoneyError
import hu.gergoimre.platform.security.error.SecurityError
import hu.gergoimre.platform.web.error.FrameworkError
import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.bank.internal.ImportStatus
import hu.gergoimre.selfaccounting.app.filing.api.ConfirmationPath
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceFields
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceSourceKind
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceStatus
import hu.gergoimre.selfaccounting.app.invoice.api.NavOperation
import hu.gergoimre.selfaccounting.core.classify.BankCategory
import hu.gergoimre.selfaccounting.core.classify.BillingKind
import hu.gergoimre.selfaccounting.core.classify.TaxType
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File
import java.time.LocalDate
import java.util.Properties

class CatalogTest {
    private fun load(name: String): Map<String, String> {
        val stream = javaClass.classLoader.getResourceAsStream(name) ?: error("$name is not on the classpath")
        val properties = Properties().apply { stream.reader(Charsets.UTF_8).use(::load) }
        return properties.stringPropertyNames().associateWith { properties.getProperty(it) }
    }

    private val app = Language.entries.associateWith { load("messages_${it.tag}.properties") }
    private val core = Language.entries.associateWith { load("i18n/core_${it.tag}.properties") }
    private val all = Language.entries.associateWith { app.getValue(it) + core.getValue(it) }
    private val keys = all.getValue(Language.EN).keys

    /**
     * "1 problems": an English count before a plural noun picks the noun by the count
     * (`{count} {count|problem|problems}`); a `.many` text is only used for two or more. Hungarian keeps
     * the noun singular after a number ("3 probléma"), so it never has a plural noun there.
     */
    @Test
    fun `a count before a noun says 1 problem and 2 problems in English, and keeps the noun singular in Hungarian`() {
        val english = Regex("""\{(\w+)(#\w+)?\} ($PLURAL_NOUNS)\b""")
        val notCounts = setOf("form", "year", "quarter", "type")
        val wrong =
            all.getValue(Language.EN).filter { (key, text) ->
                !key.endsWith(".many") && english.findAll(text).any { it.groupValues[1] !in notCounts }
            }
        assertThat(wrong.keys).isEmpty()
        val hungarian = Regex("""\{\w+(#\w+)?\} ($HUNGARIAN_PLURALS)\b""")
        assertThat(all.getValue(Language.HU).filterValues { hungarian.containsMatchIn(it) }.keys).isEmpty()
        assertThat(
            Catalog.render(
                "alert.FILING_BLOCKED",
                mapOf("count" to "1", "kind" to "VAT", "periodStart" to "A", "periodEnd" to "B"),
                Language.EN,
            ),
        ).endsWith("(1 problem).")
    }

    /** "98726 Ft", "-13 499 HUF": an amount in a text is written the one way the screens write money ([MoneyText]). */
    @Test
    fun `every amount in a text is written as money, in both languages`() {
        val plainAmount = Regex("""\{($MONEY_PARAMS)}""")
        // The raw figure as a file or a source holds it is the point of these texts.
        val asFound = setOf("check.invoice.AMOUNT_PRECISION", "issue.ROW_SIGN_MISMATCH")
        // {paid} is the day it was paid.
        val notAmounts = setOf("supplyDate.rule.PAID_BEFORE_SUPPLY")
        for (language in Language.entries) {
            val plain =
                all.getValue(language).filter { (key, text) ->
                    key !in asFound && key !in notAmounts &&
                        plainAmount.containsMatchIn(text)
                }
            assertThat(plain.keys).describedAs(language.name).isEmpty()
        }
        val params =
            mapOf(
                "invoice" to "EX-1",
                "item" to "1",
                "partner" to "Example GmbH",
                "vat" to "2.7",
                "net" to "10",
                "rate" to "0.27",
                "expected" to "2.70",
                "currency" to "EUR",
            )
        assertThat(Catalog.render("issue.VAT_AMOUNT_MISMATCH", params, Language.HU))
            .endsWith("az áfa 2,70\u00A0EUR, ez eltér a nettó 10,00\u00A0EUR × 0.27 = 2,70\u00A0EUR értéktől")
        assertThat(Catalog.render("issue.REVENUE_CAP_EXCEEDED", mapOf("revenue" to "98726", "cap" to "96000000"), Language.HU))
            .startsWith("A bevétel (98\u00A0726\u00A0Ft) meghaladja")
    }

    /**
     * "our adószám is not on the invoice": an English text is English. A Hungarian term stays only as
     * an official name: NAV's systems and their screens' labels (quoted), and in brackets after its
     * English, the names on NAV's forms. Laws are cited the English way, "VAT Act § 127 (1) a)".
     */
    @Test
    fun `an English text has no Hungarian words but official names, and cites laws the English way`() {
        val quoted = Regex(""""[^"]*"""")
        val hungarian = Regex("""[áéíóöőúüűÁÉÍÓÖŐÚÜŰ]""")
        val hungarianCitation = Regex("""\d\.\s*§|Áfa tv|Szja tv|Htv\.|melléklet|fejezet|füzet""")
        val wrong =
            all.getValue(Language.EN).filterValues { text ->
                val rest = OFFICIAL_NAMES.fold(text.replace(quoted, "")) { left, name -> left.replace(name, "") }
                hungarian.containsMatchIn(rest) || hungarianCitation.containsMatchIn(text)
            }
        assertThat(wrong.keys).isEmpty()
        assertThat(
            Catalog.render(
                "issue.OWN_TAX_NUMBER_MISSING",
                mapOf("invoice" to "EX-1", "item" to "1", "partner" to "Example Kft"),
                Language.EN,
            ),
        ).contains("our tax number is not on the invoice").contains("(VAT Act § 127 (1) a))")
    }

    /**
     * "3-szor", "2-szer", "5-ször": a suffix whose vowel follows how the number is spoken cannot
     * follow a bare number placeholder.
     * An amount ends in its unit (Ft, e Ft), which fixes the suffix, so a formatted amount may take one.
     */
    @Test
    fun `no Hungarian text puts a suffix that changes with the number's sound after a bare number`() {
        val soundDependent =
            Regex(
                """\{\w+}-(szor|szer|ször|t|ot|et|öt|at|nak|nek|val|vel|tal|tel|ra|re|ról|ről|""" +
                    """tól|től|ban|ben|ba|be|on|en|ön|hoz|hez|höz|ból|ből)\b""",
            )
        assertThat(all.getValue(Language.HU).filterValues { soundDependent.containsMatchIn(it) }.keys).isEmpty()
        assertThat(Catalog.render("manualDraft.extractionFailed", mapOf("attempts" to "6"), Language.HU))
            .isEqualTo("a kiolvasás 6 próbálkozás után sem sikerült")
    }

    /**
     * "SZJA advance HUF 0, TB HUF 207,126, szocho …": the Hungarian taxes are named in English, the
     * abbreviation in brackets after it ("social contribution tax (szocho)"); e-SZJA is NAV's system.
     */
    @Test
    fun `an English text names a Hungarian tax in English, its abbreviation only in brackets`() {
        val bare = Regex("""\b(SZJA|TB|szocho|HIPA)\b""")
        val wrong =
            all.getValue(Language.EN).filterValues { text ->
                bare.containsMatchIn(
                    text
                        .replace(Regex("""\{[^}]*}"""), "")
                        .replace(Regex("""\((SZJA|TB|szocho|HIPA)\)"""), "")
                        .replace("e-SZJA", ""),
                )
            }
        assertThat(wrong.keys).isEmpty()
    }

    /** The alerts page is "Jelzések"; a Hungarian text calling an alert "riasztás" names something the owner cannot find. */
    @Test
    fun `a Hungarian text calls an alert jelzés, as the alerts page does, never riasztás`() {
        val wrong = all.getValue(Language.HU).filterValues { it.contains("riasztás", ignoreCase = true) }
        assertThat(wrong.keys).isEmpty()
    }

    /** Found in the browser review: "Shadow phase" is jargon; the owner reads what is compared, in plain words. */
    @Test
    fun `no text calls the comparison with the accountant's returns a shadow phase`() {
        // Placeholders may name catalog keys ({unit@shadow.unit}); only the words around them are read.
        val words = { text: String -> text.replace(Regex("\\{[^}]*}"), "") }
        assertThat(all.getValue(Language.EN).filterValues { words(it).contains("shadow", ignoreCase = true) }.keys).isEmpty()
        assertThat(all.getValue(Language.HU).filterValues { words(it).contains("árnyék", ignoreCase = true) }.keys).isEmpty()
    }

    /** The owner's request (2026-12-30): the missing tax number is fixed in the app, and the blocker says where. */
    @Test
    fun `a missing tax number says to enter it in Settings, not to edit the server and restart`() {
        assertThat(all.getValue(Language.EN).getValue("issue.OWN_TAX_NUMBER_NOT_SET"))
            .endsWith("enter it in Settings, under “Your tax number”.")
            .doesNotContain("restart")
        assertThat(all.getValue(Language.HU).getValue("issue.OWN_TAX_NUMBER_NOT_SET"))
            .endsWith("add meg a Beállításokban, „Az adószámod” résznél.")
            .doesNotContain("indítsd újra")
        assertThat(all.getValue(Language.EN).getValue("guide.xml.taxNumber")).contains("in Settings, under “Your tax number”")
        assertThat(all.getValue(Language.HU).getValue("guide.xml.taxNumber")).contains("a Beállításokban, „Az adószámod” résznél")
    }

    // The owner's words: the Notes box shows a note "starting with a lowercase" field name.

    /**
     * An invoice check's text stands alone in the page's notes and problems, so it opens with a capital;
     * a `navLine` is one item of a lines note's list.
     */
    @Test
    fun `an invoice check's text starts with a capital letter in both languages, its field name first or not`() {
        val lowercase =
            Language.entries.flatMap { language ->
                app
                    .getValue(
                        language,
                    ).keys
                    .filter { it.startsWith("check.invoice.") && !it.startsWith("check.invoice.navLine") }
                    .mapNotNull { key ->
                        val params =
                            Catalog.placeholders(app.getValue(language).getValue(key)).associateWith { "1" } + ("field" to "invoiceNumber")
                        val text = Catalog.render(key, params, language)
                        "$language $key: $text".takeIf { text.first().isLowerCase() }
                    }
            }
        assertThat(lowercase).isEmpty()
    }

    /** The log names an alert by its text alone, without its details, so a colon there would introduce nothing. */
    @Test
    fun `no alert text ends in a colon, as it also stands alone`() {
        val dangling =
            Language.entries.flatMap { language ->
                all.getValue(language).filter { (key, text) -> key.startsWith("alert.") && text.trimEnd().endsWith(":") }.keys
            }
        assertThat(dangling).isEmpty()
    }

    @Test
    fun `both languages have the same keys, none blank, with the same placeholders`() {
        assertThat(app.getValue(Language.HU).keys).isEqualTo(app.getValue(Language.EN).keys)
        for (key in app.getValue(Language.EN).keys) {
            val texts = Language.entries.map { app.getValue(it).getValue(key) }
            assertThat(texts).describedAs(key).allSatisfy { assertThat(it).isNotBlank() }
            assertThat(texts.map(Catalog::placeholders).distinct()).describedAs("placeholders of $key").hasSize(1)
        }
    }

    /** An issue in "Needs your decision", an error or a guide step is in words: no code or setting name such as NAV_TAX_NUMBER. */
    @Test
    fun `no text names a code or a setting`() {
        val code = Regex("""\b[A-Z][A-Z0-9]*_[A-Z0-9_]+\b""")
        for (language in Language.entries) {
            val coded = all.getValue(language).filterValues { code.containsMatchIn(it) }
            assertThat(coded).describedAs(language.tag).isEmpty()
        }
    }

    @Test
    fun `the app's keys do not shadow core's`() {
        assertThat(app.getValue(Language.EN).keys.intersect(core.getValue(Language.EN).keys)).isEmpty()
    }

    @Test
    fun `every catalog lookup a placeholder makes exists`() {
        val lookup = Regex("\\{[A-Za-z][A-Za-z0-9_]*@([A-Za-z0-9_.]+)(?:#num)?}")
        for ((key, text) in all.getValue(Language.EN)) {
            lookup.findAll(text).forEach { m ->
                assertThat(keys.any { it.startsWith("${m.groupValues[1]}.") }).describedAs("$key looks up ${m.groupValues[1]}.*").isTrue()
            }
        }
        val required =
            FilingKind.entries.map { "filing.kind.$it" } + FilingState.entries.map { "filing.state.$it" } +
                TaxType.entries.map { "tax.$it" } + VatTreatment.entries.map { "vatTreatment.$it" }
        assertThat(keys).containsAll(required)
    }

    @Test
    fun `the audit log has words for every action and every code it shows`() {
        val required =
            AuditAction.entries.map { "audit.action.$it" } +
                BankCategory.entries.map { "audit.value.category.$it" } +
                ImportStatus.entries.map { "audit.value.importStatus.$it" } +
                InvoiceStatus.entries.map { "audit.value.invoiceStatus.$it" } +
                InvoiceSourceKind.entries.map { "audit.value.source.$it" } +
                ConfirmationPath.entries.map { "audit.value.confirmationPath.$it" } +
                NavOperation.entries.map { "audit.value.navOperation.$it" } +
                InvoiceDirection.entries.map { "audit.value.direction.$it" } +
                Language.entries.map { "audit.value.language.${it.tag}" } +
                BillingKind.entries.map { "audit.value.billingKind.$it" }
        assertThat(keys).containsAll(required)
    }

    /** An invoice change in the log names the field ("issue date"), never its code ("issueDate"). */
    @Test
    fun `every invoice field the audit log can name has words in both languages`() {
        val fields = (InvoiceFields.NAMES + InvoiceFields.LINE_PARTS).map { "field.$it" }
        for (language in Language.entries) {
            assertThat(app.getValue(language).keys).describedAs(language.tag).containsAll(fields)
        }
    }

    /** The error enums in [packageName], read from the compiled classes (for the platform: its jars on the classpath). */
    private fun errorEnums(packageName: String): List<Class<*>> =
        ClassFileImporter()
            .importPackages(packageName)
            .filter { it.isEnum && it.isAssignableTo(ErrorType::class.java) }
            .map { it.reflect() }

    /**
     * An error's code is the catalog key of its problem's `detail` (CatalogProblemLocalizer). The
     * platform's codes are every `ErrorType` enum its jars hold, so a code a new platform version adds
     * fails here until both catalogs word it.
     */
    @Test
    fun `every error code, the app's and the platform's, is in the catalogs`() {
        val appErrors = errorEnums("hu.gergoimre.selfaccounting.app")
        assertThat(appErrors).hasSizeGreaterThan(10)
        val platformErrors = errorEnums("hu.gergoimre.platform")
        // The scan reads the platform's jars: the core, web and security modules each hold error enums.
        assertThat(platformErrors).contains(MoneyError::class.java, FrameworkError::class.java, SecurityError::class.java)
        val codes = (appErrors + platformErrors).flatMap { type -> type.enumConstants.map { (it as ErrorType).code } }
        for (language in Language.entries) {
            assertThat(app.getValue(language).keys).describedAs(language.tag).containsAll(codes)
        }
    }

    /**
     * The keys the app's code names: string literals that look like catalog keys, the codes passed
     * to [issue] (with their variants), and the variants of CarryForwardUnknown.
     */
    @Test
    fun `every key the app's code uses is in the catalogs`() {
        val sources =
            File("src/main/kotlin")
                .walkTopDown()
                .filter { it.extension == "kt" }
                .map { it.readText() }
                .toList()
        val prefixes =
            app
                .getValue(Language.EN)
                .keys
                .map { it.substringBefore('.') }
                .toSet() - "issue"
        val literal = Regex("\"((?:${prefixes.joinToString("|")})\\.[A-Za-z0-9_.]+)\"")
        val used = sources.flatMap { src -> literal.findAll(src).map { it.groupValues[1] }.toList() }.toSet()
        assertThat(used).isNotEmpty()
        assertThat(keys).containsAll(used.filter { !it.endsWith('.') })

        val issueCall = Regex("issue\\(\\s*\"([A-Z0-9_]+)\"((?:[^()]|\\([^()]*\\))*)\\)")
        // A variant passed as a variable (CarryForwardUnknown's) is checked through its callers below.
        val issueKeys =
            sources.flatMap { src ->
                issueCall
                    .findAll(src)
                    .mapNotNull { m ->
                        val args = m.groupValues[2]
                        val variant = Regex("variant = \"([A-Za-z0-9_]+)\"").find(args)?.groupValues?.get(1)
                        when {
                            variant != null -> "issue.${m.groupValues[1]}.$variant"
                            "variant = " in args -> null
                            else -> "issue.${m.groupValues[1]}"
                        }
                    }.toList()
            }
        val carryForward =
            sources.flatMap { src ->
                Regex(
                    "CarryForwardUnknown\\(\"([A-Za-z0-9]+)\"",
                ).findAll(src).map { "issue.CARRY_FORWARD_UNKNOWN.${it.groupValues[1]}" }.toList()
            }
        assertThat(issueKeys).hasSizeGreaterThan(10)
        assertThat(keys).containsAll(issueKeys + carryForward)
    }

    @Test
    fun `texts render with their parameters in both languages`() {
        val text =
            Catalog.text(
                "alert.FILING_REJECTED",
                "kind" to FilingKind.VAT_RETURN,
                "periodStart" to LocalDate.of(2026, 1, 1),
                "periodEnd" to LocalDate.of(2026, 1, 31),
            )
        assertThat(text.english).isEqualTo("VAT return 2026-01-01 – 2026-01-31: NAV rejected the return.")
        assertThat(
            Catalog.render(text.key, text.params, Language.HU),
        ).isEqualTo("ÁFA-bevallás, 2026-01-01 – 2026-01-31: a NAV elutasította a bevallást.")
        val payable = Catalog.text("telegram.filing.payable", "amount" to 1234567.toBigDecimal())
        assertThat(payable.english).isEqualTo("Payable: HUF\u00A01,234,567")
        assertThat(Catalog.render(payable.key, payable.params, Language.HU)).isEqualTo("Fizetendő: 1\u00A0234\u00A0567\u00A0Ft")
    }

    @Test
    fun `a deadline alert names its deadline day, never a count of days that goes stale, as the API shows it`() {
        val params = mapOf("what" to "VAT return (form 65), 2026-11-01..2026-11-30", "deadline" to "2026-12-20")
        assertThat(Catalog.render("signal.DEADLINE_OVERDUE", params, Language.EN))
            .isEqualTo("Overdue, the deadline was 2026-12-20: VAT return (form 65), 2026-11-01..2026-11-30.")
        assertThat(Catalog.render("signal.DEADLINE_APPROACHING.upcoming", params, Language.EN))
            .isEqualTo("Due on 2026-12-20: VAT return (form 65), 2026-11-01..2026-11-30.")
        assertThat(Catalog.render("signal.DEADLINE_OVERDUE", params, Language.HU))
            .isEqualTo("Lejárt, a határidő 2026-12-20 volt: VAT return (form 65), 2026-11-01..2026-11-30.")
        val deadlineTexts = all.values.flatMap { it.filterKeys { k -> k.startsWith("signal.DEADLINE_") }.values }
        assertThat(deadlineTexts.filter { "{days" in it }).isEmpty()
    }

    @Test
    fun `a return kind's name has no form number, which is year-specific, and a deadline says the number is the form`() {
        val vat = Catalog.text("filing.kind.VAT_RETURN")
        assertThat(vat.english).isEqualTo("VAT return")
        assertThat(Catalog.render(vat.key, vat.params, Language.HU)).isEqualTo("ÁFA-bevallás")
        val contributions = Catalog.text("filing.kind.CONTRIBUTIONS_2658")
        assertThat(contributions.english).isEqualTo("Contributions return")
        assertThat(Catalog.render(contributions.key, contributions.params, Language.HU)).isEqualTo("Járulékbevallás")
        val what = mapOf("kind" to "Contributions return", "form" to "2658", "from" to "2026-11-01", "to" to "2026-11-30")
        assertThat(Catalog.render("deadline.what", what, Language.EN)).isEqualTo("Contributions return (form 2658), 2026-11-01..2026-11-30")
        assertThat(
            Catalog.render("deadline.what", what, Language.HU),
        ).isEqualTo("Contributions return (nyomtatvány: 2658), 2026-11-01..2026-11-30")
    }

    /**
     * A Hungarian suffix on a number follows how the number is said (2026-ban, 2027-ben; július
     * 1-jétől, 3-ától), which a template cannot know: a date or a year takes "napjától" or "évben"
     * instead. Only -ig and -kor read the same after every number.
     */
    @Test
    fun `no Hungarian text joins a suffix that depends on the number's sound to a date or a year`() {
        val joined = Regex("""\{(from|to|year|date|since|until|deadline|due|periodStart|periodEnd|\w+At)}-(?!ig\b|kor\b)\p{L}+""")
        val wrong = all.getValue(Language.HU).filterValues { joined.containsMatchIn(it) }
        assertThat(wrong).isEmpty()
        val profile = Catalog.text("alert.PROFILE_CHANGE_AFFECTS_SUBMITTED", "from" to LocalDate.of(2026, 7, 1), "filings" to "-")
        assertThat(Catalog.render(profile.key, profile.params, Language.HU)).startsWith("A profil 2026-07-01 napjától változott")
        assertThat(Catalog.render("issue.HIPA_SEVERAL_MUNICIPALITIES", mapOf("year" to "2026"), Language.HU))
            .startsWith("A 2026. évben több településen voltál adóköteles")
    }

    @Test
    fun `a job alert names the job in words, never by its code`() {
        val params = mapOf("job" to "signals", "due" to "2026-12-29T08:00")
        assertThat(Catalog.render("alert.JOB_MISSED", params, Language.EN))
            .isEqualTo(
                "The scheduled job \u201CAlerts\u201D did not run on 2026-12-29T08:00: " +
                    "the app was down or the previous run was still going.",
            )
        assertThat(Catalog.render("alert.JOB_MISSED", params, Language.HU))
            .isEqualTo(
                "A(z) \u201EJelzések\u201D ütemezett feladat nem futott le 2026-12-29T08:00-kor: " +
                    "az alkalmazás nem futott, vagy az előző futás még tartott.",
            )
        for (key in listOf("alert.JOB_FAILED", "alert.JOB_STUCK", "jobs.already_running")) {
            for (language in Language.entries) {
                assertThat(Catalog.render(key, mapOf("job" to "signals", "attempts" to "3", "error" to "-", "since" to "-"), language))
                    .describedAs("$key in ${language.tag}")
                    .doesNotContain("signals")
            }
        }
    }

    @Test
    fun `the Hungarian texts speak of an invoice line's VAT as soronkénti áfa, never the made-up tételáfa`() {
        assertThat(all.getValue(Language.HU).filterValues { it.contains("tételáfa") }).isEmpty()
        assertThat(
            Catalog.render("issue.NAV_XML_MISSING", mapOf("number" to "EX-1"), Language.HU),
        ).contains("a 0-ként tárolt soronkénti áfát")
    }

    @Test
    fun `an app issue carries its code, parameters and English message`() {
        val issue = issue("RULES_MISSING", blocking = true, "year" to 2030)
        assertThat(issue.code).isEqualTo("RULES_MISSING")
        assertThat(issue.params).isEqualTo(mapOf("year" to "2030"))
        assertThat(issue.message).isEqualTo("There is no rule book for 2030.")
        assertThat(Catalog.render(issue.catalogKey, issue.params, Language.HU)).isEqualTo("Nincs 2030. évi szabálykönyv.")
    }

    private companion object {
        /** Plural nouns a count stands before in the catalogs. */
        const val PLURAL_NOUNS =
            "attempts|times|returns|credits|figures|invoices|items|problems|records|transactions|days|fields|bytes|characters|" +
                "minutes|lines|rows|partners|alerts|questions|documents|months|errors|years|hours|checks|payments|versions|files"

        /** Hungarian names an English text keeps: NAV's systems, and the terms printed on NAV's forms and receipts. */
        val OFFICIAL_NAMES =
            listOf(
                "eÁFA",
                "ÁNYK",
                "Online Számla",
                "Ügyfélkapu",
                "(tárhely)",
                "(érkeztetési szám)",
                "(adóazonosító jel)",
                "(átalányadó)",
                "(átalányadózó)",
                "(mentes státusz)",
                "(késedelmi pótlék)",
                "(tárgyi adómentes)",
            )

        /** Parameters that hold an amount of money. */
        const val MONEY_PARAMS = "revenue|credits|paid|payable|vat|gross|cap|net|open|total|unpaid|difference|amount"

        /** The same nouns in Hungarian's plural, which never follows a number. */
        const val HUNGARIAN_PLURALS =
            "próbálkozások|alkalmak|bevallások|számlák|tételek|problémák|adatok|sorok|napok|percek|évek|karakterek|bájtok|kérdések|" +
                "figyelmeztetések|jelzések|dokumentumok|hónapok|órák|fizetések|verziók|fájlok|mezők"
    }
}
