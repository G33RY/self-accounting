package hu.gergoimre.selfaccounting.app.reconcile

import org.springframework.modulith.ApplicationModule

/** The reconcile module and what it may use (docs/spring-platform-adoption.md §2.1). */
@ApplicationModule(
    allowedDependencies = [
        "bank::api",
        "filing::api",
        "inbox::api",
        "invoice::api",
        "partner::api",
        "platform",
        "profile::api",
    ],
)
class ReconcileModule
