package hu.gergoimre.selfaccounting.app.operations

import org.springframework.modulith.ApplicationModule

/** The operations module and what it may use (docs/spring-platform-adoption.md §2.1). */
@ApplicationModule(
    allowedDependencies = [
        "fx::api",
        "nav::api",
        "platform",
        "telegram::api",
    ],
)
class OperationsModule
