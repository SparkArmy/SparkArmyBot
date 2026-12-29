package de.sparkarmy.jda.listener

import de.sparkarmy.database.entity.Guild
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.LogChannelType
import de.sparkarmy.model.honeypot.HoneypotAction
import de.sparkarmy.service.honeypot.HoneypotService
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.moderation.ModerationService
import de.sparkarmy.service.persistence.PersistenceService
import de.sparkarmy.testDb
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.entities.UserSnowflake
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import net.dv8tion.jda.api.requests.restaction.AuditableRestAction
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.EnumSet
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

// Changed: announcements are sent in the background, their verifications wait with a timeout.
/** Exemptions, deletion of the message, announcement, and that only successful actions are logged. */
class HoneypotListenerTest {

    // Real services on H2: mockk cannot intercept final classes on this JDK.
    private val db = testDb()
    private val service = HoneypotService(db)
    private val moderation = ModerationService(db)
    private val logging = LoggingService(db)
    private val listener =
        HoneypotListener(service, moderation, PersistenceService(db), logging, LogMessageSender())

    /** Guild 1 with the honeypot feature and a honeypot in channel 10. */
    private suspend fun honeypot(
        action: HoneypotAction = HoneypotAction.BAN,
        timeout: Long? = null,
        exemptRoles: Set<Long> = emptySet()
    ) {
        db.doTransaction {
            Guild.new(1L) {
                guildName = "guild"
                guildOwner = 1L
                guildFeatures = EnumSet.of(GuildFeature.HONEYPOT)
            }
        }
        service.upsertConfig(
            HoneypotService.ConfigDto(1L, 10L, "content", null, action, null, timeout, "reason", exemptRoleIds = exemptRoles)
        )
    }

    private suspend fun logged() = moderation.listLogs(1L, 50, includeReverted = true).size

    private fun member(owner: Boolean = false, admin: Boolean = false) = mockk<Member> {
        every { isOwner } returns owner
        every { hasPermission(Permission.ADMINISTRATOR) } returns admin
    }

    private fun selfMember(canInteract: Boolean) = mockk<Member> {
        every { canInteract(any<Member>()) } returns canInteract
    }

    /** Added: a text channel the bot can write in; sending succeeds or fails. */
    private fun textChannel(id: Long, works: Boolean = true) = mockk<TextChannel> {
        val create = mockk<MessageCreateAction> {
            every { setAllowedMentions(any()) } returns this
            every { submit(true) } returns
                if (works) CompletableFuture.completedFuture(mockk<Message>())
                else CompletableFuture.failedFuture(IllegalStateException("cannot send"))
        }
        every { idLong } returns id
        every { canTalk() } returns true
        // Changed: announcements are containers; without the webhook permission the bot posts them.
        every { guild.idLong } returns 1L
        every { guild.selfMember.hasPermission(any<GuildChannel>(), Permission.MANAGE_WEBHOOKS) } returns false
        every { sendMessage(any<MessageCreateData>()) } returns create
    }

    private fun done() = banAction(CompletableFuture.completedFuture(null))

    private fun banAction(result: CompletableFuture<Void>) = mockk<AuditableRestAction<Void>> {
        every { reason(any()) } returns this
        every { submit(true) } returns result
    }

    private fun event(
        action: AuditableRestAction<Void>,
        bot: Boolean = false,
        admin: Boolean = false,
        delete: AuditableRestAction<Void> = done(),
        system: TextChannel? = null,
        channels: List<TextChannel> = emptyList(),
        roleIds: List<Long> = emptyList()
    ) =
        mockk<MessageReceivedEvent>(relaxed = true).also { event ->
            val target = member(admin = admin)
            // Added: roles and timeout of the member, deletion of the message, channels of the guild.
            val memberRoles = roleIds.map { id -> mockk<Role> { every { idLong } returns id } }
            every { target.roles } returns memberRoles
            every { target.timeoutFor(any<Duration>()) } returns action
            every { event.message.delete() } returns delete
            every { event.guild.systemChannel } returns system
            every { event.guild.textChannels } returns channels
            every { event.isFromGuild } returns true
            every { event.isWebhookMessage } returns false
            every { event.author.isBot } returns bot
            every { event.author.isSystem } returns false
            every { event.message.type.isSystem } returns false
            every { event.member } returns target
            every { event.guild.idLong } returns 1L
            every { event.channel.idLong } returns 10L
            every { event.guild.selfMember.canInteract(target) } returns true
            every { event.guild.ban(any<UserSnowflake>(), 1, TimeUnit.HOURS) } returns action
            every { event.author.idLong } returns 20L
            every { event.author.name } returns "writer"
        }

    @Test
    fun `owner, administrators and unreachable members are exempt`() {
        assertTrue(HoneypotListener.isExempt(member(owner = true), selfMember(true)))
        assertTrue(HoneypotListener.isExempt(member(admin = true), selfMember(true)))
        assertTrue(HoneypotListener.isExempt(member(), selfMember(false)))
        assertFalse(HoneypotListener.isExempt(member(), selfMember(true)))
    }

    @Test
    fun `a successful action is executed with its reason and logged`() = runBlocking<Unit> {
        val action = banAction(CompletableFuture.completedFuture(null))

        honeypot()

        listener.onMessageCreate(event(action))

        verify { action.reason("reason") }
        assertEquals(1, logged())
    }

    @Test
    fun `a failed action is not logged`() = runBlocking<Unit> {
        val action = banAction(CompletableFuture.failedFuture(IllegalStateException("missing permission")))

        honeypot()

        listener.onMessageCreate(event(action))

        verify { action.submit(true) }
        assertEquals(0, logged())
    }

    @Test
    fun `bots and administrators trigger nothing`() = runBlocking<Unit> {
        val action = banAction(CompletableFuture.completedFuture(null))

        honeypot()

        listener.onMessageCreate(event(action, bot = true))
        listener.onMessageCreate(event(action, admin = true))

        verify(exactly = 0) { action.submit(true) }
        assertEquals(0, logged())
    }

    // Added: everything below covers deletion, team roles and the fallback channel.

    @Test
    fun `a timeout deletes the message and is announced in the first text channel`() = runBlocking<Unit> {
        val action = done()
        val delete = done()
        val honeypotChannel = textChannel(10L)
        val first = textChannel(11L)
        val second = textChannel(12L)
        honeypot(HoneypotAction.TIMEOUT, timeout = 5)

        val event = event(action, delete = delete, channels = listOf(honeypotChannel, first, second))
        listener.onMessageCreate(event)

        verify(exactly = 1) { delete.submit(true) }
        verify(exactly = 1) { action.submit(true) }
        assertEquals(1, logged())
        verify(timeout = 5000, exactly = 1) { first.sendMessage(any<MessageCreateData>()) }
        // The honeypot itself is skipped although it is the first text channel.
        verify(exactly = 0) { honeypotChannel.sendMessage(any<MessageCreateData>()) }
        verify(exactly = 0) { second.sendMessage(any<MessageCreateData>()) }
    }

    @Test
    fun `a failed deletion does not prevent the action`() = runBlocking<Unit> {
        val action = done()
        val delete = banAction(CompletableFuture.failedFuture(IllegalStateException("missing permission")))
        honeypot()

        listener.onMessageCreate(event(action, delete = delete))

        verify(exactly = 1) { delete.submit(true) }
        verify(exactly = 1) { action.submit(true) }
        assertEquals(1, logged())
    }

    @Test
    fun `members with a team role trigger nothing, other roles do`() = runBlocking<Unit> {
        val action = done()
        val delete = done()
        honeypot(exemptRoles = setOf(5L))

        listener.onMessageCreate(event(action, delete = delete, roleIds = listOf(4L, 5L)))
        verify(exactly = 0) { delete.submit(true) }
        verify(exactly = 0) { action.submit(true) }
        assertEquals(0, logged())

        listener.onMessageCreate(event(action, delete = delete, roleIds = listOf(4L)))
        verify(exactly = 1) { delete.submit(true) }
        verify(exactly = 1) { action.submit(true) }
    }

    @Test
    fun `log only keeps the message but is announced`() = runBlocking<Unit> {
        val delete = done()
        val system = textChannel(11L)
        honeypot(HoneypotAction.LOG_ONLY)

        listener.onMessageCreate(event(done(), delete = delete, system = system))

        verify(exactly = 0) { delete.submit(true) }
        verify(timeout = 5000, exactly = 1) { system.sendMessage(any<MessageCreateData>()) }
        assertEquals(1, logged())
    }

    @Test
    fun `the moderation channel is preferred and a failed send moves on`() = runBlocking<Unit> {
        val configured = textChannel(20L)
        val broken = textChannel(20L, works = false)
        val system = textChannel(11L)
        honeypot()
        logging.setLogChannel(1L, 20L, LogChannelType.MODERATION)

        val preferred = event(done(), system = system)
        val preferredGuild = preferred.guild
        every {
            // MockK cannot infer the generic return type on its own.
            hint(GuildMessageChannel::class)
            preferredGuild.getChannelById(GuildMessageChannel::class.java, 20L)
        } returns configured
        listener.onMessageCreate(preferred)
        verify(timeout = 5000, exactly = 1) { configured.sendMessage(any<MessageCreateData>()) }
        verify(exactly = 0) { system.sendMessage(any<MessageCreateData>()) }

        val failing = event(done(), system = system)
        val failingGuild = failing.guild
        every {
            // MockK cannot infer the generic return type on its own.
            hint(GuildMessageChannel::class)
            failingGuild.getChannelById(GuildMessageChannel::class.java, 20L)
        } returns broken
        listener.onMessageCreate(failing)
        verify(timeout = 5000, exactly = 1) { broken.sendMessage(any<MessageCreateData>()) }
        verify(timeout = 5000, exactly = 1) { system.sendMessage(any<MessageCreateData>()) }
    }
}
