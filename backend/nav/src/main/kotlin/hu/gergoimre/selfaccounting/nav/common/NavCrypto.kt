package hu.gergoimre.selfaccounting.nav.common

import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.HexFormat
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * The hashing and decryption NAV's M2M interfaces require (Online Számla spec v3.0 §1.5, eÁFA API
 * Gateway spec §2.4). Every hash NAV compares is uppercase hex.
 */
object NavCrypto {
    private const val AES_128_KEY_BYTES = 16
    private val HEX = HexFormat.of().withUpperCase()
    private val SIGNATURE_TIMESTAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC)

    /** `passwordHash` with `cryptoType="SHA-512"`. */
    fun passwordHash(password: String): String = sha512(password)

    /**
     * `requestSignature` with `cryptoType="SHA3-512"`. The partial authentication is requestId + the UTC
     * timestamp as `yyyyMMddHHmmss` + the signing key. For manageInvoice and manageAnnulment, the
     * per-index hashes from [operationHash] are appended in index order before the final hash.
     */
    fun requestSignature(
        requestId: String,
        timestamp: Instant,
        signKey: String,
        operationHashes: List<String> = emptyList(),
    ): String {
        val base =
            buildString {
                append(requestId)
                append(SIGNATURE_TIMESTAMP.format(timestamp))
                append(signKey)
                operationHashes.forEach(::append)
            }
        return sha3x512(base)
    }

    /** Index hash for manageInvoice: SHA3-512 of the operation literal (e.g. `CREATE`) + the base64 invoice data, exactly as sent. */
    fun operationHash(
        operation: String,
        base64Data: String,
    ): String = sha3x512(operation + base64Data)

    /** Decrypts `encodedExchangeToken` (already base64-decoded) with the exchange key: AES-128-ECB, PKCS#5 padding. */
    fun decryptExchangeToken(
        encryptedToken: ByteArray,
        exchangeKey: String,
    ): String {
        val key = exchangeKey.toByteArray(Charsets.UTF_8)
        require(key.size == AES_128_KEY_BYTES) { "the exchange key must be 16 bytes for AES-128" }
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
        return String(cipher.doFinal(encryptedToken), Charsets.UTF_8)
    }

    fun sha512(text: String): String = hash("SHA-512", text.toByteArray(Charsets.UTF_8))

    fun sha3x512(text: String): String = hash("SHA3-512", text.toByteArray(Charsets.UTF_8))

    fun sha3x512(bytes: ByteArray): String = hash("SHA3-512", bytes)

    private fun hash(
        algorithm: String,
        bytes: ByteArray,
    ): String = HEX.formatHex(MessageDigest.getInstance(algorithm).digest(bytes))
}
