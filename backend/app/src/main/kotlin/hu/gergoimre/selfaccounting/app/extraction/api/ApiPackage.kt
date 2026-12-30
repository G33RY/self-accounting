package hu.gergoimre.selfaccounting.app.extraction.api

import org.springframework.modulith.NamedInterface
import org.springframework.modulith.PackageInfo

/** What other modules may call and the types they pass. Kotlin has no package-info class: this type carries the package's annotations. */
@PackageInfo
@NamedInterface("api")
class ApiPackage
