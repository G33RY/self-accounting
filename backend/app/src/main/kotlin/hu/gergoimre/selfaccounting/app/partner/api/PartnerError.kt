package hu.gergoimre.selfaccounting.app.partner.api

import hu.gergoimre.platform.core.error.ErrorType

/**
 * The partner module's errors. Each code is a catalog key of messages_*.properties: the problem's `detail` is
 * that entry in the request's language, and the frontend matches on the code.
 */
enum class PartnerError(
    override val code: String,
    override val status: Int,
) : ErrorType {
    NOT_FOUND("error.partner.notFound", 404),
    MERGED("error.partner.merged", 409),
    NAME_REQUIRED("error.partner.nameRequired", 400),
    IDENTIFIER_INVALID("error.partner.identifierInvalid", 400),
    IDENTIFIER_TAKEN("error.partner.identifierTaken", 409),
    IDENTIFIER_NOT_FOUND("error.partner.identifierNotFound", 404),
    LAST_NAME("error.partner.lastName", 409),
    LOOKUP_NOT_GIVEN_UP("error.partner.lookupNotGivenUp", 409),
    DECISION_INVALID("error.partner.decisionInvalid", 400),
    TREATMENT_DIRECTION("error.partner.treatmentDirection", 400),
    MERGE_SELF("error.partner.mergeSelf", 400),
    MERGE_CONFLICT("error.partner.mergeConflict", 409),
    SPLIT_EMPTY("error.partner.splitEmpty", 400),
    RANGE_TOO_LONG("error.partner.rangeTooLong", 400),
    RANGE_INVALID("error.partner.rangeInvalid", 400),
}
