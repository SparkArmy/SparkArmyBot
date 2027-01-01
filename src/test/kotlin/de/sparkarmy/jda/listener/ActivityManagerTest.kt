package de.sparkarmy.jda.listener

import de.sparkarmy.database.entity.BotStatus
import de.sparkarmy.jda.listener.ActivityManager.Problem
import de.sparkarmy.model.BotActivity
import de.sparkarmy.testDb
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.entities.Activity
import net.dv8tion.jda.api.events.session.ReadyEvent
import net.dv8tion.jda.api.sharding.ShardManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Added: the status of the bot is changed by one timer only. */
class ActivityManagerTest {

    private val db = testDb()
    private val manager = ActivityManager(db)

    private suspend fun add(id: Long, text: String) = db.doTransaction {
        BotStatus.new(id) {
            status = text
            activity = BotActivity.PLAYING
        }
    }

    @Test
    fun `without entries the default one is created once`() = runBlocking<Unit> {
        repeat(2) {
            val activity = manager.next()
            assertEquals("Music", activity.name)
            assertEquals(Activity.ActivityType.LISTENING, activity.type)
        }
        assertEquals(1, db.doTransaction { BotStatus.all().count() })
    }

    @Test
    fun `all entries are used despite gaps, but not the default one`() = runBlocking<Unit> {
        manager.next()
        add(2, "a")
        add(7, "b")

        // The chance that one of both is missing by accident is 1 to 2^99.
        val shown = List(100) { manager.next().name }.toSet()
        assertEquals(setOf("a", "b"), shown)
    }

    @Test
    fun `several shards and reconnects start one timer`() {
        val shards = mockk<ShardManager>(relaxed = true)
        val event = mockk<ReadyEvent> { every { jda.shardManager } returns shards }

        repeat(5) { manager.onReady(event) }

        verify(timeout = 5000) { shards.setActivity(any()) }
        // Time for further timers, which would start right away as well.
        Thread.sleep(500)
        verify(exactly = 1) { shards.setActivity(any()) }
    }

    private val shards = mockk<ShardManager>(relaxed = true)
    private val jda = mockk<JDA> { every { shardManager } returns shards }

    @Test
    fun `entries are numbered, listed without the default one and removed`() = runBlocking<Unit> {
        manager.next()
        val first = manager.add(jda, BotActivity.WATCHING, " a ", null)
        val second = manager.add(jda, BotActivity.STREAMING, "b", "https://www.twitch.tv/x")

        assertEquals(
            listOf(
                ActivityManager.Entry(first, BotActivity.WATCHING, "a", null),
                ActivityManager.Entry(second, BotActivity.STREAMING, "b", "https://www.twitch.tv/x")
            ),
            manager.entries()
        )
        assertEquals("a", manager.remove(jda, first)?.text)
        assertNull(manager.remove(jda, first))
        // The default entry cannot be removed or shown.
        assertNull(manager.remove(jda, 0))
        assertNull(manager.show(jda, 0))
        assertEquals(listOf(second), manager.entries().map { it.id })
    }

    @Test
    fun `the first entry replaces the default one right away, further ones wait`() = runBlocking<Unit> {
        manager.next()
        manager.add(jda, BotActivity.PLAYING, "a", null)
        manager.add(jda, BotActivity.PLAYING, "b", null)

        verify(exactly = 1) { shards.setActivity(any()) }
        verify { shards.setActivity(match { it.name == "a" }) }
    }

    @Test
    fun `every type is shown as chosen`() = runBlocking<Unit> {
        mapOf(
            BotActivity.PLAYING to Activity.ActivityType.PLAYING,
            BotActivity.STREAMING to Activity.ActivityType.STREAMING,
            BotActivity.LISTENING to Activity.ActivityType.LISTENING,
            BotActivity.WATCHING to Activity.ActivityType.WATCHING,
            BotActivity.CUSTOM to Activity.ActivityType.CUSTOM_STATUS,
            BotActivity.COMPETING to Activity.ActivityType.COMPETING
        ).forEach { (type, expected) ->
            val url = if (type == BotActivity.STREAMING) "https://www.twitch.tv/x" else null
            val id = manager.add(jda, type, type.name, url)
            assertEquals(type.name, manager.show(jda, id)?.text)
            verify { shards.setActivity(match { it.type == expected && it.url == url }) }
        }
    }

    @Test
    fun `removing the shown entry changes the status right away`() = runBlocking<Unit> {
        val a = manager.add(jda, BotActivity.PLAYING, "a", null)
        manager.add(jda, BotActivity.PLAYING, "b", null)
        manager.show(jda, a)

        manager.remove(jda, a)

        verify(timeout = 5000) { shards.setActivity(match { it.name == "b" }) }
    }

    @Test
    fun `only entries Discord can show are accepted`() {
        fun check(type: BotActivity, text: String, url: String? = null) = manager.check(type, text, url)

        assertNull(check(BotActivity.CUSTOM, "a".repeat(128)))
        assertEquals(Problem.TOO_LONG, check(BotActivity.CUSTOM, "a".repeat(129)))
        assertEquals(Problem.EMPTY, check(BotActivity.CUSTOM, "  "))
        assertEquals(Problem.LINK_NOT_ALLOWED, check(BotActivity.PLAYING, "a", "https://www.twitch.tv/x"))
        assertNull(check(BotActivity.STREAMING, "a", "https://www.twitch.tv/x"))
        assertNull(check(BotActivity.STREAMING, "a", "https://www.youtube.com/watch?v=x"))
        listOf(null, "", "https://example.org/x", "https://example.org/?u=https://www.twitch.tv/x").forEach {
            assertEquals(Problem.LINK_INVALID, check(BotActivity.STREAMING, "a", it), it)
        }
    }
}
