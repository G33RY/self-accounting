package hu.gergoimre.selfaccounting.nav.common

import hu.gergoimre.selfaccounting.nav.xml.ntca.BasicHeaderType
import hu.gergoimre.selfaccounting.nav.xml.ntca.CryptoType
import hu.gergoimre.selfaccounting.nav.xml.ntca.UserHeaderType
import java.security.SecureRandom
import java.time.Clock
import java.time.temporal.ChronoUnit

/** The `header` and `user` blocks of one signed request. */
class SignedHeader(
    val header: BasicHeaderType,
    val user: UserHeaderType,
)

/**
 * Builds the NTCA common `header` + `user` blocks shared by Online Számla and eÁFA M2M: a fresh
 * requestId, the current UTC timestamp, the password hash and the request signature.
 */
class NavRequestAuth(
    private val credentials: NavCredentials,
    private val clock: Clock,
    private val requestIds: () -> String = { randomRequestId() },
) {
    fun sign(
        requestVersion: String,
        operationHashes: List<String> = emptyList(),
    ): SignedHeader {
        val requestId = requestIds()
        require(REQUEST_ID.matches(requestId)) { "requestId must match ${REQUEST_ID.pattern}" }
        val now = clock.instant().truncatedTo(ChronoUnit.MILLIS)
        val header =
            BasicHeaderType().apply {
                this.requestId = requestId
                timestamp = NavTime.timestamp(now)
                this.requestVersion = requestVersion
                headerVersion = HEADER_VERSION
            }
        val user =
            UserHeaderType().apply {
                login = credentials.login
                passwordHash = crypto("SHA-512", NavCrypto.passwordHash(credentials.password))
                taxNumber = credentials.taxNumber
                requestSignature = crypto("SHA3-512", NavCrypto.requestSignature(requestId, now, credentials.signKey, operationHashes))
            }
        return SignedHeader(header, user)
    }

    private fun crypto(
        type: String,
        hash: String,
    ) = CryptoType().apply {
        cryptoType = type
        value = hash
    }

    companion object {
        const val HEADER_VERSION = "1.0"
        private val REQUEST_ID = Regex("[+a-zA-Z0-9_]{1,30}")
        private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        private val random = SecureRandom()

        private const val REQUEST_ID_LENGTH = 30

        /**
         * 30 characters: [prefix] (NavSoftware.requestIdPrefix) followed by random alphanumerics; NAV
         * requires uniqueness per taxpayer.
         */
        fun randomRequestId(prefix: String = ""): String =
            prefix + (1..REQUEST_ID_LENGTH - prefix.length).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
    }
}
