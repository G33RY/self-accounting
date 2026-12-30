package hu.gergoimre.selfaccounting.app.reference.web

import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.selfaccounting.app.reference.api.ReferenceAuthorities
import hu.gergoimre.selfaccounting.app.reference.internal.ActivityCodes
import hu.gergoimre.selfaccounting.app.reference.internal.ReferenceCatalog
import hu.gergoimre.selfaccounting.app.reference.internal.ReferenceLists
import hu.gergoimre.selfaccounting.app.reference.internal.Settlements
import hu.gergoimre.selfaccounting.app.reference.internal.Versioned
import io.swagger.v3.oas.annotations.Operation
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The fixed lists the forms choose from (design "choice lists" §7.4). Each answer has an ETag of its
 * content and `no-cache`: the browser keeps it and asks again with If-None-Match, getting 304 until a
 * release changes it.
 */
@RestController
@RequestMapping("/api/v1/reference")
class ReferenceController(
    private val catalog: ReferenceCatalog,
) {
    @Operation(
        summary = "Currencies, countries, VAT rates and treatments, exchange-rate sources, cost ratios, and where the long lists are",
    )
    @HasAuthority(ReferenceAuthorities.READ)
    @GetMapping
    fun lists(): ResponseEntity<ReferenceLists> = cached(catalog.lists)

    @Operation(summary = "The TEÁOR'25 classes (4 digits) with their Hungarian and English names")
    @HasAuthority(ReferenceAuthorities.READ)
    @GetMapping("/activity-codes")
    fun activityCodes(): ResponseEntity<ActivityCodes> = cached(catalog.activityCodes)

    @Operation(summary = "The Hungarian settlements with their KSH codes, Budapest as one entry")
    @HasAuthority(ReferenceAuthorities.READ)
    @GetMapping("/settlements")
    fun settlements(): ResponseEntity<Settlements> = cached(catalog.settlements)

    // A ResponseEntity with an ETag answers a matching If-None-Match with 304 and no body (Spring MVC's HttpEntityMethodProcessor).
    private fun <T : Any> cached(list: Versioned<T>): ResponseEntity<T> =
        ResponseEntity
            .ok()
            .eTag(list.etag)
            .cacheControl(CacheControl.noCache().cachePrivate())
            .body(list.content)
}
