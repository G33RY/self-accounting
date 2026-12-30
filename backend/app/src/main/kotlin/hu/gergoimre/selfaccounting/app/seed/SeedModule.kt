package hu.gergoimre.selfaccounting.app.seed

import org.springframework.modulith.ApplicationModule

/** The seed module and what it may use (docs/spring-platform-adoption.md §2.1). */
@ApplicationModule(
    allowedDependencies = [
        "audit::api",
        "partner::api",
        "platform",
    ],
)
class SeedModule
