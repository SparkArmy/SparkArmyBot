package de.sparkarmy.service.logging

import de.sparkarmy.service.logging.MessageCache.Entry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.Duration

/** Added: limits and erasure of the remembered messages. */
class MessageCacheTest {

    private val cache = MessageCache()

    @Test
    fun `the oldest messages are dropped, also after an edit`() {
        cache.maxSize = 2
        cache.put(1, Entry(1, 7, "a"))
        cache.put(2, Entry(1, 7, "b"))
        cache.put(1, Entry(1, 7, "a edited"))
        cache.put(3, Entry(1, 7, "c"))

        assertNull(cache.get(1))
        assertNotNull(cache.get(2))
        assertEquals("c", cache.remove(3)?.text)
        assertNull(cache.get(3))
    }

    @Test
    fun `messages expire`() {
        cache.put(1, Entry(1, 7, "a"))
        cache.maxAge = Duration.ofNanos(-1)
        assertNull(cache.get(1))
    }

    @Test
    fun `expired messages are deleted without anybody asking for them`() {
        cache.put(1, Entry(1, 7, "a"))
        cache.maxAge = Duration.ofNanos(-1)
        assertEquals(1, cache.size)
        // Called by the timer.
        cache.removeOld()
        assertEquals(0, cache.size)
    }

    @Test
    fun `a guild can be forgotten`() {
        cache.put(1, Entry(1, 7, "a"))
        cache.put(2, Entry(2, 7, "b"))
        cache.removeGuild(1)
        assertNull(cache.get(1))
        assertNotNull(cache.get(2))
    }

    @Test
    fun `erasing a user respects the guild`() {
        cache.put(1, Entry(1, 7, "a"))
        cache.put(2, Entry(2, 7, "b"))
        cache.put(3, Entry(1, 8, "c"))

        cache.removeUser(7, 1)
        assertNull(cache.get(1))
        assertNotNull(cache.get(2))
        cache.removeUser(7, null)
        assertNull(cache.get(2))
        assertNotNull(cache.get(3))
    }
}
