package de.sparkarmy.service.abuse

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.Duration

/** Added: limits per user and per server. */
class UsageLimiterTest {

    // Close to the overflow, which has to work as well.
    private var time = Long.MAX_VALUE - Duration.ofSeconds(5).toNanos()
    private val limiter = UsageLimiter().also { it.nanoTime = { time } }

    private fun pass(duration: Duration) {
        time += duration.toNanos()
    }

    @Test
    fun `a user may do 10 things in 30 seconds, and refused ones do not count`() {
        limiter.use(1, 1)
        pass(Duration.ofSeconds(10))
        repeat(9) { assertNull(limiter.use(1, 1)) }

        assertEquals(Duration.ofSeconds(20), limiter.use(1, 1))
        // Neither in another server nor by trying again.
        assertEquals(Duration.ofSeconds(20), limiter.use(1, 2))
        assertNull(limiter.use(2, 1))

        // Only the first one is forgotten by now.
        pass(Duration.ofSeconds(20))
        assertNull(limiter.use(1, 1))
        assertEquals(Duration.ofSeconds(10), limiter.use(1, 1))
    }

    @Test
    fun `a server may do 100 things in 30 seconds, without the team and other servers`() {
        for (user in 1L..10L) repeat(10) { assertNull(limiter.use(user, 1)) }

        assertNotNull(limiter.use(11, 1))
        assertNull(limiter.use(11, null))
        assertNull(limiter.use(12, 2))

        pass(Duration.ofSeconds(30))
        assertNull(limiter.use(11, 1))
    }

    @Test
    fun `what the limit of the server refuses does not count for the user`() {
        for (user in 1L..10L) repeat(10) { limiter.use(user, 1) }
        repeat(20) { assertNotNull(limiter.use(11, 1)) }
        repeat(10) { assertNull(limiter.use(11, 2)) }
    }
}
