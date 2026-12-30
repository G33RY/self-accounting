package hu.gergoimre.selfaccounting.app.reference

import org.springframework.modulith.ApplicationModule

/**
 * The reference module and what it may use (docs/spring-platform-adoption.md §2.1): the fixed lists
 * the forms choose from (currencies, countries, VAT rates and treatments, exchange-rate sources, cost
 * ratios, TEÁOR classes, settlements). It owns no table; it reads the rules from core, the invoice
 * module's checked lists and its own bundled classification files.
 */
@ApplicationModule(
    allowedDependencies = [
        "invoice::api",
        "platform",
    ],
)
class ReferenceModule
