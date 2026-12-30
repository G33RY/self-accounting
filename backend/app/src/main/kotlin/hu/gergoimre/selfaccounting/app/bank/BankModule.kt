package hu.gergoimre.selfaccounting.app.bank

import org.springframework.modulith.ApplicationModule

/** The bank module and what it may use (docs/spring-platform-adoption.md §2.1). */
@ApplicationModule(
    allowedDependencies = [
        "audit::api",
        "document::api",
        "fx::api",
        "inbox::api",
        "inbox::events",
        "invoice::api",
        "invoice::events",
        "partner::api",
        "partner::events",
        "platform",
    ],
)
class BankModule
