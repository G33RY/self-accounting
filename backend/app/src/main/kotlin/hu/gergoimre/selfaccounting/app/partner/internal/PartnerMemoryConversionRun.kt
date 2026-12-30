package hu.gergoimre.selfaccounting.app.partner.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.common.SingleRowTable
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.PARTNER_STATE
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.SUPPLIER_MEMORY
import hu.gergoimre.selfaccounting.core.partner.IdentifierKind
import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.stereotype.Repository
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.OffsetDateTime

/** The old `supplier_memory` rows, read only to convert them, and whether that happened. */
@Repository
class SupplierMemoryRowsRepository(
    private val dsl: DSLContext,
    clock: Clock,
) {
    private val state = SingleRowTable(dsl, clock, PARTNER_STATE)

    fun all(): List<SupplierMemoryRow> =
        dsl.selectFrom(SUPPLIER_MEMORY).orderBy(SUPPLIER_MEMORY.PARTNER_KEY).fetch { r ->
            SupplierMemoryRow(
                key = r.partnerKey,
                partnerName = r.partnerName,
                bankCategory = r.bankCategory,
                vatTreatment = r.vatTreatment,
                supplyKind = r.supplyKind,
                deductibleShare = r.deductibleShare,
                aliasOf = r.aliasOf,
                note = r.note,
                revenueInFull = r.revenueInFull == true,
                decidedBy = r.decidedBy,
                decidedAt = r.decidedAt,
            )
        }

    fun convertedAt(): OffsetDateTime? = state.read(PARTNER_STATE.MEMORY_CONVERTED_AT)

    fun markConverted(at: OffsetDateTime) = state.write(PARTNER_STATE.MEMORY_CONVERTED_AT, at)
}

/**
 * Converts the supplier memory into partners once, at the first start of this version: in the
 * deploy's migrate-only run, or at boot where the app migrates itself. Afterwards the partner
 * tables are the only store of the owner's decisions; the old table is kept until it is dropped.
 */
@Component
class PartnerMemoryConversionRun(
    private val rows: SupplierMemoryRowsRepository,
    private val partners: PartnerRepository,
    private val identifierRepo: PartnerIdentifierRepository,
    private val decisionRepo: PartnerDecisionRepository,
    private val audit: AuditLog,
    private val tx: TransactionTemplate,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // Before the start-up jobs (order 0): the owner decisions seed writes to the converted partners.
    @EventListener(ApplicationReadyEvent::class)
    @Order(-1)
    fun onStart() {
        convert()
    }

    /** The number of partners made; null when the memory was converted before. */
    fun convert(): Int? =
        tx.execute {
            if (rows.convertedAt() != null) return@execute null
            val converted = SupplierMemoryConversion.convert(rows.all()) { actor -> actor.startsWith(Actor.OWNER_DECISIONS_PREFIX) }
            for (p in converted) {
                val id =
                    partners.insert(
                        NewPartner(
                            displayName = p.displayName,
                            nameKey = SupplierMemoryConversion.nameKey(p.displayName),
                            nameSource = p.nameSource,
                            nameAsOf = null,
                            kind = p.kind,
                            country = null,
                            provisional = false,
                            lookUpTaxpayer = p.identifiers.any { it.first.kind == IdentifierKind.HU_TAX },
                        ),
                    )
                p.identifiers.forEach { (identifier, origin) -> identifierRepo.addIdentifier(id, identifier, origin, null) }
                p.decisions.forEach { (field, d) -> decisionRepo.setDecision(id, field, d.value, d.note, d.decidedBy, d.decidedAt) }
            }
            rows.markConverted(clock.instant().utc())
            if (converted.isNotEmpty()) {
                audit.record(
                    Actor.SYSTEM,
                    AuditAction.PARTNER_MEMORY_CONVERTED,
                    details = mapOf("partners" to converted.size, "decisions" to converted.sumOf { it.decisions.size }),
                )
                log.info("Supplier memory converted: {} partners", converted.size)
            }
            converted.size
        }
}
