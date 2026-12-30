package hu.gergoimre.selfaccounting.app.document.api

import hu.gergoimre.selfaccounting.app.platform.common.sha256Hex
import java.time.LocalDate

/**
 * Where original files (invoices, statements, NAV XML) are kept for the 8-year retention. Objects
 * are write-once: the key ends with the content's sha256, a key is never overwritten, and putting
 * the same bytes under an existing key is a no-op.
 */
interface DocumentStorage {
    /** Stores [bytes] under [key], which must end with their sha256 (see [key]). */
    fun put(
        key: String,
        bytes: ByteArray,
        contentType: String,
    )

    /** The object's bytes; [StoredObjectMissingException] when nothing is stored under [key]. */
    fun get(key: String): ByteArray

    /** Whether an object is stored under [key]; [StorageException] when the store cannot be asked. */
    fun exists(key: String): Boolean

    companion object {
        /**
         * `<yyyy>/<MM>/<sha256>` for a document, `<kind>/<yyyy>/<MM>/<sha256>` for another [kind] of
         * file (statements, NAV XML): browsable by month, unique by content.
         */
        fun key(
            kind: String?,
            receivedOn: LocalDate,
            sha256: String,
        ): String = listOfNotNull(kind, "%04d".format(receivedOn.year), "%02d".format(receivedOn.monthValue), sha256).joinToString("/")

        /** The sha256 of [bytes]; throws unless [key] is content-addressed by it. */
        fun requireContentAddressed(
            key: String,
            bytes: ByteArray,
        ): String {
            val sha = sha256Hex(bytes)
            require(key.substringAfterLast('/') == sha) { "Storage key $key is not the content's sha256 ($sha)" }
            return sha
        }
    }
}

open class StorageException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/** Nothing is stored under [key]: for a document kept for 8 years, a retention incident. */
class StoredObjectMissingException(
    val key: String,
    cause: Throwable? = null,
) : StorageException("No stored object $key", cause)
