package de.sparkarmy.coroutines

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** Added: serialization per guild, concurrency between guilds and failure propagation. */
class RateLimitManagerTest {

    @Test
    fun `returns the result of the block`() = runBlocking<Unit> {
        assertEquals("done", RateLimitManager.enqueue(100L) { "done" })
    }

    @Test
    fun `passes exceptions to the caller and keeps working`() {
        assertThrows(IllegalStateException::class.java) {
            runBlocking { RateLimitManager.enqueue(101L) { error("boom") } }
        }
        assertThrows(CancellationException::class.java) {
            runBlocking { RateLimitManager.enqueue(101L) { throw CancellationException("stop") } }
        }
        runBlocking { assertEquals(1, RateLimitManager.enqueue(101L) { 1 }) }
    }

    @Test
    fun `runs blocks of one guild one after another`() = runBlocking<Unit> {
        val order = mutableListOf<String>()
        val release = CompletableDeferred<Unit>()

        val first = launch {
            RateLimitManager.enqueue(102L) {
                order += "first start"
                release.await()
                order += "first end"
            }
        }
        val second = launch { RateLimitManager.enqueue(102L) { order += "second" } }
        repeat(5) { yield() }
        assertEquals(listOf("first start"), order)

        release.complete(Unit)
        first.join()
        second.join()
        assertEquals(listOf("first start", "first end", "second"), order)
    }

    @Test
    fun `does not block other guilds and releases the guild on cancellation`() = runBlocking<Unit> {
        val blocked = launch { RateLimitManager.enqueue(103L) { CompletableDeferred<Unit>().await() } }
        yield()

        withTimeout(1000) {
            assertEquals(1, async { RateLimitManager.enqueue(104L) { 1 } }.await())
            blocked.cancelAndJoin()
            assertEquals(2, RateLimitManager.enqueue(103L) { 2 })
        }
    }
}
