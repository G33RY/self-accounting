package hu.gergoimre.selfaccounting.app.seed

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.partner.api.PartnerDecisions
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.seed.internal.OwnerDecisions
import hu.gergoimre.selfaccounting.app.seed.internal.OwnerDecisionsSeed
import hu.gergoimre.selfaccounting.core.partner.DecisionField
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.multipart
import java.nio.file.Path
import java.util.UUID

class OwnerDecisionsSeedIT : IntegrationTest() {
    @Autowired lateinit var seed: OwnerDecisionsSeed

    @Autowired lateinit var partnerDecisions: PartnerDecisions

    /** The fictional example the deploy docs point adopters to; the test's working directory is backend/app. */
    private val example: Path = Path.of("../../deploy/owner-decisions.example.json")

    private fun decisions(): OwnerDecisions = seed.read(example)

    @Test
    fun `without OWNER_DECISIONS_FILE no decisions are loaded`() {
        seed.applyConfigured() shouldBe null

        count("partner_decision") shouldBe 0
    }

    @Test
    fun `a configured file that is missing fails the seed instead of loading nothing`() {
        shouldThrow<IllegalStateException> { seed.read(Path.of("does-not-exist.json")) }.message shouldContain "OWNER_DECISIONS_FILE"
    }

    @Test
    fun `the seed is loaded once per version`() {
        val v1 = decisions()
        val entries = v1.suppliers.size + v1.bank.size

        seed.apply(v1) shouldBe entries
        seed.apply(v1) shouldBe 0

        // Each entry's partner holds its fields: 3 + 3 + 2 + 2 supplier fields, category and revenue-in-full per bank name.
        count("partner", "id in (select partner_id from partner_decision)") shouldBe entries
        count("partner_decision") shouldBe 14
        count("audit_log", "action = 'OWNER_DECISIONS_SEED'") shouldBe 1
        count("question") shouldBe 0
    }

    @Test
    fun `a later seed version never overwrites what the owner decided in the app, and still writes the entry's other fields`() {
        val v1 = decisions()
        seed.apply(v1)
        val hosting = hostingPartner()
        partnerDecisions.remember(
            hosting,
            mapOf(DecisionField.VAT_TREATMENT_INBOUND to VatTreatment.NO_VAT_PURCHASE.name),
            "owner",
            "owner@example.test",
        )

        seed.apply(v1.copy(version = v1.version + 1)) shouldBe v1.suppliers.size + v1.bank.size

        decision(hosting, DecisionField.VAT_TREATMENT_INBOUND) shouldBe ("NO_VAT_PURCHASE" to "owner@example.test")
        decision(hosting, DecisionField.SUPPLY_KIND) shouldBe ("SERVICE" to "${OwnerDecisionsSeed.ACTOR_PREFIX}${v1.version + 1}")
    }

    @Test
    fun `a supplier whose invoices the owner recorded as due on issue gets that decision, and the others none`() {
        val v1 = decisions()
        seed.apply(v1)

        decision(cloudPartner(), DecisionField.DUE_ON_ISSUE) shouldBe ("true" to "${OwnerDecisionsSeed.ACTOR_PREFIX}${v1.version}")
        count("partner_decision", "field = 'DUE_ON_ISSUE'") shouldBe 1
    }

    /** The partner of the example's cloud supplier, found by its EU VAT number. */
    private fun cloudPartner(): PartnerId =
        PartnerId(
            jdbc
                .sql("select partner_id from partner_identifier where kind = 'EU_VAT' and normalised like '%123456789'")
                .query(UUID::class.java)
                .single(),
        )

    /** The partner of the example's hosting supplier, found by its tax number. */
    private fun hostingPartner(): PartnerId =
        PartnerId(
            jdbc
                .sql("select partner_id from partner_identifier where kind = 'HU_TAX' and normalised = '24681353'")
                .query(UUID::class.java)
                .single(),
        )

    private fun decision(
        partner: PartnerId,
        field: DecisionField,
    ): Pair<String, String> =
        jdbc
            .sql("select value, decided_by from partner_decision where partner_id = ? and field = ?")
            .params(partner.value, field.name)
            .query { rs, _ -> rs.getString(1) to rs.getString(2) }
            .single()

    @Test
    fun `the seed leaves the switchover date to MANAGED_FROM or the Settings page`() {
        jdbc.sql("update settings set managed_from = null").update()

        seed.apply(decisions())

        count("settings", "managed_from is not null") shouldBe 0
        count("audit_log", "action = 'SETTINGS_CHANGE'") shouldBe 0
    }

    @Test
    fun `a forint cashback credit is explained as revenue in full`() {
        seed.apply(decisions())

        mockMvc
            .multipart("/api/v1/bank-imports") {
                idempotencyKey()

                file(
                    MockMultipartFile(
                        "file",
                        "dec.csv",
                        "text/csv",
                        """
                        Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance
                        CASHBACK,Current,2026-12-05 10:00:00,2026-12-05 10:00:05,Pro Cashback,412.00,0.00,HUF,COMPLETED,412.00
                        """.trimIndent().toByteArray(),
                    ),
                )
                param("accountId", firstBankAccount())
            }.andExpect { status { isOk() } }

        val explained =
            jdbc
                .sql(
                    "select explained_net_huf::text || '|' || explanation from bank_transaction",
                ).query { rs, _ -> rs.getString(1) }
                .single()
        explained shouldStartWith "412.00|Revolut cashback"
    }
}
