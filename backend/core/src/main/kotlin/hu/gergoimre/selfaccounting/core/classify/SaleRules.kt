package hu.gergoimre.selfaccounting.core.classify

import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.classify.ItemContext.Companion.DOMESTIC_REVERSE_CHARGE
import hu.gergoimre.selfaccounting.core.classify.ItemContext.Companion.VAT_RATE_UNSUPPORTED
import hu.gergoimre.selfaccounting.core.vat.VatTreatment

/** The [VatTreatment] of an item of an OUTBOUND invoice (a sale). */
internal object SaleRules {
    fun classify(c: ItemContext): ClassifiedItem {
        val item = c.item
        if (item.domesticReverseCharge) return c.unsupported(DOMESTIC_REVERSE_CHARGE)
        val status = c.invoice.customerVatStatus
        val country = c.country
        customerDataConflict(c, status, country)?.let { return it }
        val domestic = status == CustomerVatStatus.DOMESTIC || (status != CustomerVatStatus.OTHER && country == "HU")
        return when {
            domestic || (status == CustomerVatStatus.PRIVATE_PERSON && country == null) -> {
                domesticSale(c)
            }

            country == null -> {
                c.undecided(
                    Template(
                        "issue.PARTNER_COUNTRY_UNKNOWN.customer",
                        "Invoice {invoice} item {item} ({partner}): the customer's country is unknown",
                    ),
                    suggestion = null,
                )
            }

            else -> {
                foreignSale(c, country)
            }
        }
    }

    /** A NAV customer status that contradicts a foreign country; null when they agree. */
    private fun customerDataConflict(
        c: ItemContext,
        status: CustomerVatStatus?,
        country: String?,
    ): ClassifiedItem? {
        if (country == null || country == "HU") return null
        return when (status) {
            CustomerVatStatus.DOMESTIC -> {
                c.undecided(
                    Template(
                        "issue.CUSTOMER_DATA_CONFLICT",
                        "Invoice {invoice} item {item} ({partner}): customer is DOMESTIC in NAV but the country is {country}",
                    ),
                    suggestion = null,
                    "country" to country,
                )
            }

            CustomerVatStatus.PRIVATE_PERSON -> {
                c.unsupported(
                    Template(
                        "issue.FOREIGN_B2C_SALE",
                        "Invoice {invoice} item {item} ({partner}) is a sale to a private person in {country} " +
                            "(VAT Act § 37 (2), OSS): not supported",
                    ),
                    "country" to country,
                )
            }

            else -> {
                null
            }
        }
    }

    private fun foreignSale(
        c: ItemContext,
        country: String,
    ): ClassifiedItem {
        val item = c.item
        return when {
            c.kind == SupplyKind.GOODS -> {
                c.unsupported(
                    Template(
                        "issue.FOREIGN_GOODS_SALE",
                        "Invoice {invoice} item {item} ({partner}) sells goods to {country} (intra-EU supply or export): not supported",
                    ),
                    "country" to country,
                )
            }

            c.kind == SupplyKind.UNKNOWN -> {
                c.undecided(
                    Template(
                        "issue.SUPPLY_KIND_UNKNOWN.sale",
                        "Invoice {invoice} item {item} ({partner}): goods or service sold to {country}?",
                    ),
                    if (EuMemberStates.isMember(country)) VatTreatment.EU_B2B_SERVICE_SALE else VatTreatment.NON_EU_SERVICE_SALE,
                    "country" to country,
                )
            }

            c.hasVat || (item.vatPercentage?.signum() ?: 0) > 0 -> {
                c.undecided(
                    Template(
                        "issue.HU_VAT_ON_FOREIGN_SALE",
                        "Invoice {invoice} item {item} ({partner}): Hungarian VAT charged on a service to a business in {country}, " +
                            "whose place of supply is abroad (VAT Act § 37 (1)): check the invoice",
                    ),
                    suggestion = null,
                    "country" to country,
                )
            }

            item.vatExemptionCase != null -> {
                c.unsupported(
                    Template(
                        "issue.VAT_EXEMPTION_UNSUPPORTED.foreignSale",
                        "Invoice {invoice} item {item} ({partner}) has VAT exemption case {exemption} on a foreign sale",
                    ),
                    "exemption" to item.vatExemptionCase,
                )
            }

            EuMemberStates.isMember(country) -> {
                euSale(c, country)
            }

            else -> {
                nonEuSale(c, country)
            }
        }
    }

    private fun domesticSale(c: ItemContext): ClassifiedItem {
        val item = c.item
        val exemption = item.vatExemptionCase?.uppercase()
        val unsupportedCase = exemption ?: item.vatOutOfScopeCase
        return when {
            exemption == "AAM" && !c.hasVat -> {
                c.decided(
                    VatTreatment.DOMESTIC_SALE,
                    Template(
                        "invoice.basis.exemptSale",
                        "domestic sale under the small business VAT exemption (VAT Act, Chapter XIII): no VAT, no return row",
                    ).text(),
                )
            }

            unsupportedCase != null -> {
                c.unsupported(
                    Template("issue.VAT_CASE_UNSUPPORTED", "Invoice {invoice} item {item} ({partner}): domestic sale coded {case}"),
                    "case" to unsupportedCase,
                )
            }

            item.vatPercentage == null -> {
                c.unsupported(
                    Template(
                        "issue.VAT_RATE_MISSING.sale",
                        "Invoice {invoice} item {item} ({partner}): domestic sale without a VAT rate: complete the invoice data",
                    ),
                )
            }

            !HungarianVatRates.isKnown(item.vatPercentage) -> {
                c.unsupported(VAT_RATE_UNSUPPORTED, "rate" to item.vatPercentage)
            }

            else -> {
                ClassifiedItem(
                    item.id,
                    VatTreatment.DOMESTIC_SALE,
                    Template("invoice.basis.domesticSale", "domestic sale with {rate} Hungarian VAT (rows 05–07)")
                        .text("rate" to item.vatPercentage),
                    false,
                    null,
                    listOfNotNull(c.vatAmountCheck()),
                )
            }
        }
    }

    private fun euSale(
        c: ItemContext,
        country: String,
    ): ClassifiedItem {
        val outOfScope = c.item.vatOutOfScopeCase?.uppercase()
        if (outOfScope != null && outOfScope != "EUFAD37") {
            return c.unsupported(
                Template(
                    "issue.VAT_OUT_OF_SCOPE_UNSUPPORTED.euSale",
                    "Invoice {invoice} item {item} ({partner}): EU sale coded {case} " +
                        "(not a § 37 (1) reverse-charge service; row 93 is not supported)",
                ),
                "case" to outOfScope,
            )
        }
        val vatNumber =
            c.missingPartnerVatNumber(
                Template(
                    "issue.PARTNER_EU_VAT_NUMBER_MISSING.sale",
                    "Invoice {invoice} item {item} ({partner}): the partner's EU VAT number is missing; " +
                        "a § 37 (1) B2B sale needs the customer's VAT number (VAT Act § 169 d)) and the A60 sheet 03 lists it",
                ),
            )
        if (c.invoice.customerVatStatus == null && vatNumber != null) {
            return c.undecided(
                Template(
                    "issue.CUSTOMER_STATUS_UNKNOWN.eu",
                    "Invoice {invoice} item {item} ({partner}): is the customer in {country} a business? " +
                        "No VAT number on the invoice",
                ),
                VatTreatment.EU_B2B_SERVICE_SALE,
                "country" to country,
            )
        }
        return ClassifiedItem(
            c.item.id,
            VatTreatment.EU_B2B_SERVICE_SALE,
            Template(
                "invoice.basis.euServiceSale",
                "service to a business in {country}: place of supply is the customer's (VAT Act § 37 (1)), " +
                    "reverse charge, rows 91 + 92, A60 sheet 03",
            ).text("country" to country),
            false,
            null,
            listOfNotNull(vatNumber),
        )
    }

    private fun nonEuSale(
        c: ItemContext,
        country: String,
    ): ClassifiedItem {
        val outOfScope = c.item.vatOutOfScopeCase?.uppercase()
        if (outOfScope != null && outOfScope != "HO") {
            return c.unsupported(
                Template(
                    "issue.VAT_OUT_OF_SCOPE_UNSUPPORTED.nonEuSale",
                    "Invoice {invoice} item {item} ({partner}): sale to {country} coded {case}",
                ),
                "country" to country,
                "case" to outOfScope,
            )
        }
        if (c.invoice.customerVatStatus == null) {
            return c.undecided(
                Template(
                    "issue.CUSTOMER_STATUS_UNKNOWN.nonEu",
                    "Invoice {invoice} item {item} ({partner}): is the customer in {country} a business? " +
                        "§ 37 (1) applies only to a taxable customer; keep the evidence",
                ),
                VatTreatment.NON_EU_SERVICE_SALE,
                "country" to country,
            )
        }
        return c.decided(
            VatTreatment.NON_EU_SERVICE_SALE,
            Template(
                "invoice.basis.nonEuServiceSale",
                "service to a business in {country} (outside the EU): place of supply abroad (VAT Act § 37 (1)), row 91 only",
            ).text("country" to country),
        )
    }
}
