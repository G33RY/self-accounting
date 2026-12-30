package hu.gergoimre.selfaccounting.app

import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldMatch
import io.micrometer.observation.Observation
import io.micrometer.observation.ObservationRegistry
import org.junit.jupiter.api.Test
import org.slf4j.MDC
import org.springframework.beans.factory.annotation.Autowired

/** The tracing bridge runs without an exporter: work inside an observation logs with its trace and span ids. */
class TracingIT : IntegrationTest() {
    @Autowired
    lateinit var observations: ObservationRegistry

    @Test
    fun `log lines inside an observation carry a trace id and a span id`() {
        var traceId: String? = null
        var spanId: String? = null

        Observation.createNotStarted("tracing-check", observations).observe {
            traceId = MDC.get("traceId")
            spanId = MDC.get("spanId")
        }

        traceId.shouldNotBeNull() shouldMatch Regex("[0-9a-f]{32}")
        spanId.shouldNotBeNull() shouldMatch Regex("[0-9a-f]{16}")
        MDC.get("traceId") shouldBe null
    }
}
