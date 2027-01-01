package de.sparkarmy.jda.listener

import de.sparkarmy.database.entity.Guild
import de.sparkarmy.jda.interaction.HoneypotUnbanButton
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.LogChannelType
import de.sparkarmy.model.honeypot.HoneypotAction
import de.sparkarmy.model.honeypot.ModerationAction
import de.sparkarmy.service.honeypot.HoneypotMessages
import de.sparkarmy.service.honeypot.HoneypotService
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.moderation.ModerationService
import de.sparkarmy.service.persistence.PersistenceService
import de.sparkarmy.testDb
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.entities.UserSnowflake
import net.dv8tion.jda.api.entities.channel.concrete.PrivateChannel
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import net.dv8tion.jda.api.requests.restaction.AuditableRestAction
import net.dv8tion.jda.api.requests.restaction.CacheRestAction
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
    // Added: announcements have to arrive even if the button cannot be created.
    private val unbanButton = mockk<HoneypotUnbanButton> {
        coEvery { create(any(), any()) } throws IllegalStateException("no button")
    }
    private val listener =
        HoneypotListener(
            service, moderation, PersistenceService(db), logging, LogMessageSender(), HoneypotMessages(service), unbanButton
        )

    /** Guild 1 with the honeypot feature and a honeypot in channel 10. */
    private suspend fun honeypot(
        action: HoneypotAction = HoneypotAction.BAN,
        timeout: Long? = null,
        exemptRoles: Set<Long> = emptySet(),
        notify: Boolean = false,
        invite: String? = null
    ) {
        db.doTransaction {
            Guild.new(1L) {
                guildName = "guild"
                guildOwner = 1L
                guildFeatures = EnumSet.of(GuildFeature.HONEYPOT)
            }
        }
        service.upsertConfig(
            HoneypotService.ConfigDto(1L, 10L, "content", null, action, null, timeout, "reason", exemptRoleIds = exemptRoles,
                notifyUser = notify, inviteLink = invite)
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

    // Added: softban, DM, counter and the button for bans.

    private suspend fun actions() = moderation.listLogs(1L, 50, includeReverted = true)
        .map { moderation.ordinalToAction(it.logActionType) }

    /** The DM of the member; [sent] collects the messages, [delete] is used if a DM is taken back. */
    private fun MessageReceivedEvent.acceptDms(
        sent: MutableList<MessageCreateData>, works: Boolean = true, delete: AuditableRestAction<Void> = done()
    ) {
        val message = mockk<Message> { every { delete() } returns delete }
        val create = mockk<MessageCreateAction> {
            every { submit(true) } returns
                if (works) CompletableFuture.completedFuture(message)
                else CompletableFuture.failedFuture(IllegalStateException("DMs are closed"))
        }
        val channel = mockk<PrivateChannel> { every { sendMessage(capture(sent)) } returns create }
        val open = mockk<CacheRestAction<PrivateChannel>> {
            every { submit(true) } returns CompletableFuture.completedFuture(channel)
        }
        every { author.openPrivateChannel() } returns open
        every { guild.name } returns "Testserver"
    }

    @Test
    fun `a softban bans, unbans and is logged as such`() = runBlocking<Unit> {
        val ban = done()
        val unban = done()
        honeypot(HoneypotAction.SOFTBAN)
        val event = event(ban)
        every { event.guild.unban(any<UserSnowflake>()) } returns unban

        listener.onMessageCreate(event)

        verifyOrder {
            ban.submit(true)
            unban.submit(true)
        }
        assertEquals(listOf(ModerationAction.SOFTBAN), actions())
        coVerify(exactly = 0) { unbanButton.create(any(), any()) }
    }

    @Test
    fun `a softban which cannot be lifted is logged as a ban with the button`() = runBlocking<Unit> {
        val unban = banAction(CompletableFuture.failedFuture(IllegalStateException("unavailable")))
        val system = textChannel(11L)
        honeypot(HoneypotAction.SOFTBAN)
        val event = event(done(), system = system)
        every { event.guild.unban(any<UserSnowflake>()) } returns unban

        listener.onMessageCreate(event)

        verify(exactly = 2) { unban.submit(true) }
        assertEquals(listOf(ModerationAction.BAN), actions())
        val id = moderation.listLogs(1L, 1, includeReverted = true).single().id.value
        coVerify(exactly = 1) { unbanButton.create(any(), id) }
        // Also without the button.
        verify(timeout = 5000, exactly = 1) { system.sendMessage(any<MessageCreateData>()) }
    }

    @Test
    fun `the DM goes out before the action and only offers the invite if it is useful`() = runBlocking<Unit> {
        val invite = "https://discord.gg/abc"
        val kick = done()
        val sent = mutableListOf<MessageCreateData>()
        honeypot(HoneypotAction.KICK, notify = true, invite = invite)
        val event = event(done())
        event.acceptDms(sent)
        every { event.guild.kick(any<UserSnowflake>()) } returns kick

        listener.onMessageCreate(event)

        verifyOrder {
            event.author.openPrivateChannel()
            kick.submit(true)
        }
        val text = sent.single().toData().toString()
        assertTrue("Testserver" in text && "reason" in text && invite in text)

        service.upsertConfig(service.getConfig(1L, 10L)!!.copy(action = HoneypotAction.BAN))
        listener.onMessageCreate(event)
        assertFalse(invite in sent.last().toData().toString())
        assertEquals(2, sent.size)
    }

    @Test
    fun `closed DMs do not prevent the action, a failed action takes the DM back`() = runBlocking<Unit> {
        val ban = done()
        honeypot(notify = true)
        val closed = event(ban)
        closed.acceptDms(mutableListOf(), works = false)
        listener.onMessageCreate(closed)
        verify(exactly = 1) { ban.submit(true) }
        assertEquals(1, logged())

        val delete = done()
        val failing = event(banAction(CompletableFuture.failedFuture(IllegalStateException("missing permission"))))
        failing.acceptDms(mutableListOf(), delete = delete)
        listener.onMessageCreate(failing)
        verify(exactly = 1) { delete.submit(true) }
        assertEquals(1, logged())
        // Only what worked is counted.
        assertEquals(1, service.getConfig(1L, 10L)?.hits)
    }

    @Test
    fun `secret roles and log only are not revealed by a DM`() = runBlocking<Unit> {
        val sent = mutableListOf<MessageCreateData>()
        honeypot(HoneypotAction.LOG_ONLY, notify = true)
        val event = event(done())
        event.acceptDms(sent)
        listener.onMessageCreate(event)

        val role = mockk<Role>()
        every { event.guild.getRoleById(5L) } returns role
        every { event.guild.addRoleToMember(any(), role) } returns done()
        service.upsertConfig(service.getConfig(1L, 10L)!!.copy(action = HoneypotAction.SPY_ROLE, roleId = 5L))
        listener.onMessageCreate(event)

        assertEquals(2, logged())
        assertEquals(emptyList<MessageCreateData>(), sent)
    }

    @Test
    fun `several messages at once are all deleted but punished once`() = runBlocking<Unit> {
        val pending = CompletableFuture<Void>()
        val ban = banAction(pending)
        val delete = done()
        honeypot()
        val event = event(ban, delete = delete)

        val all = List(3) { async(Dispatchers.Default) { listener.onMessageCreate(event) } }
        // The ban is not done before all messages arrived.
        verify(timeout = 5000, exactly = 3) { delete.submit(true) }
        verify(timeout = 5000) { ban.submit(true) }
        while (all.count { it.isCompleted } < 2) kotlinx.coroutines.delay(10)
        pending.complete(null)
        all.awaitAll()

        verify(exactly = 1) { ban.submit(true) }
        assertEquals(1, logged())
        assertEquals(1, service.getConfig(1L, 10L)?.hits)
    }
}
