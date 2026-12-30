package hu.gergoimre.selfaccounting.nav.common

import java.math.BigDecimal

/**
 * NAV stores numbers without trailing zeros: an invoice sent with `100000.00` comes back as `100000`.
 * Projections normalise every amount this way so a value read back from NAV equals the value sent
 * (BigDecimal equality is scale-sensitive). The numeric value never changes.
 */
fun BigDecimal.navNormalized(): BigDecimal = stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }
