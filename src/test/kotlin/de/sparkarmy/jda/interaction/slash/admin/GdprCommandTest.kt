package de.sparkarmy.jda.interaction.slash.admin

import de.sparkarmy.data.cache.UserCacheView
import de.sparkarmy.model.LogChannelType
import de.sparkarmy.service.gdpr.GdprService
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.testDb
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture

/** Added: which channel gets GDPR requests, and that a configured one is never replaced. */
class GdprCommandTest {

    private val db = testDb()
    private val logging = LoggingService(db)
    private val command = GdprCommand(GdprService(db), UserCacheView(db), logging, LogMessageSender())

    private fun textChannel(id: Long, canTalk: Boolean = true) = mockk<TextChannel> {
        val create = mockk<MessageCreateAction> {
            every { setAllowedMentions(any()) } returns this
            every { submit(true) } returns CompletableFuture.completedFuture(mockk<Message>())
        }
        every { idLong } returns id
        every { canTalk() } returns canTalk
        every { guild.idLong } returns 1L
        every { guild.selfMember.hasPermission(any<GuildChannel>(), Permission.MANAGE_WEBHOOKS) } returns false
        every { sendMessage(any<MessageCreateData>()) } returns create
    }

    /** A guild with [system] as system channel; [configured] is what channel id 20 resolves to. */
    private fun guild(system: TextChannel, configured: TextChannel? = null): Guild {
        val guild = mockk<Guild>()
        every { guild.idLong } returns 1L
        every { guild.systemChannel } returns system
        every { guild.textChannels } returns listOf(system)
        every {
            // MockK cannot infer the generic return type on its own.
            hint(GuildMessageChannel::class)
            guild.getChannelById(GuildMessageChannel::class.java, 20L)
        } returns configured
        return guild
    }

    private suspend fun stored() = logging.getLogChannel(1L, LogChannelType.GDPR)

    private fun TextChannel.verifyPosts(times: Int) =
        verify(exactly = times) { sendMessage(any<MessageCreateData>()) }

    @Test
    fun `a usable configured channel gets the request`() = runBlocking<Unit> {
        val configured = textChannel(20L)
        val system = textChannel(11L)
        logging.setLogChannel(1L, 20L, LogChannelType.GDPR)

        command.notifyGdprChannel(guild(system, configured), 2L, 3L)

        configured.verifyPosts(1)
        system.verifyPosts(0)
        assertEquals(20L, stored())
    }

    @Test
    fun `an unusable or deleted configured channel is kept although the fallback is used`() = runBlocking<Unit> {
        logging.setLogChannel(1L, 20L, LogChannelType.GDPR)

        for (configured in listOf(textChannel(20L, canTalk = false), null)) {
            val system = textChannel(11L)
            command.notifyGdprChannel(guild(system, configured), 2L, 3L)
            system.verifyPosts(1)
            assertEquals(20L, stored())
        }
    }

    @Test
    fun `without a configured channel the fallback is stored`() = runBlocking<Unit> {
        val system = textChannel(11L)

        command.notifyGdprChannel(guild(system), 2L, 3L)

        system.verifyPosts(1)
        assertEquals(11L, stored())
    }
}
