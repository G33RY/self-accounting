package hu.gergoimre.selfaccounting.app

import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import org.junit.jupiter.api.Test
import org.yaml.snakeyaml.Yaml
import java.io.File

/** detekt (source) and ArchUnit (bytecode) must forbid exactly the same clock calls, so neither gate drifts. */
class GateAlignmentTest {
    @Test
    fun `detekt and ArchUnit forbid the same clock calls`() {
        val detektClockCalls = forbiddenCalls("detekt.config") - SLEEP_CALLS

        detektClockCalls shouldContainExactlyInAnyOrder ArchitectureTest.FORBIDDEN_CLOCK_CALLS.map { it.detektSignature }
    }

    @Test
    fun `core's detekt list is the shared one plus the implicit Money rounding`() {
        forbiddenCalls("detekt.coreConfig") shouldContainExactlyInAnyOrder forbiddenCalls("detekt.config") + CORE_ONLY_CALLS
    }

    private fun forbiddenCalls(configProperty: String): List<String> {
        val config = Yaml().load<Map<String, Any?>>(File(System.getProperty(configProperty)).readText())
        val style = config["style"] as Map<*, *>
        val forbidden = (style["ForbiddenMethodCall"] as Map<*, *>)["methods"] as List<*>
        return forbidden.map { (it as Map<*, *>)["value"] as String }
    }

    private companion object {
        /** detekt's other ForbiddenMethodCall entries: waiting is the job scheduler's (docs/spring-platform-adoption.md §5). */
        val SLEEP_CALLS = setOf("java.lang.Thread.sleep", "java.util.concurrent.TimeUnit.sleep")

        /** Statutory rounding in core names its scale and mode (docs/spring-platform-adoption.md §6.4). */
        val CORE_ONLY_CALLS =
            listOf(
                "hu.gergoimre.platform.core.money.Money.scaledToCurrency",
                "hu.gergoimre.platform.core.money.Money.scaledToCurrencyOrSelf",
            )
    }
}
