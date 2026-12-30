package hu.gergoimre.selfaccounting.app

import hu.gergoimre.platform.observability.test.MutableClock
import hu.gergoimre.selfaccounting.app.inbox.api.NotificationChannel
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean

/**
 * Base for `@ApplicationModuleTest` classes (docs/spring-platform-adoption.md §10 step 7): the module
 * under test with the modules it depends on, against the shared Postgres of [IntegrationTest].
 * Telegram delivery is a mock (telegram sits above every module); a test whose modules lack another
 * port's implementing module mocks that port on the class (`@MockitoBean(types = …)`). Tables are
 * emptied and the [clock] is back at [IntegrationTest.TODAY] before each test.
 */
@ActiveProfiles("test")
@Import(IntegrationTest.TestClock::class, AllPermissions::class)
open class ModuleTest {
    @Autowired
    protected lateinit var clock: MutableClock

    @MockitoBean
    protected lateinit var notificationChannel: NotificationChannel

    @BeforeEach
    fun emptyTables() {
        clock.fixedAt(IntegrationTest.TODAY.toInstant())
        IntegrationTest.truncateAllTables()
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) = IntegrationTest.properties(registry)
    }
}
