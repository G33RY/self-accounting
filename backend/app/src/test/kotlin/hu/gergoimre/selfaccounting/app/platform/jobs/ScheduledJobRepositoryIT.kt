package hu.gergoimre.selfaccounting.app.platform.jobs

import hu.gergoimre.selfaccounting.app.IntegrationTest
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CyclicBarrier

/**
 * A job seen for the first time by two callers at once (two manual starts, or a start and a tick)
 * gets one row and neither caller fails.
 */
class ScheduledJobRepositoryIT : IntegrationTest() {
    @Autowired
    lateinit var repository: ScheduledJobRepository

    @Test
    fun `two callers registering the same new job at once both succeed and leave one row`() {
        val failures =
            (1..ROUNDS).flatMap { round ->
                val name = "race-$round"
                val barrier = CyclicBarrier(2)
                (1..2)
                    .map {
                        CompletableFuture.supplyAsync {
                            barrier.await()
                            runCatching { repository.ensure(name, clock.instant()) }.exceptionOrNull()
                        }
                    }.mapNotNull { it.join() }
            }

        failures.shouldBeEmpty()
        count("scheduled_job", "name like 'race-%'") shouldBe ROUNDS
    }

    private companion object {
        /** The race is lost only sometimes; enough rounds make a missing guard fail reliably. */
        const val ROUNDS = 30
    }
}
