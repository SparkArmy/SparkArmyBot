package de.sparkarmy.jda.listener

import de.sparkarmy.config.Discord
import de.sparkarmy.database.entity.Guild as GuildEntity
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.LogChannelType
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.logging.MessageCache
import de.sparkarmy.testDb
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.MessageType
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.events.guild.member.update.GuildMemberUpdateNicknameEvent
import net.dv8tion.jda.api.events.message.MessageBulkDeleteEvent
import net.dv8tion.jda.api.events.message.MessageDeleteEvent
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import net.dv8tion.jda.api.events.message.MessageUpdateEvent
import net.dv8tion.jda.api.events.message.react.MessageReactionAddEvent
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.OffsetDateTime
import java.util.EnumSet
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Added: what is posted to the MESSAGE and USER log channels. */
class ActivityLogListenerTest {

    private val db = testDb()
    private val logging = LoggingService(db)
    private val cache = MessageCache()
    private var listener = listener(messageContent = true)

    private fun listener(messageContent: Boolean) = ActivityLogListener(
        logging, LogMessageSender(), cache, Discord("id", "token", "secret", "redirect", messageContent)
    )

    private val posted = LinkedBlockingQueue<String>()

    private val logChannel = mockk<TextChannel> {
        val create = mockk<MessageCreateAction> {
            every { setAllowedMentions(any()) } returns this
            every { submit(true) } returns CompletableFuture.completedFuture(mockk<Message>())
        }
        every { idLong } returns LOG
        every { canTalk() } returns true
        every { guild.idLong } returns 1L
        every { guild.selfMember.hasPermission(any<GuildChannel>(), Permission.MANAGE_WEBHOOKS) } returns false
        every { sendMessage(any<MessageCreateData>()) } answers {
            posted.add(firstArg<MessageCreateData>().toData().toString())
            create
        }
    }
    private val server = mockk<Guild> {
        every { idLong } returns 1L
        every {
            hint(GuildMessageChannel::class)
            getChannelById(GuildMessageChannel::class.java, LOG)
        } returns logChannel
    }

    private suspend fun enable(type: LogChannelType, feature: GuildFeature = GuildFeature.LOGGING) {
        db.doTransaction {
            GuildEntity.new(1L) {
                guildName = "server"
                guildOwner = 0L
                guildFeatures = EnumSet.of(feature)
            }
        }
        logging.setLogChannel(1L, LOG, type)
    }

    private fun message(text: String, bot: Boolean = false, editedAt: OffsetDateTime? = null) = mockk<Message> {
        every { idLong } returns 100L
        every { author.isBot } returns bot
        every { author.idLong } returns 40L
        every { isWebhookMessage } returns false
        every { contentRaw } returns text
        every { attachments } returns emptyList()
        every { type } returns MessageType.DEFAULT
        every { jumpUrl } returns "link"
        every { timeEdited } returns editedAt
    }

    private suspend fun create(text: String, bot: Boolean = false, channel: Long = 9L) =
        listener.process(mockk<MessageReceivedEvent> {
            every { isFromGuild } returns true
            every { guild } returns server
            every { this@mockk.channel.idLong } returns channel
            every { message } returns this@ActivityLogListenerTest.message(text, bot)
        })

    private suspend fun edit(text: String, editedAt: OffsetDateTime? = null) =
        listener.process(mockk<MessageUpdateEvent> {
            every { isFromGuild } returns true
            every { guild } returns server
            every { channel.idLong } returns 9L
            every { message } returns this@ActivityLogListenerTest.message(text, editedAt = editedAt)
        })

    private suspend fun delete() = listener.process(mockk<MessageDeleteEvent> {
        every { isFromGuild } returns true
        every { guild } returns server
        every { channel.idLong } returns 9L
        every { messageIdLong } returns 100L
    })

    /** Posting happens in the background, in order. */
    private fun next(): String = posted.poll(5, TimeUnit.SECONDS) ?: error("nothing was posted")

    private fun assertNothingPosted() = assertEquals(null, posted.poll(300, TimeUnit.MILLISECONDS))

    @Test
    fun `edits and deletions show the old text`() = runBlocking<Unit> {
        enable(LogChannelType.MESSAGE)

        // New messages are not posted themselves.
        create("first")
        assertNothingPosted()
        val editedAt = OffsetDateTime.now()
        edit("second", editedAt)
        next().let { assertTrue("first" in it && "second" in it, it) }
        // A link preview, which does not count as an edit.
        edit("second", editedAt)
        delete()
        next().let { assertTrue("gelöscht" in it && "second" in it, it) }
        assertNothingPosted()

        // Added: deleted by /clean, which is logged as a whole.
        create("third")
        cache.ignoreDeletion(100L)
        delete()
        assertNothingPosted()
        assertEquals(null, cache.get(100L))
    }

    @Test
    fun `unknown messages are logged without their old text`() = runBlocking<Unit> {
        enable(LogChannelType.MESSAGE)

        edit("old message was pinned", editedAt = OffsetDateTime.now().minusDays(1))
        assertNothingPosted()
        delete()
        assertTrue("second" !in next())

        edit("really edited", editedAt = OffsetDateTime.now())
        assertTrue("Nicht bekannt" in next())
    }

    @Test
    fun `without the intent only author and channel are shown`() = runBlocking<Unit> {
        enable(LogChannelType.MESSAGE)
        listener = listener(messageContent = false)

        create("")
        edit("", editedAt = OffsetDateTime.now())
        next().let { assertTrue("<@40>" in it && "Vorher" !in it && "Kein Text" !in it, it) }
        delete()
        next().let { assertTrue("<@40>" in it && "**Text:**" !in it, it) }
    }

    @Test
    fun `bots and log channels are left out`() = runBlocking<Unit> {
        enable(LogChannelType.MESSAGE)

        create("by a bot", bot = true)
        delete()
        create("in the log channel", channel = LOG)
        assertNothingPosted()
    }

    @Test
    fun `messages deleted at once are one message`() = runBlocking<Unit> {
        enable(LogChannelType.MESSAGE)
        create("spam")

        listener.process(mockk<MessageBulkDeleteEvent> {
            every { guild } returns server
            every { channel.idLong } returns 9L
            every { messageIds } returns listOf("100", "101")
        })

        next().let { assertTrue("spam" in it && "**Anzahl:** 2" in it, it) }
        assertNothingPosted()
    }

    @Test
    fun `reactions of members are logged`() = runBlocking<Unit> {
        enable(LogChannelType.MESSAGE)
        fun reaction(bot: Boolean) = mockk<MessageReactionAddEvent> {
            every { isFromGuild } returns true
            every { guild } returns server
            every { channel.idLong } returns 9L
            every { user } returns mockk { every { isBot } returns bot }
            every { userIdLong } returns 40L
            every { jumpUrl } returns "link"
            every { emoji.formatted } returns ":ok:"
        }

        listener.process(reaction(bot = true))
        listener.process(reaction(bot = false))

        assertTrue(":ok:" in next())
        assertNothingPosted()
    }

    @Test
    fun `nicknames go to the user channel`() = runBlocking<Unit> {
        enable(LogChannelType.USER)
        // There is no message channel.
        create("text")

        listener.process(mockk<GuildMemberUpdateNicknameEvent> {
            every { guild } returns server
            every { user.idLong } returns 40L
            every { oldNickname } returns null
            every { newNickname } returns "new name"
        })

        next().let { assertTrue("Nickname" in it && "Keiner" in it && "new name" in it, it) }
        assertNothingPosted()
    }

    @Test
    fun `nothing is logged without the feature`() = runBlocking<Unit> {
        enable(LogChannelType.MESSAGE, feature = GuildFeature.HONEYPOT)
        create("text")
        assertNothingPosted()
        // Other logs still find their channel.
        assertEquals(LOG, logging.getLogChannel(1L, LogChannelType.MESSAGE))
    }

    private companion object {
        const val LOG = 20L
    }
}
