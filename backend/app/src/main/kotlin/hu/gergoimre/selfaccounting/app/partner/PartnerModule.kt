package hu.gergoimre.selfaccounting.app.partner

import org.springframework.modulith.ApplicationModule

/** The partner module and what it may use (docs/spring-platform-adoption.md §2.1). It sits below invoice and bank. */
@ApplicationModule(
    allowedDependencies = [
        "audit::api",
        "inbox::api",
        "inbox::events",
        "platform",
    ],
)
class PartnerModule
