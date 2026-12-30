package hu.gergoimre.selfaccounting.core.partner

/** How a card payment's merchant, as the card network prints it, is matched to the names partners hold. */
object CardMerchant {
    /** A leading part this short ("THE", "AB") is not tried: too many merchants start with it. */
    private const val MIN_PREFIX = 4

    /**
     * A payment processor that prints its own name, a star, then the merchant it collects for
     * ("BARION *EXAMPLESHOP"). Its name alone is never tried: it would link every charge it collects
     * to the processor's own partner. Without the star the name is a merchant of its own ("GOOGLE CLOUD").
     */
    private val PROCESSOR = Regex("""^\s*(?:BARION|PAYPAL|SUMUP|SQ|GOOGLE)\s*\*\s*(.*\S.*)$""", RegexOption.IGNORE_CASE)

    /** Amazon Marketplace prints itself as the merchant, then a country and an order reference that changes on every charge. */
    private val MARKETPLACE = Regex("""^\s*(AMZN\s+MKTP)\b""", RegexOption.IGNORE_CASE)

    /**
     * The names [descriptor] may be known by, longest first: the network prints the merchant with
     * whatever it adds (a domain, a city, a terminal number: "Examplehost.com", "EXAMPLESHOP
     * BUDAPEST"), so its leading words are tried down to the first, while at least [MIN_PREFIX]
     * characters long. Behind a processor's prefix the whole descriptor is tried, then the merchant's
     * leading words.
     */
    fun names(descriptor: String): List<PartnerIdentifier> {
        MARKETPLACE.find(descriptor)?.let { return listOfNotNull(PartnerIdentity.parse(IdentifierKind.NAME, it.groupValues[1])) }
        val merchant = PROCESSOR.find(descriptor)?.groupValues?.get(1) ?: return leadingWords(descriptor)
        return (listOfNotNull(PartnerIdentity.parse(IdentifierKind.NAME, descriptor)) + leadingWords(merchant)).distinctBy { it.normalised }
    }

    /**
     * The name a card charge's merchant is remembered by, as printed: behind a processor's prefix the
     * merchant, for the marketplace the marketplace; else the whole descriptor.
     */
    fun merchant(descriptor: String): String =
        MARKETPLACE.find(descriptor)?.groupValues?.get(1)
            ?: PROCESSOR
                .find(descriptor)
                ?.groupValues
                ?.get(1)
                ?.trim()
            ?: descriptor

    private fun leadingWords(name: String): List<PartnerIdentifier> {
        val words = PartnerIdentity.name(name)?.split(' ') ?: return emptyList()
        return (words.size downTo 1)
            .map { words.take(it).joinToString(" ") }
            .filterIndexed { index, prefix -> index == 0 || prefix.length >= MIN_PREFIX }
            .mapNotNull { PartnerIdentity.parse(IdentifierKind.NAME, it) }
            .distinctBy { it.normalised }
    }
}
