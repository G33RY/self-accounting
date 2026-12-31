package hu.gergoimre.selfaccounting.app.filing

import org.springframework.modulith.ApplicationModule

/** The filing module and what it may use (docs/spring-platform-adoption.md §2.1). */
@ApplicationModule(
    allowedDependencies = [
        "asset::api",
        "audit::api",
        "bank::api",
        "bank::events",
        "document::api",
        "extraction::api",
        "fx::api",
        "inbox::api",
        "invoice::api",
        "invoice::events",
        "partner::api",
        "partner::events",
        "platform",
        "profile::api",
        "profile::events",
        "settings::api",
        "settings::events",
    ],
)
class FilingModule
