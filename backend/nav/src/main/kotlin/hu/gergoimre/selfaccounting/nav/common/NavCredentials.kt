package hu.gergoimre.selfaccounting.nav.common

/**
 * A NAV technical user (technikai felhasználó) and its keys. The same user and keys authenticate to
 * Online Számla and eÁFA M2M. [taxNumber] is the 8-digit törzsszám of the taxpayer the user belongs to.
 *
 * [toString] never prints the secrets, so the object is safe to log.
 */
class NavCredentials(
    val login: String,
    val password: String,
    val signKey: String,
    val exchangeKey: String,
    val taxNumber: String,
) {
    init {
        require(TAX_NUMBER.matches(taxNumber)) { "taxNumber must be the 8-digit törzsszám" }
        require(login.isNotBlank() && password.isNotEmpty() && signKey.isNotEmpty()) { "login, password and signKey are required" }
    }

    override fun toString(): String = "NavCredentials(login=$login, taxNumber=$taxNumber, secrets=<redacted>)"

    companion object {
        private val TAX_NUMBER = Regex("[0-9]{8}")
    }
}

/**
 * The software block every request carries. NAV uses it to contact the developer about faulty data.
 * [softwareId] is 18 characters `[0-9A-Z\-]`, by NAV's convention the country code, the developer's
 * tax number and the developer's own suffix (e.g. `HU12345676-ABC0001`); [softwareDevTaxNumber] is that
 * developer's tax number. Both identify whoever runs this copy, so they come from configuration and
 * have no default.
 *
 * [requestIdPrefix] is not sent in this block: it starts every requestId (NavRequestAuth), so the
 * developer can tell their own requests apart in NAV's logs. Empty means a fully random requestId.
 */
data class NavSoftware(
    val softwareId: String,
    val softwareDevTaxNumber: String,
    val requestIdPrefix: String = "",
    val softwareName: String = "self-accounting",
    val softwareOperation: SoftwareOperation = SoftwareOperation.LOCAL_SOFTWARE,
    val softwareMainVersion: String = "0.1",
    val softwareDevName: String = "self-accounting",
    val softwareDevContact: String = "n/a",
    val softwareDevCountryCode: String = "HU",
) {
    init {
        require(SOFTWARE_ID.matches(softwareId)) { "softwareId must be 18 characters of [0-9A-Z-]" }
        require(softwareDevTaxNumber.isNotBlank()) { "softwareDevTaxNumber is required" }
        require(REQUEST_ID_PREFIX.matches(requestIdPrefix)) { "requestIdPrefix must be at most 10 characters of [+a-zA-Z0-9_]" }
    }

    enum class SoftwareOperation { LOCAL_SOFTWARE, ONLINE_SERVICE }

    private companion object {
        val SOFTWARE_ID = Regex("[0-9A-Z\\-]{18}")

        // At most a third of the 30-character requestId, so the random rest keeps it unique.
        val REQUEST_ID_PREFIX = Regex("[+a-zA-Z0-9_]{0,10}")
    }
}
