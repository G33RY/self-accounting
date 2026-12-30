package hu.gergoimre.selfaccounting.app.inbox

import org.springframework.modulith.ApplicationModule

/** The inbox module and what it may use (docs/spring-platform-adoption.md §2.1). */
@ApplicationModule(
    allowedDependencies = [
        "audit::api",
        "platform",
    ],
)
class InboxModule
