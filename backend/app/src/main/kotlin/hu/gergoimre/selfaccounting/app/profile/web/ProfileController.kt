package hu.gergoimre.selfaccounting.app.profile.web

import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.app.platform.web.versioned
import hu.gergoimre.selfaccounting.app.profile.api.ProfileAuthorities
import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import hu.gergoimre.selfaccounting.app.profile.api.ProfileVersion
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.enums.ParameterIn
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

data class ProfileUpdate(
    val profile: TaxpayerProfile,
    val reason: String,
)

@RestController
@RequestMapping("/api/v1/profile")
class ProfileController(
    private val profiles: ProfileService,
) {
    /** No profile yet is the normal first-run state, not an error: 204, so the browser logs none. */
    @HasAuthority(ProfileAuthorities.READ)
    @GetMapping
    fun get(): ResponseEntity<ProfileVersion> = profiles.current()?.let { versioned(it, it.version) } ?: ResponseEntity.noContent().build()

    @HasAuthority(ProfileAuthorities.READ)
    @GetMapping("/history")
    fun history(): List<ProfileVersion> = profiles.history()

    @HasAuthority(ProfileAuthorities.WRITE)
    @PutMapping
    @Parameter(
        name = HttpHeaders.IF_MATCH,
        `in` = ParameterIn.HEADER,
        required = false,
        description =
            "The ETag of the profile this save is based on; " +
                "required from the second save on (428 without it), the first has none",
    )
    fun put(
        @RequestBody update: ProfileUpdate,
        ifMatch: IfMatch,
    ): ResponseEntity<ProfileVersion> =
        profiles.save(update.profile, update.reason, Actor.current(), ifMatch).let { versioned(it, it.version) }
}
