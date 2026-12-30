package hu.gergoimre.selfaccounting.app.platform

import org.springframework.modulith.ApplicationModule

/**
 * The shared module (docs/spring-platform-adoption.md §2.1): ids, JSON, texts, configuration,
 * security, the web shell, jobs and event delivery. Open: every module may use any of it, and it
 * uses no module.
 */
@ApplicationModule(type = ApplicationModule.Type.OPEN, allowedDependencies = [])
class PlatformModule
