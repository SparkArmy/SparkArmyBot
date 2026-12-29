package de.sparkarmy.data.cache

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration

/** Added: cached data is deleted after its age and on request. */
class CacheViewTest {

    private class Numbers(maxAge: Duration) : CacheView<Int, String>(10, maxAge) {
        var loads = 0
        override suspend fun load(key: Int): String = "$key".also { loads++ }
    }

    @Test
    fun `entries expire and are loaded again`() = runBlocking<Unit> {
        val cache = Numbers(Duration.ofMillis(50))
        cache.getById(1)
        Thread.sleep(100)
        assertFalse(1 in cache)
        cache.getById(1)
        assertEquals(2, cache.loads)
    }

    @Test
    fun `entries can be removed`() = runBlocking<Unit> {
        val cache = Numbers(Duration.ofHours(1))
        cache.getById(1)
        assertTrue(1 in cache)
        cache.remove(1)
        assertFalse(1 in cache)
    }
}
