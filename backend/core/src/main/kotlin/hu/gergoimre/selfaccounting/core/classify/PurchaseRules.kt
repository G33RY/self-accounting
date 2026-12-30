package hu.gergoimre.selfaccounting.core.classify

import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.classify.ItemContext.Companion.DOMESTIC_REVERSE_CHARGE
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import java.math.BigDecimal

/** The [VatTreatment] of an item of an INBOUND invoice (a purchase). */
internal class PurchaseRules(
    private val own: OwnIdentity,
) {
    fun classify(c: ItemContext): ClassifiedItem {
        val item = c.item
        if (item.domesticReverseCharge) return c.unsupported(DOMESTIC_REVERSE_CHARGE)
        val country =
            c.country ?: return c.undecided(
                Template(
                    "issue.PARTNER_COUNTRY_UNKNOWN.supplier",
                    "Invoice {invoice} item {item} ({partner}): the supplier's country is unknown",
                ),
                suggestion = null,
            )
        val foreignCase = item.vatExemptionCase ?: item.vatOutOfScopeCase?.takeIf { it !in setOf("EUFAD37", "HO") }
        return when {
            country == "HU" -> {
                domesticPurchase(c)
            }

            c.invoice.foreignVatCharged -> {
                foreignVatCharged(
                    c,
                    if (EuMemberStates.isMember(country)) VatTreatment.EU_SERVICE_PURCHASE else VatTreatment.NON_EU_SERVICE_PURCHASE,
                )
            }

            c.hasVat -> {
                c.undecided(
                    Template(
                        "issue.FOREIGN_SUPPLIER_CHARGED_HU_VAT",
                        "Invoice {invoice} item {item} ({partner}): a supplier from {country} charged {vat#money:currency} VAT " +
                            "that is not marked as foreign VAT (e.g. Hungarian VAT via OSS because our tax number was not given): " +
                            "decide whether to self-assess (VAT Act § 140 a)) or ask for a corrected invoice",
                    ),
                    suggestion = null,
                    "country" to country,
                    "vat" to item.vatAmount,
                    "currency" to c.invoice.currency,
                )
            }

            foreignCase != null -> {
                c.unsupported(
                    Template(
                        "issue.FOREIGN_VAT_CASE_UNSUPPORTED",
                        "Invoice {invoice} item {item} ({partner}): foreign supplier invoice coded {case}",
                    ),
                    "case" to foreignCase,
                )
            }

            EuMemberStates.isMember(country) -> {
                euPurchase(c, country)
            }

            else -> {
                nonEuPurchase(c, country)
            }
        }
    }

    private fun domesticPurchase(c: ItemContext): ClassifiedItem {
        val item = c.item
        val exemption = item.vatExemptionCase?.uppercase()
        val outOfScope = item.vatOutOfScopeCase?.uppercase()
        return when {
            exemption == "AAM" || exemption == "TAM" -> {
                exemptPurchase(c, exemption)
            }

            exemption != null -> {
                c.unsupported(
                    Template(
                        "issue.VAT_EXEMPTION_UNSUPPORTED.purchase",
                        "Invoice {invoice} item {item} ({partner}) has VAT exemption case {exemption} on a domestic purchase",
                    ),
                    "exemption" to exemption,
                )
            }

            outOfScope == "ATK" && !c.hasVat -> {
                c.decided(
                    VatTreatment.NO_VAT_PURCHASE,
                    Template("invoice.basis.outOfScope", "outside the scope of the VAT Act (NAV vatOutOfScope ATK): no VAT").text(),
                )
            }

            outOfScope != null -> {
                c.unsupported(
                    Template(
                        "issue.VAT_OUT_OF_SCOPE_UNSUPPORTED.purchase",
                        "Invoice {invoice} item {item} ({partner}) has out-of-scope case {case} from a Hungarian supplier",
                    ),
                    "case" to outOfScope,
                )
            }

            item.vatPercentage != null && item.vatPercentage.signum() > 0 -> {
                ratedPurchase(c, item.vatPercentage)
            }

            c.hasVat -> {
                c.unsupported(
                    Template(
                        "issue.VAT_RATE_MISSING.purchase",
                        "Invoice {invoice} item {item} ({partner}) shows {vat#money:currency} VAT " +
                            "without a rate: complete the invoice data",
                    ),
                    "vat" to item.vatAmount,
                    "currency" to c.invoice.currency,
                )
            }

            else -> {
                c.undecided(
                    Template(
                        "issue.VAT_CASE_MISSING",
                        "Invoice {invoice} item {item} ({partner}): a Hungarian supplier's invoice with no VAT and no exemption case " +
                            "(supplier with the small business VAT exemption?)",
                    ),
                    suggestion = VatTreatment.NO_VAT_PURCHASE,
                )
            }
        }
    }

    /** A purchase coded AAM (alanyi adómentes supplier) or TAM (tárgyi adómentes supply). */
    private fun exemptPurchase(
        c: ItemContext,
        exemption: String,
    ): ClassifiedItem =
        if (c.hasVat) {
            c.unsupported(
                Template(
                    "issue.VAT_ON_EXEMPT_INVOICE",
                    "Invoice {invoice} item {item} ({partner}) is coded {exemption} but shows " +
                        "{vat#money:currency} VAT: the invoice is wrong",
                ),
                "exemption" to exemption,
                "vat" to c.item.vatAmount,
                "currency" to c.invoice.currency,
            )
        } else {
            c.decided(
                VatTreatment.NO_VAT_PURCHASE,
                if (exemption == "AAM") {
                    Template(
                        "invoice.basis.exemptSupplier",
                        "supplier with the small business VAT exemption: no VAT on the invoice, nothing to deduct " +
                            "(VAT Act, Chapter XIII, § 127 (4))",
                    ).text()
                } else {
                    Template(
                        "invoice.basis.exemptSupply",
                        "exempt supply (tárgyi adómentes): no VAT to deduct (VAT Act §§ 85–86, § 127 (4))",
                    ).text()
                },
            )
        }

    /** A Hungarian supplier charging VAT at a positive [rate]. */
    private fun ratedPurchase(
        c: ItemContext,
        rate: BigDecimal,
    ): ClassifiedItem {
        c.unknownRate(rate)?.let { return it }
        val issues = mutableListOf<Issue>()
        c.vatAmountCheck()?.let(issues::add)
        if (!own.huTaxNumberOn(c.invoice)) {
            issues +=
                Template(
                    "issue.OWN_TAX_NUMBER_MISSING",
                    "Invoice {invoice} item {item} ({partner}): our tax number is not on the invoice, " +
                        "so its VAT cannot be deducted (VAT Act § 127 (1) a)); " +
                        "ask for a corrected invoice or confirm the data",
                ).issue(blocking = true, c.label)
        }
        val basis =
            Template(
                "invoice.basis.domesticPurchase",
                "Hungarian supplier charging {rate} VAT: deductible (VAT Act §§ 119–120), rows 64–66",
            ).text("rate" to rate)
        return ClassifiedItem(c.item.id, VatTreatment.DOMESTIC_PURCHASE, basis, false, null, issues)
    }

    private fun euPurchase(
        c: ItemContext,
        country: String,
    ): ClassifiedItem =
        when (c.kind) {
            SupplyKind.GOODS -> {
                euGoods(c, country)
            }

            SupplyKind.UNKNOWN -> {
                c.undecided(
                    Template(
                        "issue.SUPPLY_KIND_UNKNOWN.euPurchase",
                        "Invoice {invoice} item {item} ({partner}): goods or service? " +
                            "An EU service is reverse charged, EU goods are an intra-Community acquisition",
                    ),
                    VatTreatment.EU_SERVICE_PURCHASE,
                )
            }

            SupplyKind.SERVICE -> {
                if (own.communityVatNumberOn(c.invoice)) {
                    val issues =
                        listOfNotNull(
                            c.missingPartnerVatNumber(
                                Template(
                                    "issue.PARTNER_EU_VAT_NUMBER_MISSING.purchase",
                                    "Invoice {invoice} item {item} ({partner}): the partner's EU VAT number is missing; " +
                                        "the A60 sheet 04 needs it (NAV 24, p. 19)",
                                ),
                            ),
                        )
                    val basis =
                        Template(
                            "invoice.basis.euServicePurchase",
                            "service from a supplier in {country}, invoiced to our EU VAT number without VAT: " +
                                "we self-assess (VAT Act § 37 (1), § 140 a)), rows 18 + 67, A60 sheet 04",
                        ).text("country" to country)
                    ClassifiedItem(c.item.id, VatTreatment.EU_SERVICE_PURCHASE, basis, false, null, issues)
                } else {
                    c.undecided(
                        Template(
                            "issue.OWN_EU_VAT_NUMBER_NOT_ON_INVOICE",
                            "Invoice {invoice} item {item} ({partner}): EU service without VAT, " +
                                "but our EU VAT number is not on the invoice. The reverse charge is still ours " +
                                "(VAT Act § 140 a)); deduction needs an invoice in our name (§ 127 (1) bb)): " +
                                "ask the supplier for a corrected invoice or confirm",
                        ),
                        VatTreatment.EU_SERVICE_PURCHASE,
                    )
                }
            }
        }

    /**
     * Goods from a supplier in another member state, without VAT: an intra-Community acquisition we
     * self-assess (Áfa tv. 19. § a)), deductible with an invoice in our name (127. § (1) ba)). The rate is
     * the one of the goods in Hungary, which the owner gives on the line; [VatLines] blocks without it.
     */
    private fun euGoods(
        c: ItemContext,
        country: String,
    ): ClassifiedItem {
        if (c.item.advance) {
            return c.unsupported(
                Template(
                    "issue.EU_GOODS_ADVANCE",
                    "Invoice {invoice} item {item} ({partner}) is an advance for goods from another member state, " +
                        "which this app does not file",
                ),
            )
        }
        if (!own.communityVatNumberOn(c.invoice)) {
            return c.undecided(
                Template(
                    "issue.OWN_EU_VAT_NUMBER_NOT_ON_INVOICE.goods",
                    "Invoice {invoice} item {item} ({partner}): EU goods without VAT, but our EU VAT number is not on the invoice. " +
                        "Deduction needs an invoice in our name (VAT Act § 127 (1) ba)): " +
                        "ask the supplier for a corrected invoice or confirm",
                ),
                VatTreatment.EU_GOODS_PURCHASE,
            )
        }
        val issues =
            listOfNotNull(
                c.missingPartnerVatNumber(
                    Template(
                        "issue.PARTNER_EU_VAT_NUMBER_MISSING.goods",
                        "Invoice {invoice} item {item} ({partner}): the supplier's EU VAT number is missing; the A60 sheet 02 needs it",
                    ),
                ),
            )
        val basis =
            Template(
                "invoice.basis.euGoodsPurchase",
                "goods from a supplier in {country}, invoiced to our EU VAT number without VAT: an intra-Community acquisition " +
                    "we self-assess at the Hungarian rate of the goods (VAT Act § 19 a), § 63 (1)), rows 12–14 + 69, A60 sheet 02",
            ).text("country" to country)
        return ClassifiedItem(c.item.id, VatTreatment.EU_GOODS_PURCHASE, basis, false, null, issues)
    }

    /**
     * Goods from outside the EU: for an importer without a customs self-assessment permit (Áfa tv. 156. §)
     * the customs authority sets the import VAT in its decision (155. §), and that decision, not the
     * seller's invoice, carries the deduction (120. § c), 127. § (1) c)). The invoice itself has no row.
     */
    private fun importedGoods(
        c: ItemContext,
        country: String,
    ): ClassifiedItem {
        val reminder =
            Template(
                "issue.IMPORT_CUSTOMS_DECISION_NEEDED",
                "Invoice {invoice} item {item} ({partner}): goods imported from {country}. To deduct the import VAT, add the customs " +
                    "decision that set it and mark its VAT line as import VAT (row 70)",
            ).issue(blocking = false, c.label + ("country" to country))
        val basis =
            Template(
                "invoice.basis.importedGoods",
                "goods from a supplier in {country} (outside the EU): no VAT on this invoice; the customs authority sets the import VAT " +
                    "in its decision (VAT Act § 155), which is deducted in row 70 (§ 120 c), § 127 (1) c))",
            ).text("country" to country)
        return ClassifiedItem(c.item.id, VatTreatment.NO_VAT_PURCHASE, basis, false, null, listOf(reminder))
    }

    private fun nonEuPurchase(
        c: ItemContext,
        country: String,
    ): ClassifiedItem =
        when (c.kind) {
            SupplyKind.GOODS -> {
                importedGoods(c, country)
            }

            SupplyKind.UNKNOWN -> {
                c.undecided(
                    Template(
                        "issue.SUPPLY_KIND_UNKNOWN.nonEuPurchase",
                        "Invoice {invoice} item {item} ({partner}): goods or service? " +
                            "A third-country service is reverse charged, imported goods are taxed through the customs decision",
                    ),
                    VatTreatment.NON_EU_SERVICE_PURCHASE,
                )
            }

            SupplyKind.SERVICE -> {
                c.decided(
                    VatTreatment.NON_EU_SERVICE_PURCHASE,
                    Template(
                        "invoice.basis.nonEuServicePurchase",
                        "service from a supplier in {country} (outside the EU), general B2B place of supply: " +
                            "we self-assess (VAT Act § 37 (1), § 140 a)), rows 27 + 67, no A60",
                    ).text("country" to country),
                )
            }
        }

    /**
     * The supplier charged its own VAT, usually because our EU VAT number was not given. That VAT is
     * never deductible here; whether Hungarian self-assessment is still due is not settled in the
     * research (aztajournal says yes), so the owner decides once per supplier.
     */
    private fun foreignVatCharged(
        c: ItemContext,
        selfAssessed: VatTreatment,
    ): ClassifiedItem {
        c.ownerAnswer()?.let { return it }
        val template =
            if (selfAssessed == VatTreatment.EU_SERVICE_PURCHASE) {
                Template(
                    "issue.FOREIGN_VAT_CHARGED.eu",
                    "Invoice {invoice} item {item} ({partner}): the supplier charged its own VAT ({vat#money:currency}), " +
                        "not deductible in Hungary. Probably a wrong invoice (our EU VAT number missing): " +
                        "ask for a corrected invoice. Per aztajournal the 27% self-assessment " +
                        "(rows 18 + 67) may still be due; decide for this supplier",
                )
            } else {
                Template(
                    "issue.FOREIGN_VAT_CHARGED.nonEu",
                    "Invoice {invoice} item {item} ({partner}): the supplier charged its own VAT ({vat#money:currency}), " +
                        "not deductible in Hungary. Probably a wrong invoice (our EU VAT number missing): " +
                        "ask for a corrected invoice. Per aztajournal the 27% self-assessment " +
                        "(rows 27 + 67) may still be due; decide for this supplier",
                )
            }
        val issue = template.issue(blocking = true, c.label + listOf("vat" to c.item.vatAmount, "currency" to c.invoice.currency))
        return ClassifiedItem(c.item.id, VatTreatment.NO_VAT_PURCHASE, issue.asText(), true, selfAssessed, listOf(issue))
    }
}
