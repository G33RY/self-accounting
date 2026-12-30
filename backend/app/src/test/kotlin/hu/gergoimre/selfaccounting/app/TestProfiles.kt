package hu.gergoimre.selfaccounting.app

/** A second-job, standard-VAT, monthly-filing átalány sole trader from 2026-06-01, as the API takes it. */
object TestProfiles {
    fun json(
        start: String = "2026-06-01",
        insurance: String = """[{"range":{"start":"$start","end":null},"value":"SECONDARY_JOB"}]""",
        vatStatus: String = """[{"range":{"start":"$start","end":null},"value":"STANDARD"}]""",
        reason: String = "Kezdő profil",
    ) = """
        {"reason":"$reason","profile":{"businessStart":"$start","businessEnd":null,
        "insurance":$insurance,
        "vatStatus":$vatStatus,
        "vatFrequency":[{"range":{"start":"$start","end":null},"value":"MONTHLY"}],
        "incomeTaxRegime":[{"range":{"start":"$start","end":null},"value":"ATALANY"}],
        "activities":[{"range":{"start":"$start","end":null},"value":[{"teaor":"6201","costRatio":0.45,"needsSecondaryQualification":true}]}],
        "localBusinessTax":[{"range":{"start":"$start","end":null},"value":{"name":"Budapest","kshCode":"13578","hipaRate":0.02}}],
        "hasEuVatNumber":[{"range":{"start":"$start","end":null},"value":true}]}}
        """.trimIndent()
}
