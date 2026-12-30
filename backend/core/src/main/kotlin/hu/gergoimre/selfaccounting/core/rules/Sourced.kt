package hu.gergoimre.selfaccounting.core.rules

/**
 * How sure we are of a rule value. A provisional value (e.g. a minimum wage announced but not yet
 * published as a decree) may be used for computing, but every result built on it says so, and a
 * filing built on it needs explicit approval.
 */
enum class Certainty { CONFIRMED, PROVISIONAL }

/** A rule value together with where it comes from and how certain it is. */
data class Sourced<out T>(
    val value: T,
    val certainty: Certainty,
    val source: String,
) {
    val isProvisional: Boolean get() = certainty == Certainty.PROVISIONAL

    companion object {
        fun <T> confirmed(
            value: T,
            source: String,
        ) = Sourced(value, Certainty.CONFIRMED, source)

        fun <T> provisional(
            value: T,
            source: String,
        ) = Sourced(value, Certainty.PROVISIONAL, source)
    }
}
