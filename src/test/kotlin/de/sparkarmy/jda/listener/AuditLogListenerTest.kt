package de.sparkarmy.jda.listener

import de.sparkarmy.jda.listener.AuditLogListener.DerivedAction
import de.sparkarmy.model.LogChannelType
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.database.entity.Guild as GuildEntity
import de.sparkarmy.service.feature.FeatureService
import de.sparkarmy.service.honeypot.HoneypotService
import de.sparkarmy.service.logging.MessageCache
import de.sparkarmy.model.honeypot.ModerationAction
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.moderation.ModerationService
import de.sparkarmy.service.persistence.PersistenceService
import de.sparkarmy.service.punishment.PunishmentService
import de.sparkarmy.testDb
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.audit.ActionType
import net.dv8tion.jda.api.audit.AuditLogChange
import net.dv8tion.jda.api.audit.AuditLogEntry
import net.dv8tion.jda.api.audit.AuditLogKey
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.events.guild.GuildAuditLogEntryCreateEvent
import net.dv8tion.jda.api.requests.restaction.CacheRestAction
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.BeforeEach
import java.time.OffsetDateTime
import java.util.EnumSet
import java.util.concurrent.CompletableFuture

/** Added: translation of audit log entries into moderation actions. */
class AuditLogListenerTest {

    private fun entry(type: ActionType, vararg changes: Pair<AuditLogKey, Any?>): AuditLogEntry {
        val entry = mockk<AuditLogEntry>()
        every { entry.type } returns type
        every { entry.timeCreated } returns OffsetDateTime.now()
        every { entry.getChangeByKey(any<AuditLogKey>()) } answers {
            val key = firstArg<AuditLogKey>()
            changes.firstOrNull { it.first == key }?.let { AuditLogChange(null, it.second, key.key) }
        }
        return entry
    }

    private fun roles(vararg ids: Long) = ids.map { mapOf("id" to it.toString(), "name" to "role") }

    @Test
    fun `role changes yield one action per role with its id`() {
        val derived = AuditLogListener.deriveActions(
            entry(
                ActionType.MEMBER_ROLE_UPDATE,
                AuditLogKey.MEMBER_ROLES_ADD to roles(1, 2),
                AuditLogKey.MEMBER_ROLES_REMOVE to roles(3)
            )
        )
        assertEquals(
            listOf(
                DerivedAction(ModerationAction.ROLE_ADD, roleId = 1),
                DerivedAction(ModerationAction.ROLE_ADD, roleId = 2),
                DerivedAction(ModerationAction.ROLE_REMOVE, roleId = 3)
            ),
            derived
        )
    }

    @Test
    fun `a timeout in the future is recorded with its duration`() {
        val until = OffsetDateTime.now().plusMinutes(10).toString()
        assertEquals(
            listOf(DerivedAction(ModerationAction.TIMEOUT, durationMinutes = 10)),
            AuditLogListener.deriveActions(entry(ActionType.MEMBER_UPDATE, AuditLogKey.MEMBER_TIME_OUT to until))
        )
    }

    @Test
    fun `removed timeouts are recorded, other member updates are ignored`() {
        // Changed: removed timeouts used to be ignored.
        val past = OffsetDateTime.now().minusMinutes(1).toString()
        listOf(past, null).forEach {
            assertEquals(
                listOf(DerivedAction(ModerationAction.TIMEOUT_REMOVE)),
                AuditLogListener.deriveActions(entry(ActionType.MEMBER_UPDATE, AuditLogKey.MEMBER_TIME_OUT to it))
            )
        }
        listOf(
            entry(ActionType.MEMBER_UPDATE),
            entry(ActionType.CHANNEL_CREATE)
        ).forEach { assertEquals(emptyList<DerivedAction>(), AuditLogListener.deriveActions(it)) }
    }

    // Added: everything below covers the announcement in the MODERATION channel.

    private val db = testDb()
    private val logging = LoggingService(db)
    private val moderation = ModerationService(db)
    private val punishments = PunishmentService(db)
    private val features = FeatureService(db, logging, HoneypotService(db), MessageCache())
    private val listener =
        AuditLogListener(moderation, PersistenceService(db), logging, LogMessageSender(), punishments, features)

    // Added: actions are only saved for servers with one of these features.
    private suspend fun features(vararg features: GuildFeature) = db.doTransaction {
        val guild = GuildEntity.findById(1L) ?: GuildEntity.new(1L) { guildName = "Test"; guildOwner = 1 }
        guild.guildFeatures = EnumSet.noneOf(GuildFeature::class.java).apply { addAll(features) }
    }

    @BeforeEach
    fun enable() = runBlocking { features(GuildFeature.MODERATION_LOG) }

    @Test
    fun `without a feature nothing is saved, but punishments still end`() = runBlocking<Unit> {
        features(GuildFeature.LOGGING)
        val channel = textChannel()
        logging.setLogChannel(1L, 20L, LogChannelType.MODERATION)
        val tempban = punish(ModerationAction.TEMPBAN)
        val before = logged()

        listener.onAuditLogEntryCreate(event(entry(ActionType.UNBAN), channel))

        assertEquals(before, logged())
        assertEquals(true, ended(tempban))
        verify(timeout = 5000, exactly = 1) { channel.sendMessage(any<MessageCreateData>()) }

        features(GuildFeature.PUNISHMENT)
        listener.onAuditLogEntryCreate(event(entry(ActionType.UNBAN), channel))
        assertEquals(before + 1, logged())
    }

    private suspend fun logged() = moderation.listLogs(1L, 50, includeReverted = true).size

    /** The configured channel; posting fails if [works] is false. */
    private fun textChannel(works: Boolean = true) = mockk<TextChannel> {
        val create = mockk<MessageCreateAction> {
            every { setAllowedMentions(any()) } returns this
            every { submit(true) } returns
                if (works) CompletableFuture.completedFuture(mockk<Message>())
                else CompletableFuture.failedFuture(IllegalStateException("cannot send"))
        }
        every { idLong } returns 20L
        every { canTalk() } returns true
        every { guild.idLong } returns 1L
        every { guild.selfMember.hasPermission(any<GuildChannel>(), Permission.MANAGE_WEBHOOKS) } returns false
        every { sendMessage(any<MessageCreateData>()) } returns create
    }

    private fun event(entry: AuditLogEntry, channel: TextChannel, bot: Boolean = false): GuildAuditLogEntryCreateEvent {
        every { entry.userIdLong } returns 30L
        every { entry.targetIdLong } returns 40L
        every { entry.reason } returns "reason"
        val executor = mockk<User> { every { isBot } returns bot }
        val lookup = mockk<CacheRestAction<User>> {
            every { submit(true) } returns CompletableFuture.completedFuture(executor)
        }
        val event = mockk<GuildAuditLogEntryCreateEvent>()
        val guild = mockk<Guild>()
        every { event.entry } returns entry
        every { event.guild } returns guild
        every { event.jda.selfUser.idLong } returns 5L
        every { event.jda.retrieveUserById(30L) } returns lookup
        every { guild.idLong } returns 1L
        every {
            // MockK cannot infer the generic return type on its own.
            hint(GuildMessageChannel::class)
            guild.getChannelById(GuildMessageChannel::class.java, 20L)
        } returns channel
        return event
    }

    private fun roleChange() = entry(
        ActionType.MEMBER_ROLE_UPDATE,
        AuditLogKey.MEMBER_ROLES_ADD to roles(1, 2),
        AuditLogKey.MEMBER_ROLES_REMOVE to roles(3)
    )

    @Test
    fun `several roles are saved one by one but announced together`() = runBlocking<Unit> {
        val channel = textChannel()
        logging.setLogChannel(1L, 20L, LogChannelType.MODERATION)

        listener.onAuditLogEntryCreate(event(roleChange(), channel))

        verify(timeout = 5000, exactly = 1) { channel.sendMessage(any<MessageCreateData>()) }
        assertEquals(3, logged())
    }

    @Test
    fun `role changes of bots are saved only, their bans are announced`() = runBlocking<Unit> {
        val channel = textChannel()
        logging.setLogChannel(1L, 20L, LogChannelType.MODERATION)

        listener.onAuditLogEntryCreate(event(roleChange(), channel, bot = true))
        listener.onAuditLogEntryCreate(event(entry(ActionType.BAN), channel, bot = true))

        // Messages of a channel are sent in order, so the role change would be the first of two.
        verify(timeout = 5000, exactly = 1) { channel.sendMessage(any<MessageCreateData>()) }
        assertEquals(4, logged())
    }

    @Test
    fun `without a configured channel nothing is announced`() = runBlocking<Unit> {
        val channel = textChannel()

        listener.onAuditLogEntryCreate(event(entry(ActionType.KICK), channel))

        assertEquals(1, logged())
        verify(exactly = 0) { channel.sendMessage(any<MessageCreateData>()) }
    }

    /** Added: a punishment of the user in [event]. */
    private suspend fun punish(action: ModerationAction, roleId: Long? = null) = punishments.create(
        PunishmentService.NewPunishment(1L, 40L, 30L, action, "reason", 60, roleId)
    ).id.value

    private suspend fun ended(id: Long) = punishments.find(id, 1L)!!.endedAt != null

    @Test
    fun `lifting a punishment by hand ends it`() = runBlocking<Unit> {
        val tempban = punish(ModerationAction.TEMPBAN)
        val timeout = punish(ModerationAction.TIMEOUT)
        val mute = punish(ModerationAction.MUTE, roleId = 3)
        val otherMute = punish(ModerationAction.MUTE, roleId = 4)

        listener.onAuditLogEntryCreate(event(entry(ActionType.UNBAN), textChannel()))
        assertEquals(listOf(true, false), listOf(ended(tempban), ended(timeout)))

        val removed = entry(ActionType.MEMBER_UPDATE, AuditLogKey.MEMBER_TIME_OUT to null)
        listener.onAuditLogEntryCreate(event(removed, textChannel()))
        listener.onAuditLogEntryCreate(event(roleChange(), textChannel()))
        assertEquals(listOf(true, true, false), listOf(ended(timeout), ended(mute), ended(otherMute)))
    }

    @Test
    fun `removing the warn role by hand ends all its warnings but keeps the entries`() = runBlocking<Unit> {
        val warnings = List(2) { punish(ModerationAction.WARN, roleId = 3) }
        val otherRole = punish(ModerationAction.WARN, roleId = 4)
        val before = logged()

        listener.onAuditLogEntryCreate(event(roleChange(), textChannel()))

        assertEquals(listOf(true, true, false), (warnings + otherRole).map { ended(it) })
        // Only these get their role back on rejoining.
        val active = punishments.findActive(1L, 40L, PunishmentService.WARNS).map { it.id.value }
        assertEquals(listOf(otherRole), active)
        // The warnings are still listed, next to the three role changes.
        assertEquals(before + 3, logged())
    }

    @Test
    fun `lifting a timeout by hand is saved and announced`() = runBlocking<Unit> {
        val channel = textChannel()
        logging.setLogChannel(1L, 20L, LogChannelType.MODERATION)

        listener.onAuditLogEntryCreate(
            event(entry(ActionType.MEMBER_UPDATE, AuditLogKey.MEMBER_TIME_OUT to null), channel)
        )

        verify(timeout = 5000, exactly = 1) { channel.sendMessage(any<MessageCreateData>()) }
        assertEquals(1, logged())
        // It is no punishment itself, so /punishment forgive does not offer it.
        assertEquals(0, punishments.findForgivable(1L, 40L, null).size)
    }

    @Test
    fun `a manual ban replaces the tempban and stays in force`() = runBlocking<Unit> {
        val tempban = punish(ModerationAction.TEMPBAN)

        listener.onAuditLogEntryCreate(event(entry(ActionType.BAN), textChannel()))

        assertEquals(true, ended(tempban))
        assertEquals(1, punishments.findActive(1L, 40L, PunishmentService.BANS).size)
    }

    @Test
    fun `a failed announcement keeps the log entry`() = runBlocking<Unit> {
        val channel = textChannel(works = false)
        logging.setLogChannel(1L, 20L, LogChannelType.MODERATION)

        listener.onAuditLogEntryCreate(event(entry(ActionType.BAN), channel))

        verify(timeout = 5000, exactly = 1) { channel.sendMessage(any<MessageCreateData>()) }
        assertEquals(1, logged())
    }
}
