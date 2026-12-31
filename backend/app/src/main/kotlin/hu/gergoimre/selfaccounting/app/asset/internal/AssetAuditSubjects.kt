package hu.gergoimre.selfaccounting.app.asset.internal

import hu.gergoimre.selfaccounting.app.asset.api.ASSET_AUDIT_SUBJECT
import hu.gergoimre.selfaccounting.app.asset.api.AssetId
import hu.gergoimre.selfaccounting.app.audit.api.AuditSubject
import hu.gergoimre.selfaccounting.app.audit.api.AuditSubjects
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import org.springframework.stereotype.Component

/** Names an asset in the audit log by the name the owner gave it. */
@Component
class AssetAuditSubjects(
    private val repository: AssetRepository,
) : AuditSubjects {
    override val types = setOf(ASSET_AUDIT_SUBJECT)

    override fun subjects(
        type: String,
        refs: Set<String>,
    ): Map<String, AuditSubject> =
        repository.findAll(refs.mapNotNull(Ids::parseOrNull).map(::AssetId)).associate { asset ->
            asset.id.toString() to AuditSubject(Catalog.text("audit.value.plain", "value" to asset.name))
        }
}
