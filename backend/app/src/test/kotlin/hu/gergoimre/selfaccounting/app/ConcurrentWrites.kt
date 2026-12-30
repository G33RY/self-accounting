package hu.gergoimre.selfaccounting.app

import org.awaitility.Awaitility
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ExecutionException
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

/**
 * The interleaving of a lost update, made certain: [other] runs in a transaction that stays open
 * after its change while [write] starts in another thread; once [write] waits for a row lock in a
 * statement on [table] (or has finished without waiting), the other transaction commits, so [write]
 * goes on after a change it may not have seen. Returns what [write] returned, or throws what it threw.
 */
fun <T> writeWhileAnotherCommits(
    tx: TransactionTemplate,
    jdbc: JdbcClient,
    table: String,
    other: () -> Unit,
    write: () -> T,
): T {
    val changed = CountDownLatch(1)
    val commit = CountDownLatch(1)
    val holder =
        CompletableFuture.runAsync {
            tx.executeWithoutResult {
                other()
                changed.countDown()
                commit.await(WAIT_SECONDS, TimeUnit.SECONDS)
            }
        }
    Awaitility.await().atMost(Duration.ofSeconds(WAIT_SECONDS)).until { changed.count == 0L || holder.isDone }
    holder.takeIf { it.isDone }?.let { unwrapped { it.get() } }
    val running = CompletableFuture.supplyAsync(write)
    Awaitility.await().atMost(Duration.ofSeconds(WAIT_SECONDS)).until {
        running.isDone || statementsWaitingForALock(jdbc, table) > 0
    }
    commit.countDown()
    unwrapped { holder.get(WAIT_SECONDS, TimeUnit.SECONDS) }
    return unwrapped { running.get(WAIT_SECONDS, TimeUnit.SECONDS) }
}

private fun <T> unwrapped(get: () -> T): T =
    try {
        get()
    } catch (failed: ExecutionException) {
        throw failed.cause ?: failed
    }

private fun statementsWaitingForALock(
    jdbc: JdbcClient,
    table: String,
): Int =
    jdbc
        .sql("select count(*) from pg_stat_activity where wait_event_type = 'Lock' and query ilike :statement")
        .param("statement", "%\"$table\"%")
        .query(Int::class.java)
        .single()

private const val WAIT_SECONDS = 30L
