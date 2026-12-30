package hu.gergoimre.selfaccounting.app.platform.config

import hu.gergoimre.selfaccounting.app.platform.common.HuTaxNumberFormat
import hu.gergoimre.selfaccounting.core.matching.OutOfScopeRevenueRate
import hu.gergoimre.selfaccounting.nav.common.NavCredentials
import hu.gergoimre.selfaccounting.nav.common.NavSoftware
import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration
import java.time.LocalDate
import java.time.format.DateTimeParseException

/**
 * Every app setting, bound from application.yaml (which maps the environment variables listed in
 * backend/app/README.md). A blank secret disables the feature that needs it instead of failing.
 */
@ConfigurationProperties("app")
data class AppProperties(
    val publicUrl: String = "http://localhost:8080",
    val staticDir: String = "",
    /** Owner's adóazonosító jel, printed as the közlemény of tax payments. */
    val ownerTaxId: String = "",
    /** The owner's own EU VAT number (közösségi adószám, e.g. HU12345678), when they have one; blank if not. */
    val ownEuVatNumber: String = "",
    /** Names the bank prints on transfers between the owner's own accounts (besides [bankAccounts] names). */
    val ownAccountNames: List<String> = emptyList(),
    val storage: Storage = Storage(),
    val access: Access = Access(),
    val telegram: Telegram = Telegram(),
    val anthropic: Anthropic = Anthropic(),
    val nav: Nav = Nav(),
    val mnb: Mnb = Mnb(),
    val intake: Intake = Intake(),
    /** The built-in account list, used when [bankAccountsFile] is blank. */
    val bankAccounts: List<BankAccountSeed> = emptyList(),
    /**
     * BANK_ACCOUNTS_FILE: a JSON file listing the bank accounts (format: deploy/bank-accounts.example.json).
     * Set, it is the account list; blank keeps [bankAccounts].
     */
    val bankAccountsFile: String = "",
    val scheduling: Scheduling = Scheduling(),
    val jobs: Jobs = Jobs(),
    /** Retry policies by job or work-item name (`app.retry.nav-sync.max-attempts`, …); unset values keep the code's defaults. */
    val retry: Map<String, Retry> = emptyMap(),
    val revenue: Revenue = Revenue(),
    val paging: Paging = Paging(),
    /**
     * MANAGED_FROM: the switchover date (an ISO date, the first day of a month). Periods ending before
     * it are the accountant's, compared in the shadow phase; from it the app files. Blank leaves it to
     * the Settings page. A value that is not a month start stops the start-up.
     */
    val managedFrom: String = "",
    /**
     * The deploy's migration run (docs/deploy.md): migrate as app_owner, upsert the configured bank
     * accounts, then exit. No scheduler, poller or start-up job runs.
     */
    val migrateOnly: Boolean = false,
    /** Migrate at start instead of only validating: local development and tests, whose Flyway logs in as app_owner. */
    val migrateAtBoot: Boolean = false,
    /**
     * OWNER_DECISIONS_FILE: a JSON file of the owner's recorded decisions (suppliers' VAT treatment,
     * bank counterparties' categories; format: deploy/owner-decisions.example.json), loaded at start
     * once per version. Blank loads none.
     */
    val ownerDecisionsFile: String = "",
) {
    /** [managedFrom] as a date; null when blank. */
    val managedFromDate: LocalDate? = parseManagedFrom(managedFrom)

    companion object {
        fun parseManagedFrom(value: String): LocalDate? {
            val text = value.trim().ifEmpty { return null }
            val date =
                try {
                    LocalDate.parse(text)
                } catch (_: DateTimeParseException) {
                    throw IllegalArgumentException(
                        "MANAGED_FROM must be an ISO date on the first day of a month (e.g. 2027-04-01), got '$text'",
                    )
                }
            require(date.dayOfMonth == 1) { "MANAGED_FROM must be the first day of a month (e.g. ${date.withDayOfMonth(1)}), got '$text'" }
            return date
        }
    }

    data class Storage(
        val kind: String = "r2",
        val localDir: String = "./local-data/documents",
        val r2: R2 = R2(),
    )

    data class R2(
        val endpoint: String = "",
        val bucket: String = "",
        val accessKeyId: String = "",
        val secretAccessKey: String = "",
    )

    /**
     * Cloudflare Access as far as the app itself is concerned; the token checks are platform-security's
     * (`platform.security.access.*`, from ACCESS_TEAM_DOMAIN and ACCESS_AUD).
     */
    data class Access(
        /** Client ID of the e-mail Worker's service token: the one service client (ServiceClients). */
        val serviceClientId: String = "",
    )

    data class Telegram(
        val botToken: String = "",
        val chatId: String = "",
        val apiBaseUrl: String = "https://api.telegram.org",
        val pollTimeout: Duration = DEFAULT_POLL_TIMEOUT,
    ) {
        val enabled: Boolean get() = botToken.isNotBlank() && chatId.isNotBlank()

        private companion object {
            val DEFAULT_POLL_TIMEOUT: Duration = Duration.ofSeconds(50)
        }
    }

    data class Anthropic(
        val apiKey: String = "",
        val model: String = "claude-sonnet-5-5",
        val timeout: Duration = DEFAULT_TIMEOUT,
        val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    ) {
        val enabled: Boolean get() = apiKey.isNotBlank()

        private companion object {
            val DEFAULT_TIMEOUT: Duration = Duration.ofMinutes(3)
            const val DEFAULT_MAX_ATTEMPTS = 3
        }
    }

    data class Nav(
        val baseUrl: String = "",
        val login: String = "",
        val password: String = "",
        val signKey: String = "",
        val exchangeKey: String = "",
        val taxNumber: String = "",
        /**
         * The `software` block of every request (nav NavSoftware): 18 characters `[0-9A-Z-]`, by NAV's
         * convention country code, developer tax number and the developer's suffix. Whoever runs the app
         * registers as its developer, so it has no default; required once the NAV credentials are set.
         */
        val softwareId: String = "",
        /** The developer's tax number in the `software` block; required once the NAV credentials are set. */
        val softwareDevTaxNumber: String = "",
        /** Starts every NAV requestId (at most 10 characters of `[+a-zA-Z0-9_]`); blank for fully random ids. */
        val requestIdPrefix: String = "",
        /**
         * EAFA_BASE_URL: eÁFA M2M up to `/analyticsService/v2`; blank leaves NAV submission off. It uses the
         * same technical user, tax number and software block as Online Számla (docs/deploy.md lists its rights).
         */
        val eafaBaseUrl: String = "",
    ) {
        val configured: Boolean get() = listOf(baseUrl, login, password, signKey, exchangeKey, taxNumber).all { it.isNotBlank() }

        /** NAV submission is on: the NAV credentials and [eafaBaseUrl] are all set. */
        val eafaConfigured: Boolean get() = configured && eafaBaseUrl.isNotBlank()

        /** The one technical user's credentials, for every NAV interface. */
        fun credentials(): NavCredentials = NavCredentials(login, password, signKey, exchangeKey, taxNumberBase)

        fun software(): NavSoftware = NavSoftware(softwareId, softwareDevTaxNumber, requestIdPrefix)

        /** First eight digits (törzsszám) of the taxpayer's own tax number, used to tell sales from purchases. */
        val taxNumberBase: String get() = taxNumber.filter(Char::isDigit).take(HuTaxNumberFormat.TORZSSZAM_DIGITS)
    }

    data class Mnb(
        val url: String = "http://www.mnb.hu/arfolyamok.asmx",
        val baseRateUrl: String = "http://www.mnb.hu/alapkamat.asmx",
        val currencies: List<String> = listOf("EUR", "USD", "GBP", "CHF"),
        val timeout: Duration = DEFAULT_TIMEOUT,
    ) {
        private companion object {
            val DEFAULT_TIMEOUT: Duration = Duration.ofSeconds(30)
        }
    }

    data class Intake(
        /** Sender domains whose mail is a NAV notification (tárhely), not an invoice. */
        val navSenderDomains: List<String> = listOf("nav.gov.hu"),
        /** Other state senders (any subdomain): their mail is a WARNING alert, not an invoice. */
        val govSenderDomains: List<String> = listOf("gov.hu"),
        /** Largest raw e-mail accepted (20 MiB, the e-mail Worker's MAX_MESSAGE_BYTES); larger is 413. */
        val maxMessageBytes: Long = DEFAULT_MAX_MESSAGE_BYTES,
    ) {
        private companion object {
            const val DEFAULT_MAX_MESSAGE_BYTES: Long = 20L * 1024 * 1024
        }
    }

    data class BankAccountSeed(
        val code: String,
        val bank: String,
        val name: String,
        val currency: String,
        val iban: String = "",
        /** MONTHLY or QUARTERLY: how often the account's statement is due (bank internal BankAccountsConfig checks it). */
        val statements: String = "",
    )

    data class Scheduling(
        val enabled: Boolean = true,
    )

    data class Jobs(
        /** How often the dispatcher looks for due jobs. */
        val tick: Duration = DEFAULT_TICK,
        /** A cron fire found due later than this is a missed run (journalled and alerted). */
        val missedGrace: Duration = DEFAULT_MISSED_GRACE,
    ) {
        private companion object {
            val DEFAULT_TICK: Duration = Duration.ofSeconds(15)
            val DEFAULT_MISSED_GRACE: Duration = Duration.ofMinutes(10)
        }
    }

    data class Retry(
        val maxAttempts: Int? = null,
        val firstDelay: Duration? = null,
        val maxDelay: Duration? = null,
    )

    /**
     * Keys that sign list cursors (D5): APP_CURSOR_KEY, 32+ random bytes in base64, required. During a
     * rotation the old key goes to APP_PREVIOUS_CURSOR_KEY, so cursors already handed out stay readable.
     */
    data class Paging(
        val cursorKey: String = "",
        val previousCursorKey: String = "",
    )

    data class Revenue(
        /**
         * Which rate converts foreign-currency revenue from a sale with no Hungarian VAT base (EU B2B,
         * non-EU services) for the átalány: an open legal question, so UNDECIDED blocks such revenue
         * until the owner records the answer agreed with the accountant (core OutOfScopeRevenueRate).
         */
        val outOfScopeRate: OutOfScopeRevenueRate = OutOfScopeRevenueRate.UNDECIDED,
    )
}
