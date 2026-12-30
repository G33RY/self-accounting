package hu.gergoimre.selfaccounting.app.signals

import org.springframework.modulith.ApplicationModule

/** The signals module and what it may use (docs/spring-platform-adoption.md §2.1). */
@ApplicationModule(
    allowedDependencies = [
        "bank::api",
        "bank::events",
        "calendar::api",
        "filing::api",
        "filing::events",
        "inbox::api",
        "inbox::events",
        "invoice::api",
        "invoice::events",
        "partner::events",
        "platform",
        "profile::api",
        "profile::events",
        "settings::events",
    ],
)
class SignalsModule
