package hu.gergoimre.selfaccounting.app.document

import org.springframework.modulith.ApplicationModule

/** The document module and what it may use (docs/spring-platform-adoption.md §2.1). */
@ApplicationModule(
    allowedDependencies = [
        "audit::api",
        "inbox::api",
        "platform",
    ],
)
class DocumentModule
