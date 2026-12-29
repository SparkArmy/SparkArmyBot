package de.sparkarmy.service.punishment

import de.sparkarmy.database.entity.ModerationLogEntity
import de.sparkarmy.jda.listener.PunishmentListener
import de.sparkarmy.model.honeypot.ModerationAction
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.moderation.ModerationService
import de.sparkarmy.service.persistence.PersistenceService
import de.sparkarmy.service.punishment.PunishmentExecutor.Problem
import de.sparkarmy.testDb
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.entities.UserSnowflake
import net.dv8tion.jda.api.entities.channel.concrete.PrivateChannel
import net.dv8tion.jda.api.requests.restaction.AuditableRestAction
import net.dv8tion.jda.api.requests.restaction.CacheRestAction
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Added: carrying out, lifting and expiring punishments against a mocked server. */
class PunishmentExecutorTest {

    private val db = testDb()
    private val service = PunishmentService(db)
    private val moderation = ModerationService(db)
    private val executor =
        PunishmentExecutor(service, moderation, PersistenceService(db), LoggingService(db), LogMessageSender())

    private fun action(works: Boolean = true) = mockk<AuditableRestAction<Void>> {
        every { reason(any()) } returns this
        every { submit(true) } returns
            if (works) CompletableFuture.completedFuture(null)
            else CompletableFuture.failedFuture(IllegalStateException("rejected"))
    }

    private val deleteDm = action()
    private val dm = mockk<Message> { every { delete() } returns deleteDm }
    private val privateChannel = mockk<PrivateChannel> {
        val create = mockk<MessageCreateAction> { every { submit(true) } returns CompletableFuture.completedFuture(dm) }
        every { sendMessage(any<MessageCreateData>()) } returns create
    }
    private val target = mockk<User> {
        val open = mockk<CacheRestAction<PrivateChannel>> {
            every { submit(true) } returns CompletableFuture.completedFuture(privateChannel)
        }
        every { idLong } returns TARGET
        every { name } returns "target"
        every { openPrivateChannel() } returns open
    }
    private val member = mockk<Member> {
        every { idLong } returns TARGET
        every { isOwner } returns false
        every { hasPermission(Permission.ADMINISTRATOR) } returns false
    }
    private val moderator = mockk<Member> {
        every { idLong } returns MODERATOR
        every { isOwner } returns false
        every { user.name } returns "moderator"
        every { canInteract(any<Member>()) } returns true
        every { canInteract(any<Role>()) } returns true
    }
    private val role = mockk<Role> { every { idLong } returns ROLE }
    private val guild = mockk<Guild> {
        val lookup = mockk<CacheRestAction<Member>> {
            every { submit(true) } returns CompletableFuture.completedFuture(member)
        }
        every { idLong } returns GUILD
        every { name } returns "server"
        every { selfMember.idLong } returns 5L
        every { selfMember.canInteract(any<Member>()) } returns true
        every { selfMember.canInteract(any<Role>()) } returns true
        every { selfMember.hasPermission(any<Permission>()) } returns true
        every { getRoleById(ROLE) } returns role
        every { retrieveMember(any()) } returns lookup
        every { addRoleToMember(any(), role) } returns action()
        every { removeRoleFromMember(any(), role) } returns action()
        every { ban(any<UserSnowflake>(), 0, TimeUnit.SECONDS) } returns action()
        every { kick(any()) } returns action()
        every { unban(any()) } returns action()
    }

    private suspend fun punish(action: ModerationAction, minutes: Long? = null, member: Member? = this.member) =
        executor.punish(
            PunishmentExecutor.Order(guild, moderator, target, member, action, "reason", minutes, 9L)
        ) { error("no appeal channel is set") }

    private suspend fun row(id: Long) = service.find(id, GUILD)!!

    private suspend fun roles() = service.saveConfig(GUILD, PunishmentService.Config(ROLE, ROLE))

    /** Moves the end of a punishment into the past. */
    private suspend fun expire(id: Long) = db.doTransaction {
        ModerationLogEntity.findById(id)!!.expiresAt = 1L
    }

    @Test
    fun `the DM goes out before a ban and is deleted if the ban fails`() = runBlocking<Unit> {
        assertNull(punish(ModerationAction.BAN).problem)
        verifyOrder {
            privateChannel.sendMessage(any<MessageCreateData>())
            guild.ban(any<UserSnowflake>(), 0, TimeUnit.SECONDS)
        }

        every { guild.ban(any<UserSnowflake>(), 0, TimeUnit.SECONDS) } returns action(works = false)
        assertEquals(Problem.FAILED, punish(ModerationAction.BAN).problem)
        verify(exactly = 1) { dm.delete() }
        // The failed one left no entry and did not end the first one.
        assertEquals(1, service.findActive(GUILD, TARGET, PunishmentService.BANS).size)
    }

    @Test
    fun `nothing happens if the target is above the moderator`() = runBlocking<Unit> {
        every { moderator.canInteract(member) } returns false

        assertEquals(Problem.HIERARCHY, punish(ModerationAction.BAN).problem)

        verify(exactly = 0) { target.openPrivateChannel() }
        assertTrue(moderation.listLogs(GUILD, 10, includeReverted = true).isEmpty())
    }

    @Test
    fun `users who left can be banned but not muted, and get no DM`() = runBlocking<Unit> {
        roles()
        assertEquals(Problem.NOT_A_MEMBER, punish(ModerationAction.MUTE, member = null).problem)

        val ban = punish(ModerationAction.BAN, member = null)
        assertNull(ban.problem)
        assertFalse(ban.dmSent)
    }

    @Test
    fun `a mute needs a mute role`() = runBlocking<Unit> {
        assertEquals(Problem.NO_MUTE_ROLE, punish(ModerationAction.MUTE).problem)
    }

    @Test
    fun `an expired tempban is lifted once and followed by a warning`() = runBlocking<Unit> {
        roles()
        val id = punish(ModerationAction.TEMPBAN, 60).logId
        val listener = PunishmentListener(service, executor)

        listener.endDuePunishments { guild }
        verify(exactly = 0) { guild.unban(any()) }

        expire(id)
        listener.endDuePunishments { guild }
        listener.endDuePunishments { guild }
        verify(exactly = 1) { guild.unban(any()) }
        assertNotNull(row(id).endedAt)

        // The user comes back and gets the warn role.
        executor.restoreRoles(guild, TARGET)
        verify(exactly = 1) { guild.addRoleToMember(any(), role) }
    }

    @Test
    fun `a permanent ban replaces the tempban`() = runBlocking<Unit> {
        val tempban = punish(ModerationAction.TEMPBAN, 60).logId
        punish(ModerationAction.BAN)
        expire(tempban)

        PunishmentListener(service, executor).endDuePunishments { guild }

        verify(exactly = 0) { guild.unban(any()) }
    }

    @Test
    fun `a punishment that could not be lifted is not ended and cannot be deleted`() = runBlocking<Unit> {
        val id = punish(ModerationAction.TEMPBAN, 60).logId
        expire(id)
        every { guild.unban(any()) } returns action(works = false)

        PunishmentListener(service, executor).endDuePunishments { guild }

        assertNull(row(id).endedAt)
        assertFalse(executor.delete(guild, MODERATOR, row(id), null))
    }

    @Test
    fun `the warn role stays until the last warning is forgiven`() = runBlocking<Unit> {
        roles()
        val first = punish(ModerationAction.WARN).logId
        val second = punish(ModerationAction.WARN).logId

        assertNull(executor.forgive(guild, moderator, row(first), null))
        verify(exactly = 0) { guild.removeRoleFromMember(any(), role) }
        assertNull(executor.forgive(guild, moderator, row(second), null))
        verify(exactly = 1) { guild.removeRoleFromMember(any(), role) }

        // Only now it can be deleted, and no role comes back.
        assertTrue(executor.delete(guild, MODERATOR, row(first), null))
        executor.restoreRoles(guild, TARGET)
        verify(exactly = 2) { guild.addRoleToMember(any(), role) }
    }

    @Test
    fun `nobody forgives themselves or hands out roles above their own`() = runBlocking<Unit> {
        val removed = service.create(
            PunishmentService.NewPunishment(GUILD, TARGET, null, ModerationAction.ROLE_REMOVE, "reason", roleId = ROLE)
        )
        assertEquals(Problem.FORGIVE_SELF, executor.forgive(guild, member, removed, null))

        every { moderator.canInteract(role) } returns false
        assertEquals(Problem.HIERARCHY, executor.forgive(guild, moderator, removed, null))
        verify(exactly = 0) { guild.addRoleToMember(any(), any()) }
        assertNull(row(removed.id.value).revertedAt)
    }

    @Test
    fun `DMs about bans contain the link and never the button`() = runBlocking<Unit> {
        val sent = mutableListOf<MessageCreateData>()
        val create = privateChannel.sendMessage(mockk<MessageCreateData>())
        every { privateChannel.sendMessage(capture(sent)) } returns create
        fun lastDm() = sent.last().toData().toString()

        // The punish helper fails if the button is requested.
        service.saveConfig(GUILD, PunishmentService.Config(appealChannelId = 8L))
        assertTrue(punish(ModerationAction.BAN).dmSent)
        assertFalse("Einspruch" in lastDm())

        service.saveConfig(GUILD, PunishmentService.Config(appealChannelId = 8L, appealLink = LINK))
        assertTrue(punish(ModerationAction.TEMPBAN, 60).dmSent)
        assertTrue(LINK in lastDm())
        assertTrue(punish(ModerationAction.KICK).dmSent)
        assertTrue(LINK in lastDm())
    }

    @Test
    fun `only https links are accepted`() {
        assertTrue(PunishmentService.isValidLink(LINK))
        listOf("", "example.org", "http://example.org", "https://", "https://a b", "javascript:alert(1)")
            .forEach { assertFalse(PunishmentService.isValidLink(it), it) }
    }

    private suspend fun forgivable(type: ModerationAction? = null) =
        service.findForgivable(GUILD, TARGET, type).map { it.id.value }

    @Test
    fun `punishments to forgive are found by user`() = runBlocking<Unit> {
        roles()
        val kick = punish(ModerationAction.KICK).logId
        assertEquals(emptyList<Long>(), forgivable())
        assertEquals(listOf(kick), forgivable(ModerationAction.KICK))

        punish(ModerationAction.WARN)
        val warning = punish(ModerationAction.WARN).logId
        assertEquals(listOf(warning), forgivable())

        // Different types in force: the moderator has to choose.
        val ban = punish(ModerationAction.BAN).logId
        assertEquals(listOf(ban, warning), forgivable())
        assertEquals(listOf(warning), forgivable(ModerationAction.WARN))

        executor.forgive(guild, moderator, row(ban), null)
        assertEquals(listOf(warning), forgivable())
        assertEquals(emptyList<Long>(), service.findForgivable(2L, TARGET, null).map { it.id.value })
    }

    @Test
    fun `user ids are read from ids and mentions`() {
        assertEquals(890674837461278730L, PunishmentService.parseUserId(" 890674837461278730 "))
        assertEquals(890674837461278730L, PunishmentService.parseUserId("<@890674837461278730>"))
        listOf("", "12", "name", "99999999999999999999").forEach { assertNull(PunishmentService.parseUserId(it)) }
    }

    @Test
    fun `an appeal is possible once`() = runBlocking<Unit> {
        val id = punish(ModerationAction.BAN).logId
        assertTrue(service.markAppealed(id))
        assertFalse(service.markAppealed(id))
        service.clearAppealed(id)
        assertTrue(service.markAppealed(id))
    }

    private companion object {
        const val GUILD = 1L
        const val TARGET = 40L
        const val MODERATOR = 30L
        const val ROLE = 3L
        const val LINK = "https://example.org/appeal"
    }
}
