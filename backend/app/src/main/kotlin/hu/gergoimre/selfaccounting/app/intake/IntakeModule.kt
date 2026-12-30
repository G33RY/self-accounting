package hu.gergoimre.selfaccounting.app.intake

import org.springframework.modulith.ApplicationModule

/** The intake module and what it may use (docs/spring-platform-adoption.md §2.1). */
@ApplicationModule(
    allowedDependencies = [
        "audit::api",
        "document::api",
        "inbox::api",
        "platform",
    ],
)
class IntakeModule
