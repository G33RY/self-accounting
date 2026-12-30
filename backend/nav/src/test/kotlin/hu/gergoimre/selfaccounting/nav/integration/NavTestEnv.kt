package hu.gergoimre.selfaccounting.nav.integration

import hu.gergoimre.selfaccounting.nav.common.NavCredentials
import hu.gergoimre.selfaccounting.nav.common.NavSoftware
import hu.gergoimre.selfaccounting.nav.eafa.EafaConfig
import hu.gergoimre.selfaccounting.nav.onlineszamla.OnlineSzamlaConfig
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path

/**
 * The NAV TEST technical user from `~/.config/self-accounting/nav-test.env` (keys NAV_ENV, NAV_BASE_URL,
 * NAV_LOGIN, NAV_PASSWORD, NAV_SIGN_KEY, NAV_EXCHANGE_KEY, NAV_TAX_NUMBER: the 8-digit törzsszám of the
 * taxpayer the technical user belongs to, NAV_SOFTWARE_ID, NAV_SOFTWARE_DEV_TAX_NUMBER; optional
 * NAV_EAFA_BASE_URL, NAV_REQUEST_ID_PREFIX). Values are never printed: [toString] and every error message
 * name keys only.
 */
class NavTestEnv private constructor(
    private val values: Map<String, String>,
) {
    val onlineSzamlaBaseUrl: URI = URI(required("NAV_BASE_URL"))
    val eafaBaseUrl: URI = values["NAV_EAFA_BASE_URL"]?.let(::URI) ?: EafaConfig.TEST_BASE_URL

    val credentials =
        NavCredentials(
            login = required("NAV_LOGIN"),
            password = required("NAV_PASSWORD"),
            signKey = required("NAV_SIGN_KEY"),
            exchangeKey = required("NAV_EXCHANGE_KEY"),
            taxNumber = required("NAV_TAX_NUMBER"),
        )

    /** The taxpayer the NAV TEST technical user belongs to. */
    val taxNumber: String get() = credentials.taxNumber

    val software =
        NavSoftware(
            softwareId = required("NAV_SOFTWARE_ID"),
            softwareDevTaxNumber = required("NAV_SOFTWARE_DEV_TAX_NUMBER"),
            requestIdPrefix = values["NAV_REQUEST_ID_PREFIX"].orEmpty(),
        )

    /** Refuses to go on unless both services point at NAV's TEST environment, so seeding can never hit production. */
    fun requireTestEnvironment() {
        check(
            onlineSzamlaBaseUrl.toString().contains("api-test"),
        ) { "refusing to run: NAV_BASE_URL is not the NAV TEST environment (api-test)" }
        check(
            eafaBaseUrl.toString().contains("api-test"),
        ) { "refusing to run: the eÁFA base URL is not the NAV TEST environment (api-test)" }
    }

    fun onlineSzamla() = OnlineSzamlaConfig(onlineSzamlaBaseUrl, credentials, software)

    fun eafa(requestVersion: String = "1.0") = EafaConfig(eafaBaseUrl, credentials, software, requestVersion = requestVersion)

    private fun required(key: String): String = values[key]?.takeIf { it.isNotBlank() } ?: error("$FILE has no value for $key")

    override fun toString(): String = "NavTestEnv(keys=${values.keys.sorted()})"

    companion object {
        val FILE: Path = Path.of(System.getProperty("user.home"), ".config", "self-accounting", "nav-test.env")

        /** Null when the file is absent: the live tests are then skipped. */
        fun load(): NavTestEnv? {
            if (!Files.isRegularFile(FILE)) return null
            val values =
                Files
                    .readAllLines(FILE)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.startsWith("#") && it.contains('=') }
                    .associate { line ->
                        val key =
                            line
                                .substringBefore('=')
                                .trim()
                                .removePrefix("export ")
                                .trim()
                        key to
                            line
                                .substringAfter('=')
                                .trim()
                                .removeSurrounding("\"")
                                .removeSurrounding("'")
                    }
            return NavTestEnv(values)
        }
    }
}
