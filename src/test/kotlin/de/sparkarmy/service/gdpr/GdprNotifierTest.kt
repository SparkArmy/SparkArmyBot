package de.sparkarmy.service.gdpr

import de.sparkarmy.data.cache.UserCacheView
import de.sparkarmy.model.LogChannelType
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LogMessages
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.logging.MessageCache
import de.sparkarmy.testDb
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.components.container.Container
import net.dv8tion.jda.api.components.textdisplay.TextDisplay
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.entities.channel.concrete.PrivateChannel
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.restaction.CacheRestAction
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction
import net.dv8tion.jda.api.requests.restaction.MessageEditAction
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import net.dv8tion.jda.api.utils.messages.MessageEditData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.concurrent.CompletableFuture

/**
 * Which channel gets GDPR requests, that a configured one is never replaced, and what is posted.
 * Changed: moved from GdprCommandTest together with the code.
 */
class GdprNotifierTest {

    private val db = testDb()
    private val logging = LoggingService(db)
    private val service = GdprService(db, MessageCache(), UserCacheView(db))
    private val notifier = GdprNotifier(service, logging, LogMessageSender())

    private fun textChannel(id: Long, canTalk: Boolean = true, public: Boolean = false) = mockk<TextChannel> {
        val create = mockk<MessageCreateAction> {
            every { setAllowedMentions(any()) } returns this
            every { submit(true) } returns CompletableFuture.completedFuture(mockk<Message> { every { idLong } returns 99L })
        }
        every { idLong } returns id
        every { canTalk() } returns canTalk
        every { guild.idLong } returns 1L
        every { guild.selfMember.hasPermission(any<GuildChannel>(), Permission.MANAGE_WEBHOOKS) } returns false
        every { guild.publicRole.hasPermission(any<GuildChannel>(), Permission.VIEW_CHANNEL) } returns public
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

        notifier.postToGdprChannel(guild(system, configured), 3L) { LogMessages.of(1L).gdprRequest(2L, 3L, Instant.EPOCH) }

        configured.verifyPosts(1)
        system.verifyPosts(0)
        assertEquals(20L, stored())
    }

    @Test
    fun `an unusable or deleted configured channel is kept although the fallback is used`() = runBlocking<Unit> {
        logging.setLogChannel(1L, 20L, LogChannelType.GDPR)

        for (configured in listOf(textChannel(20L, canTalk = false), null)) {
            val system = textChannel(11L)
            notifier.postToGdprChannel(guild(system, configured), 3L) { LogMessages.of(1L).gdprRequest(2L, 3L, Instant.EPOCH) }
            system.verifyPosts(1)
            assertEquals(20L, stored())
        }
    }

    @Test
    fun `without a configured channel the fallback is stored`() = runBlocking<Unit> {
        val system = textChannel(11L)

        notifier.postToGdprChannel(guild(system), 3L) { LogMessages.of(1L).gdprRequest(2L, 3L, Instant.EPOCH) }

        system.verifyPosts(1)
        assertEquals(11L, stored())
    }

    // Added: the closing message after a decision.
    @Test
    fun `the outcome is announced without naming the requester`() = runBlocking<Unit> {
        val requester = 4242L
        val admin = 7777L
        logging.setLogChannel(1L, 20L, LogChannelType.GDPR)

        // The last case is an admin who decides their own request.
        for ((approved, decidedBy) in listOf(true to admin, false to admin, true to requester)) {
            // Added: the admins are only told if the DM failed.
            val informed = approved
            val sent = mutableListOf<MessageCreateData>()
            val channel = textChannel(20L)
            val action = channel.sendMessage(LogMessages.of(1L).dropped(1))
            every { channel.sendMessage(capture(sent)) } returns action

            val requestId = service.createRequest(requester, 1L, "reason")
            service.processRequest(requestId, 1L, approved, decidedBy)
            notifier.announceOutcome(guild(system = textChannel(11L), configured = channel), service.getRequest(requestId, 1L)!!, decidedBy, informed)

            val text = (sent.single().components.single() as Container).components
                .filterIsInstance<TextDisplay>().joinToString("\n") { it.content }
            assertTrue("#$requestId" in text)
            assertTrue((if (approved) "Angenommen" else "Abgelehnt") in text)
            assertFalse("$requester" in text)
            assertEquals(!informed, "nicht per DM informiert" in text)
            assertEquals(decidedBy == admin, "<@$admin>" in text)
        }
    }

    @Test
    fun `the message of a closed request loses its buttons`() = runBlocking<Unit> {
        logging.setLogChannel(1L, 20L, LogChannelType.GDPR)
        val sent = mutableListOf<MessageCreateData>()
        val edited = mutableListOf<MessageEditData>()
        val channel = textChannel(20L)
        val post = channel.sendMessage(LogMessages.of(1L).dropped(1))
        val edit = mockk<MessageEditAction> {
            every { setAllowedMentions(any()) } returns this
            every { submit(true) } returns CompletableFuture.completedFuture(mockk<Message>())
        }
        every { channel.sendMessage(capture(sent)) } returns post
        every { channel.editMessageById(99L, capture(edited)) } returns edit
        val guild = guild(system = textChannel(11L), configured = channel)

        val requestId = service.createRequest(2L, 1L, "reason")
        notifier.announceRequest(guild, service.getRequest(requestId, 1L)!!, listOf(Button.success("a", "Annehmen")))
        assertEquals(1, rows(sent.single().components.single() as Container))

        service.processRequest(requestId, 1L, approved = false, processedBy = 7L)
        notifier.closeRequestMessage(guild, service.getRequest(requestId, 1L)!!)
        assertEquals(0, rows(edited.single().components.single() as Container))
    }

    // Added
    @Test
    fun `the requester is only named in channels which are not public`() = runBlocking<Unit> {
        val requestId = service.createRequest(4242L, 1L, "reason")
        val request = service.getRequest(requestId, 1L)!!

        for (public in listOf(true, false)) {
            val sent = mutableListOf<MessageCreateData>()
            val channel = textChannel(11L, public = public)
            val action = channel.sendMessage(LogMessages.of(1L).dropped(1))
            every { channel.sendMessage(capture(sent)) } returns action

            notifier.announceRequest(guild(channel), request, emptyList())

            for (message in sent + notifier.closedMessage(request, channel)) {
                val text = (message.components.single() as Container).components
                    .filterIsInstance<TextDisplay>().joinToString("\n") { it.content }
                assertTrue("#$requestId" in text)
                assertEquals(!public, "4242" in text)
            }
        }
    }

    private fun rows(container: Container) = container.components.filterIsInstance<ActionRow>().size

    @Test
    fun `requests without a stored message are skipped`() = runBlocking<Unit> {
        val channel = textChannel(20L)
        val requestId = service.createRequest(2L, 1L, "reason")

        notifier.closeRequestMessage(guild(textChannel(11L), channel), service.getRequest(requestId, 1L)!!)

        verify(exactly = 0) { channel.editMessageById(any<Long>(), any<MessageEditData>()) }
    }

    @Test
    fun `it is reported whether the requester got the DM`() = runBlocking<Unit> {
        val requestId = service.createRequest(2L, 1L, "reason")
        service.processRequest(requestId, 1L, approved = true, processedBy = 7L)
        val request = service.getRequest(requestId, 1L)!!
        val noMutualGuilds = mockk<ErrorResponseException>(relaxed = true) { every { errorCode } returns 50278 }

        // The code Discord sends for users who left the server is an expected one.
        assertTrue(50278 in GdprNotifier.UNREACHABLE_CODES)

        val guild = guild(textChannel(11L))
        assertTrue(notifier.notifyRequester(jda(CompletableFuture.completedFuture(mockk())), guild, request))
        assertFalse(notifier.notifyRequester(jda(CompletableFuture.failedFuture(noMutualGuilds)), guild, request))
        assertFalse(notifier.notifyRequester(jda(CompletableFuture.failedFuture(IllegalStateException())), guild, request))
    }

    /** A JDA instance in which sending a DM to user 2 ends with [result]. */
    private fun jda(result: CompletableFuture<Message>): JDA {
        val send = mockk<MessageCreateAction> { every { submit(true) } returns result }
        val dm = mockk<PrivateChannel> { every { sendMessage(any<CharSequence>()) } returns send }
        val open = mockk<CacheRestAction<PrivateChannel>> {
            every { submit(true) } returns CompletableFuture.completedFuture(dm)
        }
        val user = mockk<User> { every { openPrivateChannel() } returns open }
        val lookup = mockk<CacheRestAction<User>> {
            every { submit(true) } returns CompletableFuture.completedFuture(user)
        }
        return mockk { every { retrieveUserById(2L) } returns lookup }
    }
}
