package hu.gergoimre.selfaccounting.app.document.api

/**
 * Decides the stored MIME type. Mail clients often label attachments application/octet-stream, so
 * the file's magic bytes and extension win over the declared type.
 */
object FileTypes {
    const val PDF = "application/pdf"
    const val XML = "application/xml"
    private val UTF8_BOM = listOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

    /** A JPEG's start-of-image marker. */
    private val JPEG_START = listOf(0xFF.toByte(), 0xD8.toByte())

    /** Shorter than this is no JPEG, whatever its first bytes. */
    private const val MIN_JPEG_BYTES = 4
    val IMAGES = setOf("image/jpeg", "image/png", "image/gif", "image/webp", "image/heic")

    private val byExtension =
        mapOf(
            "pdf" to PDF,
            "xml" to XML,
            "jpg" to "image/jpeg",
            "jpeg" to "image/jpeg",
            "png" to "image/png",
            "gif" to "image/gif",
            "webp" to "image/webp",
            "heic" to "image/heic",
        )

    fun detect(
        bytes: ByteArray,
        fileName: String?,
        declared: String?,
    ): String? = byContent(bytes) ?: byLabel(fileName, declared)

    /** The type the magic bytes show. */
    private fun byContent(bytes: ByteArray): String? =
        when {
            startsWith(bytes, "%PDF") -> PDF
            startsWith(bytes, "\u0089PNG") -> "image/png"
            bytes.size >= MIN_JPEG_BYTES && bytes.take(JPEG_START.size) == JPEG_START -> "image/jpeg"
            startsWith(bytes, "<?xml") -> XML
            bytes.take(UTF8_BOM.size) == UTF8_BOM && startsWith(bytes.copyOfRange(UTF8_BOM.size, bytes.size), "<?xml") -> XML
            else -> null
        }

    /** The type the declared MIME type or the file name's extension names, for content without magic bytes. */
    private fun byLabel(
        fileName: String?,
        declared: String?,
    ): String? {
        val declaredType = declared?.substringBefore(';')?.trim()?.lowercase()
        val ext = fileName?.substringAfterLast('.', "")?.lowercase()
        return when {
            declaredType == PDF -> null

            // claims PDF but is not one: refuse rather than store junk
            declaredType == "text/xml" || declaredType == XML -> XML

            declaredType in IMAGES -> declaredType

            ext != null && ext in byExtension && byExtension[ext] != PDF -> byExtension[ext]

            else -> null
        }
    }

    fun isExtractable(mime: String): Boolean = mime == PDF || mime in setOf("image/jpeg", "image/png", "image/gif", "image/webp")

    private fun startsWith(
        bytes: ByteArray,
        prefix: String,
    ): Boolean = bytes.size >= prefix.length && prefix.indices.all { bytes[it] == prefix[it].code.toByte() }
}
