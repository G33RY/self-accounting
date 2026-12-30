package hu.gergoimre.selfaccounting.app.nav.internal

import hu.gergoimre.selfaccounting.app.partner.api.PostalAddress
import hu.gergoimre.selfaccounting.app.partner.api.TaxpayerLookupFailed
import hu.gergoimre.selfaccounting.app.partner.api.TaxpayerRecord
import hu.gergoimre.selfaccounting.app.partner.api.TaxpayerRegister
import hu.gergoimre.selfaccounting.nav.common.NavApiException
import hu.gergoimre.selfaccounting.nav.common.NavTransportException
import hu.gergoimre.selfaccounting.nav.eafa.EafaClient.Companion.isMissingPermission
import hu.gergoimre.selfaccounting.nav.onlineszamla.OnlineSzamlaClient

/** queryTaxpayer through the NAV client; without NAV credentials it is off and nothing is looked up. */
class NavTaxpayerRegister(
    private val client: OnlineSzamlaClient?,
) : TaxpayerRegister {
    override val enabled: Boolean get() = client != null

    override fun lookup(torzsszam: String): TaxpayerRecord {
        val nav = checkNotNull(client) { "NAV Online Számla is not configured (NAV_* settings)" }
        val info =
            try {
                nav.queryTaxpayer(torzsszam)
            } catch (e: NavApiException) {
                throw TaxpayerLookupFailed(e.message, e, missingPermission = e.isMissingPermission)
            } catch (e: NavTransportException) {
                throw TaxpayerLookupFailed(e.message, e, missingPermission = false)
            }
        // The seat (HQ) is the partner's address; a taxpayer without one gives its first listed address.
        val address = (info.addresses.firstOrNull { it.type == HEADQUARTERS } ?: info.addresses.firstOrNull())?.address
        return TaxpayerRecord(
            valid = info.valid,
            name = info.name,
            address = address?.let { PostalAddress(it.countryCode, it.postalCode, it.city, it.street) },
        )
    }

    private companion object {
        const val HEADQUARTERS = "HQ"
    }
}
