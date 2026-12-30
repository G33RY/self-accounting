package hu.gergoimre.selfaccounting.app.settings.web

import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.app.platform.web.versioned
import hu.gergoimre.selfaccounting.app.settings.api.Settings
import hu.gergoimre.selfaccounting.app.settings.api.SettingsAuthorities
import hu.gergoimre.selfaccounting.app.settings.api.SettingsService
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/settings")
class SettingsController(
    private val settings: SettingsService,
) {
    @HasAuthority(SettingsAuthorities.READ)
    @GetMapping
    fun get(): ResponseEntity<Settings> = settings.get().let { versioned(it, it.version) }

    @HasAuthority(SettingsAuthorities.WRITE)
    @PutMapping
    fun put(
        @RequestBody request: Settings,
        ifMatch: IfMatch,
    ): ResponseEntity<Settings> = settings.update(request, Actor.current(), ifMatch).let { versioned(it, it.version) }
}
