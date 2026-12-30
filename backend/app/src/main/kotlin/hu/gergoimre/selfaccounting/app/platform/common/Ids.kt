package hu.gergoimre.selfaccounting.app.platform.common

import hu.gergoimre.platform.core.id.Identifier
import hu.gergoimre.platform.core.id.deterministicId
import java.security.SecureRandom
import java.time.Clock
import java.util.UUID

/**
 * Row ids. A new row gets a UUIDv7 (RFC 9562 §5.7) from the app's clock, so "order by id" is
 * creation order. A row nothing reads back in creation order and that has a natural key (an MNB
 * rate, a done obligation) gets a [deterministicId] of that key instead.
 */
object Ids {
    private val random = SecureRandom()
    private var lastMillis = -1L
    private var counter = 0

    /**
     * A UUIDv7 that sorts after every id this process made before (RFC 9562 §6.2 method 1: a
     * 12-bit counter in `rand_a`). Ordered ids keep "order by id" in creation order even while the
     * clock stands still or steps back, which a test clock does.
     */
    @Synchronized
    fun newId(clock: Clock): UUID {
        val now = clock.millis()
        if (now > lastMillis) {
            lastMillis = now
            counter = 0
        } else if (++counter > MAX_COUNTER) {
            lastMillis++
            counter = 0
        }
        val high = (lastMillis shl TIMESTAMP_SHIFT) or VERSION_7 or counter.toLong()
        val low = (random.nextLong() ushr 2) or VARIANT_RFC
        return UUID(high, low)
    }

    /** [text] as an id when it is one in canonical lower-case form; null for anything else (input from outside). */
    fun parseOrNull(text: String): UUID? = if (CANONICAL.matches(text)) UUID.fromString(text) else null

    /** The id of the row a natural key from outside the app names; the same key always gives the same id. */
    fun of(
        namespace: String,
        naturalKey: String,
    ): UUID = deterministicId(namespace, naturalKey)

    private val CANONICAL = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private const val TIMESTAMP_SHIFT = 16
    private const val VERSION_7 = 0x7000L
    private const val MAX_COUNTER = 0xFFF
    private const val VARIANT_RFC = Long.MIN_VALUE
}

/** Binds a typed id as its UUID: JDBC knows no value classes. */
val Identifier?.uuid: UUID? get() = this?.value
