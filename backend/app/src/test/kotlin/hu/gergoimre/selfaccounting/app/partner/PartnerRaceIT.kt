package hu.gergoimre.selfaccounting.app.partner

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.partner.api.ObservedParty
import hu.gergoimre.selfaccounting.app.partner.api.PartnerResolution
import hu.gergoimre.selfaccounting.app.partner.api.Partners
import hu.gergoimre.selfaccounting.app.writeWhileAnotherCommits
import hu.gergoimre.selfaccounting.core.partner.DataSource
import hu.gergoimre.selfaccounting.core.partner.PrintedParty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDate

/**
 * Two writers meeting the same new supplier at once (the NAV sync and a document read from the
 * owner's upload, say) both find nobody holding its tax number. Only one partner may hold it; the
 * other writer links its invoice to that partner instead of failing.
 */
class PartnerRaceIT : IntegrationTest() {
    @Autowired lateinit var partners: Partners

    @Autowired lateinit var tx: TransactionTemplate

    private fun seen(name: String) =
        ObservedParty(
            party = PrintedParty(name = name, taxNumber = "12345676-2-41", country = "HU"),
            seenOn = LocalDate.parse("2026-11-05"),
            origin = DataSource.NAV,
            confirmed = true,
        )

    @Test
    fun `a new supplier met by two writers at once becomes one partner, and both link to it`() {
        lateinit var first: PartnerResolution

        val second =
            writeWhileAnotherCommits(tx, jdbc, "partner_identifier", other = { first = partners.resolve(seen("Example Supplier Kft")) }) {
                tx.execute { partners.resolve(seen("Example Supplier Kft.")) }
            }

        first.partnerId.shouldNotBeNull()
        second.partnerId shouldBe first.partnerId
        count("partner", "display_name like 'Example Supplier%'") shouldBe 1
        count("partner_identifier", "kind = 'HU_TAX'") shouldBe 1
    }
}
