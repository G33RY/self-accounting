package hu.gergoimre.selfaccounting.app.audit.api

import hu.gergoimre.selfaccounting.core.Text

/**
 * Names the subjects of the audit log for the owner (an invoice by its number and partner, a bank
 * row by its date and amount), so the log never shows an id. The module that owns a subject type
 * implements it; the audit module asks once per page and type.
 */
interface AuditSubjects {
    /** The `subject_type` values this module names, as the module records them. */
    val types: Set<String>

    /**
     * The subjects among [refs] of [type] that still exist. A ref is the subject's id, or for a
     * subject without a row of its own (an obligation) the key the entry's details hold.
     */
    fun subjects(
        type: String,
        refs: Set<String>,
    ): Map<String, AuditSubject>
}

/**
 * A subject as the owner knows it: [label], and words for detail values only its module can read
 * (a question's answer by the option the owner chose), by detail key and then stored value.
 */
data class AuditSubject(
    val label: Text,
    val values: Map<String, Map<String, Text>> = emptyMap(),
)
