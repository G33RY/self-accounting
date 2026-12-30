package hu.gergoimre.selfaccounting.app.settings

import org.springframework.modulith.ApplicationModule

/** The settings module and what it may use (docs/spring-platform-adoption.md §2.1). */
@ApplicationModule(
    allowedDependencies = [
        "audit::api",
        "inbox::api",
        "platform",
    ],
)
class SettingsModule
