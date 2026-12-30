package hu.gergoimre.selfaccounting.app.filing.api

import hu.gergoimre.platform.core.error.ErrorType

/**
 * The filing module's errors. Each code is a catalog key of messages_*.properties: the problem's `detail` is
 * that entry in the request's language, and the frontend and Telegram match on the code.
 */
enum class FilingError(
    override val code: String,
    override val status: Int,
) : ErrorType {
    AMOUNT_NEGATIVE("error.amountNegative", 400),
    AMOUNT_REQUIRED("error.filing.amountRequired", 400),
    CAPITAL_ASSET_ANSWER_INVALID("error.filing.capitalAssetAnswerInvalid", 400),
    CAPITAL_ASSET_QUESTION_NOT_FOUND("error.filing.capitalAssetQuestionNotFound", 404),
    CHANGED_MEANWHILE("error.filing.changedMeanwhile", 409),
    CONFIRMATION_EXPIRED("error.filing.confirmationExpired", 409),
    GUIDE_BEFORE_APPROVAL("error.filing.guideBeforeApproval", 409),
    NAV_ALREADY_SUBMITTED("error.filing.nav.alreadySubmitted", 409),
    NAV_BAR_CODE_INVALID("error.filing.nav.barCodeInvalid", 400),
    NAV_CONFIRM_REQUIRED("error.filing.nav.confirmRequired", 400),
    NAV_CONFIRMATION_EXPIRED("error.filing.nav.confirmationExpired", 409),
    NAV_CORRECTION_UNSUPPORTED("error.filing.nav.correctionUnsupported", 409),
    NAV_NOTHING_TO_RECHECK("error.filing.nav.nothingToRecheck", 409),
    NAV_NOTHING_TO_SKIP("error.filing.nav.nothingToSkip", 409),
    NAV_NOT_APPROVED("error.filing.nav.notApproved", 409),
    NAV_NOT_OFFERED("error.filing.nav.notOffered", 409),
    NAV_NOT_READY("error.filing.nav.notReady", 409),
    NAV_NOT_SKIPPED("error.filing.nav.notSkipped", 409),
    NAV_SUBMISSION_OFF("error.filing.nav.off", 409),
    NAV_SUBMIT_REFUSED("error.filing.nav.submitRefused", 502),
    NOT_APPROVED("error.filing.notApproved", 409),
    NOT_AWAITING_APPROVAL("error.filing.notAwaitingApproval", 409),
    NOT_FOUND("error.filing.notFound", 404),
    NOT_PAYABLE("error.filing.notPayable", 409),
    NOT_SUBMITTED("error.filing.notSubmitted", 409),
    NO_RESULT("error.filing.noResult", 409),
    PROFILE_MISSING("error.profile.missing", 409),
    PROVISIONAL_CONFIRMATION_REQUIRED("error.filing.provisionalConfirmationRequired", 400),
    RECEIPT_NOT_PDF("error.filing.receiptNotPdf", 400),
    SHADOW_MISSING_FIGURES("error.shadow.missingFigures", 400),
    SHADOW_NEGATIVE("error.shadow.negative", 400),
    SHADOW_NOT_EXTERNAL("error.shadow.notExternal", 409),
    SHADOW_NOT_WHOLE("error.shadow.notWhole", 400),
    SHADOW_NO_FIGURES("error.shadow.noFigures", 404),
    SHADOW_SUBMISSION_REF_TOO_LONG("error.shadow.submissionRefTooLong", 400),
    SHADOW_TOO_LARGE("error.shadow.tooLarge", 400),
    SHADOW_UNKNOWN_FIGURE("error.shadow.unknownFigure", 400),
    SUBMISSION_REF_REQUIRED("error.filing.submissionRefRequired", 400),
    SUBMISSION_REF_TOO_LONG("error.filing.submissionRefTooLong", 400),
    VAT_FREQUENCY_UNKNOWN("error.filing.vatFrequencyUnknown", 409),
}
