package hu.gergoimre.selfaccounting.app.telegram

import org.springframework.modulith.ApplicationModule

/** The telegram module and what it may use (docs/spring-platform-adoption.md §2.1). */
@ApplicationModule(
    allowedDependencies = [
        "filing::api",
        "inbox::api",
        "invoice::api",
        "platform",
    ],
)
class TelegramModule
