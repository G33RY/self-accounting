package hu.gergoimre.selfaccounting.app.fx

import org.springframework.modulith.ApplicationModule

/** The fx module and what it may use (docs/spring-platform-adoption.md §2.1). */
@ApplicationModule(
    allowedDependencies = [
        "platform",
    ],
)
class FxModule
