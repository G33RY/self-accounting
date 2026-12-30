package hu.gergoimre.selfaccounting.app.calendar

import org.springframework.modulith.ApplicationModule

/** The calendar module and what it may use (docs/spring-platform-adoption.md §2.1). */
@ApplicationModule(
    allowedDependencies = [
        "audit::api",
        "bank::api",
        "filing::api",
        "inbox::api",
        "platform",
        "settings::api",
    ],
)
class CalendarModule
