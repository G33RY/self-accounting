package hu.gergoimre.selfaccounting.app.nav

import org.springframework.modulith.ApplicationModule

/** The nav module and what it may use (docs/spring-platform-adoption.md §2.1). */
@ApplicationModule(
    allowedDependencies = [
        "inbox::api",
        "invoice::api",
        "partner::api",
        "platform",
        "profile::api",
    ],
)
class NavModule
