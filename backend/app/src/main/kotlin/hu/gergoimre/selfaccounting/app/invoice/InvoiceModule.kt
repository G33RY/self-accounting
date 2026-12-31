package hu.gergoimre.selfaccounting.app.invoice

import org.springframework.modulith.ApplicationModule

/** The invoice module and what it may use (docs/spring-platform-adoption.md §2.1). */
@ApplicationModule(
    allowedDependencies = [
        "asset::api",
        "audit::api",
        "document::api",
        "fx::api",
        "fx::events",
        "inbox::api",
        "inbox::events",
        "partner::api",
        "partner::events",
        "platform",
        "settings::api",
        "settings::events",
    ],
)
class InvoiceModule
