package hu.gergoimre.selfaccounting.app.dashboard.web

import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.selfaccounting.app.dashboard.api.DashboardAuthorities
import hu.gergoimre.selfaccounting.app.dashboard.internal.Dashboard
import hu.gergoimre.selfaccounting.app.dashboard.internal.DashboardService
import hu.gergoimre.selfaccounting.app.dashboard.internal.UpcomingObligation
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate

@RestController
@RequestMapping("/api/v1")
class DashboardController(
    private val dashboard: DashboardService,
) {
    @HasAuthority(DashboardAuthorities.READ)
    @GetMapping("/dashboard")
    fun dashboard(): Dashboard = dashboard.dashboard()

    @HasAuthority(DashboardAuthorities.READ)
    @GetMapping("/obligations")
    fun obligations(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): List<UpcomingObligation> = dashboard.obligations(from, to)
}
