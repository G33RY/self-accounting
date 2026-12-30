package hu.gergoimre.selfaccounting.app.audit

import org.springframework.modulith.ApplicationModule

/** The audit module and what it may use (docs/spring-platform-adoption.md §2.1). */
@ApplicationModule(
    allowedDependencies = [
        "platform",
    ],
)
class AuditModule
