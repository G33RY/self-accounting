package hu.gergoimre.selfaccounting.app

import org.springframework.mock.web.MockHttpServletResponse
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit

/**
 * Starts [writes] together (a barrier, no sleeps) and returns their responses by status. Whether the
 * loser fails at the `If-Match` check or at the guarded update, it is a 409, so the outcome is fixed.
 */
fun concurrently(vararg writes: () -> MockHttpServletResponse): List<MockHttpServletResponse> {
    val start = CyclicBarrier(writes.size)
    return writes
        .map { write ->
            CompletableFuture.supplyAsync {
                start.await(WAIT_SECONDS, TimeUnit.SECONDS)
                write()
            }
        }.map { it.get(WAIT_SECONDS, TimeUnit.SECONDS) }
        .sortedBy { it.status }
}

private const val WAIT_SECONDS = 30L
