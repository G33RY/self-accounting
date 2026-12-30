package hu.gergoimre.selfaccounting.app.platform.web

import hu.gergoimre.platform.web.idempotency.RequiresIdempotencyKey
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import java.util.concurrent.atomic.AtomicInteger

/**
 * Handlers that fail the way a bug or an outage does, for the tests of what the client then sees.
 * One configuration for every test that needs them, so those tests share one Spring context.
 */
@TestConfiguration
@RestController
class TestEndpoints {
    val flakyCalls = AtomicInteger()

    @GetMapping("/api/v1/test/failing")
    fun failing(): String = error("secret internals")

    /** Fails with a 500 on its first call and succeeds afterwards, counting the calls. */
    @RequiresIdempotencyKey
    @PostMapping("/api/v1/test/flaky")
    fun flaky(): Map<String, Int> {
        val call = flakyCalls.incrementAndGet()
        check(call > 1) { "the first call fails" }
        return mapOf("call" to call)
    }
}
