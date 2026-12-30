package hu.gergoimre.selfaccounting.app.settings.events

import org.springframework.modulith.NamedInterface
import org.springframework.modulith.PackageInfo

/** The domain events other modules may listen to. Kotlin has no package-info class: this type carries the package's annotations. */
@PackageInfo
@NamedInterface("events")
class EventsPackage
