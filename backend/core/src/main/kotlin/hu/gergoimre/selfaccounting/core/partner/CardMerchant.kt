package hu.gergoimre.selfaccounting.core.partner

/** How a card payment's merchant, as the card network prints it, is matched to the names partners hold. */
object CardMerchant {
    /** A leading part this short ("THE", "AB") is not tried: too many merchants start with it. */
    private const val MIN_PREFIX = 4

    /**
     * The names [descriptor] may be known by, longest first: the network prints the merchant with
     * whatever it adds (a domain, a city, a terminal number: "Examplehost.com", "EXAMPLESHOP
     * BUDAPEST"), so its leading words are tried down to the first, while at least [MIN_PREFIX]
     * characters long.
     */
    fun names(descriptor: String): List<PartnerIdentifier> {
        val words = PartnerIdentity.name(descriptor)?.split(' ') ?: return emptyList()
        return (words.size downTo 1)
            .map { words.take(it).joinToString(" ") }
            .filterIndexed { index, prefix -> index == 0 || prefix.length >= MIN_PREFIX }
            .mapNotNull { PartnerIdentity.parse(IdentifierKind.NAME, it) }
            .distinctBy { it.normalised }
    }
}
