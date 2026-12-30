package hu.gergoimre.selfaccounting.app.platform.common

/** Lower-case hex SHA-256 of [bytes]: document content hashes and filing hashes. */
fun sha256Hex(bytes: ByteArray): String =
    java.security.MessageDigest
        .getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }

/** The first 64 bits of [sha256Hex]: enough to tell apart the versions of one alert's or question's content in its dedupe key. */
fun contentKey(bytes: ByteArray): String = sha256Hex(bytes).take(CONTENT_KEY_HEX_CHARS)

private const val CONTENT_KEY_HEX_CHARS = 16
