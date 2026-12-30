package hu.gergoimre.selfaccounting.app.extraction

import org.springframework.modulith.ApplicationModule

/** The extraction module and what it may use (docs/spring-platform-adoption.md §2.1). */
@ApplicationModule(
    allowedDependencies = [
        "audit::api",
        "document::api",
        "inbox::api",
        "inbox::events",
        "invoice::api",
        "platform",
    ],
)
class ExtractionModule
