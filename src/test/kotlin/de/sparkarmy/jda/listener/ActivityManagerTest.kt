package de.sparkarmy.jda.listener

import de.sparkarmy.database.entity.BotStatus
import de.sparkarmy.model.BotActivity
import de.sparkarmy.testDb
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.entities.Activity
import net.dv8tion.jda.api.events.session.ReadyEvent
import net.dv8tion.jda.api.sharding.ShardManager
import org.junit.jupiter.api.Assertions.assertEquals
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
}
