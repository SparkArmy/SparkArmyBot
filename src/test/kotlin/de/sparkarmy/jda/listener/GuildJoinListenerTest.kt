package de.sparkarmy.jda.listener

import de.sparkarmy.data.cache.GuildCacheView
import de.sparkarmy.data.cache.UserCacheView
import de.sparkarmy.model.LogChannelType
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.retention.GuildRetentionService
import de.sparkarmy.testDb
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.events.guild.GuildJoinEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Added: joining stores a GDPR channel, rejoining keeps the configured one. */
class GuildJoinListenerTest {

    private val db = testDb()
    private val logging = LoggingService(db)
    private val listener = GuildJoinListener(
        db, GuildCacheView(db), logging, GuildRetentionService(db, GuildCacheView(db), UserCacheView(db))
    )

    private fun event() = mockk<GuildJoinEvent>(relaxed = true).also { event ->
        every { event.guild.idLong } returns 1L
        every { event.guild.name } returns "guild"
        every { event.guild.iconId } returns null
        every { event.guild.ownerIdLong } returns 2L
        every { event.guild.systemChannel!!.idLong } returns 11L
        every { event.guild.systemChannel!!.canTalk() } returns true
    }

    // Added
    @Test
    fun `a system channel the bot cannot write in is skipped`() = runBlocking<Unit> {
        val event = event()
        val other = mockk<TextChannel>(relaxed = true) {
            every { idLong } returns 12L
            every { canTalk() } returns true
        }
        every { event.guild.systemChannel!!.canTalk() } returns false
        every { event.guild.textChannels } returns listOf(other)

        listener.onGuildJoin(event)

        assertEquals(12L, logging.getLogChannel(1L, LogChannelType.GDPR))
    }

    @Test
    fun `the GDPR channel is only set if none is configured`() = runBlocking<Unit> {
        listener.onGuildJoin(event())
        assertEquals(11L, logging.getLogChannel(1L, LogChannelType.GDPR))

        logging.setLogChannel(1L, 20L, LogChannelType.GDPR)
        listener.onGuildJoin(event())
        assertEquals(20L, logging.getLogChannel(1L, LogChannelType.GDPR))
    }
}
