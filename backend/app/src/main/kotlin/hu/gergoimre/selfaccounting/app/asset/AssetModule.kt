package hu.gergoimre.selfaccounting.app.asset

import org.springframework.modulith.ApplicationModule

/**
 * The VAT asset register (tárgyi eszköz, Áfa tv. 259. § 21.) and what it may use (docs/spring-platform-adoption.md
 * §2.1). It sits below invoice and filing: the invoice lines an asset is made of and the VAT they deducted come
 * through the ports in its api, which those modules implement.
 */
@ApplicationModule(
    allowedDependencies = [
        "audit::api",
        "platform",
    ],
)
class AssetModule
