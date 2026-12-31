package hu.gergoimre.selfaccounting.app.audit.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditDetailLine
import hu.gergoimre.selfaccounting.app.audit.api.AuditEntry
import hu.gergoimre.selfaccounting.app.audit.api.AuditLink
import hu.gergoimre.selfaccounting.app.audit.api.AuditSubject
import hu.gergoimre.selfaccounting.app.audit.api.AuditSubjects
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.i18n.has
import hu.gergoimre.selfaccounting.core.Text
import org.springframework.stereotype.Component
import tools.jackson.core.JacksonException
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit

/**
 * Turns stored audit rows into what the owner reads: who acted, what happened (`audit.action.*`), to
 * what (named by the module that owns it, never by its id) and the details in words, one line per
 * detail (`audit.detail.<key>`). Ids in the details are named the same way; ids and hashes of no use
 * to the owner are left out.
 */
@Component
class AuditLabels(
    subjects: List<AuditSubjects>,
    private val json: Json,
    private val clock: Clock,
) {
    private val byType: Map<String, AuditSubjects> = subjects.flatMap { s -> s.types.map { it to s } }.toMap()

    /** [rows] in words, looking each subject type up once. */
    fun entries(rows: List<AuditRow>): List<AuditEntry> {
        val parsed = rows.map { it to details(it.details) }
        val wanted = mutableMapOf<String, MutableSet<String>>()
        for ((row, details) in parsed) {
            val ref = subjectRef(row, details)
            if (row.subjectType != null && ref != null) wanted.getOrPut(row.subjectType) { mutableSetOf() } += ref
            for ((key, type) in REFERENCES) refs(details[key]).forEach { wanted.getOrPut(type) { mutableSetOf() } += it }
        }
        val found = Found(wanted.mapValues { (type, refs) -> byType[type]?.subjects(type, refs).orEmpty() })
        return parsed.map { (row, details) -> entry(row, details, found) }
    }

    private class Found(
        val byType: Map<String, Map<String, AuditSubject>>,
    ) {
        fun of(
            type: String,
            ref: String,
        ): AuditSubject? = byType[type]?.get(ref)

        /** A detail naming one other subject that still exists links to it. */
        fun link(
            key: String,
            value: Any?,
        ): AuditLink? {
            val type = REFERENCES[key] ?: return null
            val ref = (value as? String) ?: return null
            val id = Ids.parseOrNull(ref)?.takeIf { of(type, ref) != null } ?: return null
            return AuditLink(type, id)
        }

        /** A subject by its name; one that no longer exists by the name the entry kept, if it kept one. */
        fun label(
            type: String,
            ref: String,
            keptName: String? = null,
        ): Text =
            of(type, ref)?.label
                ?: keptName?.let { Catalog.text("audit.subject.goneNamed", "name" to it) }
                ?: Catalog.text("audit.subject.gone", "type" to type)
    }

    private fun entry(
        row: AuditRow,
        details: Map<String, Any?>,
        found: Found,
    ): AuditEntry {
        val ref = subjectRef(row, details)
        val subject = row.subjectType?.let { type -> ref?.let { found.of(type, it) } }
        return AuditEntry(
            id = row.id,
            at = row.at,
            actor = row.actor,
            action = row.action,
            subjectType = row.subjectType,
            subjectId = row.subjectId,
            details = row.details,
            actorLabel = actor(row.actor),
            actionLabel =
                AuditAction.of(row.action)?.let { Catalog.text("audit.action.${it.name}") } ?: Catalog.text("audit.action.unknown"),
            subjectLabel = subjectLabel(row.subjectType, ref, details, found),
            detailLines = details.flatMap { (key, value) -> lines(key, value, details, subject, found) },
        )
    }

    private fun actor(actor: String): Text =
        when {
            actor == Actor.SYSTEM -> {
                Catalog.text("audit.actor.system")
            }

            actor == Actor.MANAGED_FROM_ENV -> {
                Catalog.text("audit.actor.managedFromEnv")
            }

            actor.startsWith(Actor.TELEGRAM_PREFIX) -> {
                Catalog.text("audit.actor.telegram")
            }

            actor.startsWith(Actor.OWNER_DECISIONS_PREFIX) -> {
                Catalog.text(
                    "audit.actor.ownerDecisions",
                    "version" to actor.removePrefix(Actor.OWNER_DECISIONS_PREFIX),
                )
            }

            // Anyone else signed in to the app: the one owner it serves, named as "you" like on Telegram.
            else -> {
                Catalog.text("audit.actor.owner")
            }
        }

    /** A subject without a row of its own (an obligation) is named by the key its details hold. */
    private fun subjectRef(
        row: AuditRow,
        details: Map<String, Any?>,
    ): String? = row.subjectId?.toString() ?: (details[SUBJECT_KEY] as? String).takeIf { row.subjectType in KEYED_SUBJECTS }

    /** Subjects with no id or key (the settings, a year's HIPA advance) are named by their type and details. */
    private fun subjectLabel(
        type: String?,
        ref: String?,
        details: Map<String, Any?>,
        found: Found,
    ): Text? =
        when {
            type == null -> null

            ref != null -> found.label(type, ref)

            Catalog.has(
                "audit.subject.$type",
            ) -> Catalog.text("audit.subject.$type", details.filterValues { it is String || it is Number }.toList())

            else -> Catalog.text("audit.subject.other", "type" to type)
        }

    private fun lines(
        key: String,
        value: Any?,
        details: Map<String, Any?>,
        subject: AuditSubject?,
        found: Found,
    ): List<AuditDetailLine> {
        // A name kept for a subject the entry names shows in that subject's line, not as a line of its own.
        val keptName = KEPT_NAMES.any { (reference, name) -> key == name && details[reference] != null }
        if (key in HIDDEN || isEmpty(value) || keptName) return emptyList()
        if (key == CHANGES) return changes(value).map { AuditDetailLine(it, key) }
        val words = StoredTexts.of(key, value) ?: words(key, value, details, subject, found)
        val label = "audit.detail.$key"
        val text =
            if (Catalog.has(label)) {
                Catalog.text(label, "value" to words)
            } else {
                Catalog.text(
                    "audit.detail.other",
                    "name" to key,
                    "value" to words,
                )
            }
        return listOf(AuditDetailLine(text, key, found.link(key, value)))
    }

    /** A detail's value in words: other subjects by name, before and after as a change, collections by count. */
    private fun words(
        key: String,
        value: Any?,
        details: Map<String, Any?>,
        subject: AuditSubject?,
        found: Found,
    ): Any {
        REFERENCES[key]?.let { type ->
            val keptName = KEPT_NAMES[key]?.let { details[it] as? String }
            val names = refs(value).map { found.label(type, it, keptName) }
            return if (value is List<*>) names else names.single()
        }
        subject
            ?.values
            ?.get(key)
            ?.get(value.toString())
            ?.let { return it }
        return when {
            value is Map<*, *> && value.keys.all { it in BEFORE_AFTER } -> change(key, value)
            value is Map<*, *> && key in MONEY -> money(value)
            value is List<*> && key in FIELD_LISTS -> value.mapNotNull(::fieldOf).map(::field)
            value is Map<*, *> -> Catalog.text("audit.value.count", "count" to value.size)
            value is List<*> -> Catalog.text("audit.value.count", "count" to value.size)
            else -> word(key, value)
        }
    }

    private fun change(
        key: String,
        value: Map<*, *>,
    ): Text = Catalog.text("audit.value.change", "before" to word(key, value["before"]), "after" to word(key, value["after"]))

    /** The changed fields of an invoice, one line each: `lines[0].netAmount` is the first line's net amount. */
    private fun changes(value: Any?): List<Text> {
        val changes =
            when (value) {
                is Map<*, *> -> value.mapNotNull { (field, change) -> (change as? Map<*, *>)?.let { field.toString() to it } }
                is List<*> -> value.filterIsInstance<Map<*, *>>().mapNotNull { c -> (c["field"] as? String)?.let { it to c } }
                else -> emptyList()
            }
        return changes.map { (path, change) ->
            val line = LINE_FIELD.matchEntire(path)
            val name = line?.groupValues?.get(2) ?: path
            val words = change(name, change)
            if (line != null) {
                Catalog.text("audit.detail.lineChange", "line" to line.groupValues[1].toInt() + 1, "field" to field(name), "value" to words)
            } else {
                Catalog.text("audit.detail.change", "field" to field(name), "value" to words)
            }
        }
    }

    private fun field(name: String): Text = if (Catalog.has("field.$name")) Catalog.text("field.$name") else plain(name)

    private fun fieldOf(item: Any?): String? =
        when (item) {
            is String -> item
            is Map<*, *> -> item["field"] as? String
            else -> null
        }

    /** One value: amounts as money, codes by their catalog word, anything else as stored. */
    private fun word(
        key: String,
        value: Any?,
    ): Text {
        val words = WORDS[key]
        return when {
            value == null -> Catalog.text("audit.value.none")
            value is Boolean -> Catalog.text(if (value) "audit.value.yes" else "audit.value.no")
            key in HUF -> Catalog.text("audit.value.huf", "amount" to decimal(value))
            key in THOUSAND_HUF -> Catalog.text("audit.value.thousandHuf", "amount" to decimal(value))
            key == EXPIRES_AT -> plain(localTime(value.toString()))
            words != null && Catalog.has("$words$value") -> Catalog.text("$words$value")
            else -> plain(value)
        }
    }

    /** An amount in any currency, stored as `{amount, currency}`. */
    private fun money(value: Map<*, *>): Text =
        Catalog.text("audit.value.money", "amount" to decimal(checkNotNull(value["amount"])), "currency" to value["currency"])

    /** JSON gives back 4500.0 for 4500; the amount is shown without the stray decimals. */
    private fun decimal(value: Any): Any = value.toString().toBigDecimalOrNull()?.stripTrailingZeros() ?: value

    private fun plain(value: Any?): Text = Catalog.text("audit.value.plain", "value" to value)

    private fun refs(value: Any?): List<String> =
        when (value) {
            is String -> listOf(value)
            is List<*> -> value.filterIsInstance<String>()
            else -> emptyList()
        }

    private fun localTime(value: String): String =
        try {
            LocalDateTime
                .ofInstant(Instant.parse(value), clock.zone)
                .truncatedTo(ChronoUnit.MINUTES)
                .toString()
                .replace('T', ' ')
        } catch (_: DateTimeParseException) {
            // Not an instant: shown as it was stored.
            value
        }

    private fun isEmpty(value: Any?): Boolean =
        value == null || (value is String && value.isBlank()) || (value is Collection<*> && value.isEmpty()) ||
            (value is Map<*, *> && value.isEmpty())

    private fun details(stored: String): Map<String, Any?> =
        try {
            json.read<Map<String, Any?>>(stored)
        } catch (_: JacksonException) {
            // Details are always written as a JSON object; anything else has nothing to show in words.
            emptyMap()
        }

    private companion object {
        const val SUBJECT_KEY = "key"
        const val CHANGES = "changes"
        const val EXPIRES_AT = "expiresAt"

        /** A storno's original by number, kept next to `originalId`, which names it by number and partner. */
        const val ORIGINAL_NUMBER = "originalNumber"
        val KEYED_SUBJECTS = setOf("obligation")
        val BEFORE_AFTER = setOf("before", "after")
        val LINE_FIELD = Regex("lines\\[(\\d+)]\\.(\\w+)")

        /** Details naming another subject by its id, and that subject's type. */
        val REFERENCES =
            mapOf(
                "invoiceId" to "invoice",
                "originalId" to "invoice",
                "documentId" to "document",
                "receiptDocumentId" to "document",
                "bankTransactionId" to "bank_transaction",
                "bankTransactionIds" to "bank_transaction",
                "newFilingId" to "filing",
                "partnerId" to "partner",
                "fromPartnerId" to "partner",
                "toPartnerId" to "partner",
                "absorbedId" to "partner",
                "sourcePartnerId" to "partner",
                "assetId" to "asset",
            )

        /**
         * References whose subject the owner may delete, and the detail keeping its name: an invoice's history
         * still names an asset deleted since (the owner's decision of 2026-12-31: "Keep the asset's name").
         */
        val KEPT_NAMES = mapOf("assetId" to "assetName")

        /** Internal ids, keys and hashes the owner has no use for; a subject's key is already its label. */
        val HIDDEN = setOf(SUBJECT_KEY, "proposalId", "navTransactionId", "sha256", ORIGINAL_NUMBER)

        /** Lists of invoice field names, shown by the fields' names. */
        val FIELD_LISTS = setOf("skipped", "overriddenChecks")

        /** Amounts in forints, and the opening VAT carry-forward, kept in thousand forints. */
        val MONEY = setOf("cashAmount")
        val HUF = setOf("explainedNetHuf", "payableHuf", "amount", "amountHuf", "previous", "difference")
        val THOUSAND_HUF = setOf("openingVatCarryForward")

        /** Details holding a code, and the catalog prefix of the code's words (with its dot). */
        val WORDS =
            mapOf(
                "category" to "audit.value.category.",
                "assetKind" to "audit.value.assetKind.",
                "taxType" to "tax.",
                "payment" to "tax.",
                "vatTreatment" to "vatTreatment.",
                "via" to "audit.value.via.",
                "status" to "audit.value.importStatus.",
                "statusChange" to "audit.value.invoiceStatus.",
                "source" to "audit.value.source.",
                "confirmationPath" to "audit.value.confirmationPath.",
                "operation" to "audit.value.navOperation.",
                "reason" to "audit.value.reason.",
                "language" to "audit.value.language.",
                "direction" to "audit.value.direction.",
                "billingKind" to "audit.value.billingKind.",
                "eafaConnection" to "audit.value.eafaConnection.",
                "navEnvironment" to "audit.value.navEnvironment.",
                // A partner's decisions (core DecisionField), changed before → after.
                "VAT_TREATMENT_INBOUND" to "vatTreatment.",
                "VAT_TREATMENT_OUTBOUND" to "vatTreatment.",
                "SUPPLY_KIND" to "audit.value.supplyKind.",
                "BANK_CATEGORY" to "audit.value.category.",
                "REVENUE_IN_FULL" to "audit.value.flag.",
                "DUE_ON_ISSUE" to "audit.value.flag.",
            )
    }
}
