package hu.gergoimre.selfaccounting.app.dashboard

import org.springframework.modulith.ApplicationModule

/** The dashboard module and what it may use (docs/spring-platform-adoption.md §2.1). */
@ApplicationModule(
    allowedDependencies = [
        "bank::api",
        "calendar::api",
        "filing::api",
        "inbox::api",
        "invoice::api",
        "platform",
        "profile::api",
    ],
)
class DashboardModule
