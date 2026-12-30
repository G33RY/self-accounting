package hu.gergoimre.selfaccounting.app.platform.security

import hu.gergoimre.platform.security.edge.LocalTokenMinter
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
import org.springframework.context.annotation.Profile
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/** A token signed by the local edge (docs/spring-platform-adoption.md §4.2), for vite's proxy. */
data class DevToken(
    val token: String,
)

/**
 * Local development only (`local` profile, and public there through platform.security.api.public-paths):
 * a signed token in Access's claim shape, so every request runs through the same security as behind
 * Access. The edge makes its key in memory at each start, so a token outlives no restart; the local edge
 * refuses other profiles.
 * Only a web app has it: the deploy's migrate-only run has no web server and no token minter.
 */
@RestController
@Profile("local")
@ConditionalOnWebApplication
@RequestMapping("/api/v1/dev/token")
class DevTokenController(
    private val minter: LocalTokenMinter,
) {
    @GetMapping
    fun token(
        @RequestParam(defaultValue = DEFAULT_EMAIL) email: String,
    ): DevToken = DevToken(minter.mintForHuman(email))

    companion object {
        const val DEFAULT_EMAIL = "owner@localhost"
    }
}
