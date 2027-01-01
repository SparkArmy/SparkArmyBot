package de.sparkarmy.service.feedback

import de.sparkarmy.data.cache.UserCacheView
import de.sparkarmy.database.entity.FeedbackVoteEntity
import de.sparkarmy.model.feedback.FeedbackCategory
import de.sparkarmy.model.feedback.FeedbackStatus
import de.sparkarmy.service.archive.ArchiveService
import de.sparkarmy.service.archive.ArchiveService.SavedOverride
import de.sparkarmy.service.feedback.FeedbackManager.Problem
import de.sparkarmy.service.feedback.FeedbackService.Target
import de.sparkarmy.service.gdpr.GdprService
import de.sparkarmy.service.language.Texts
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.logging.MessageCache
import de.sparkarmy.service.persistence.PersistenceService
import de.sparkarmy.testDb
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.channel.concrete.ForumChannel
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.entities.channel.forums.ForumPost
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.managers.channel.concrete.ThreadChannelManager
import net.dv8tion.jda.api.requests.restaction.ForumPostAction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture

/** Added: feedback, votes, posting and erasure. */
class FeedbackTest {

    private val db = testDb()
    private val service = FeedbackService(db)
    private val channel = mockk<TextChannel> {
        every { idLong } returns CHANNEL
        every { canTalk() } returns true
    }
    private val sender = mockk<LogMessageSender> {
        coEvery { edit(any(), any(), any()) } returns true
    }
    private val manager = FeedbackManager(service, PersistenceService(db), LoggingService(db), sender)
    private val guild = mockk<Guild> {
        every { idLong } returns GUILD
        every { getGuildChannelById(CHANNEL) } returns channel
        every { hint(GuildMessageChannel::class); getChannelById(GuildMessageChannel::class.java, CHANNEL) } returns channel
    }
    private val member = mockk<Member> {
        every { idLong } returns AUTHOR
        every { user.name } returns "author"
    }

    private suspend fun create() = service.create(GUILD, FeedbackCategory.DISCORD, AUTHOR, "title", "text")
    private suspend fun votes(id: Long) = service.find(id, GUILD)!!.let { it.votesFor to it.votesAgainst }
    private suspend fun submit() = manager.submit(guild, FeedbackCategory.DISCORD, member, "title", "text") { emptyList() }
    private suspend fun target(channelId: Long = CHANNEL) =
        service.setTarget(Target(GUILD, FeedbackCategory.DISCORD, channelId, null))

    @Test
    fun `everyone has one vote, which can be changed and taken back until it is decided`() = runBlocking<Unit> {
        val id = create().id
        assertTrue(service.vote(id, 1L, true))
        assertTrue(service.vote(id, 2L, true))
        assertEquals(2 to 0, votes(id))
        service.vote(id, 1L, false)
        assertEquals(1 to 1, votes(id))
        service.vote(id, 1L, false)
        assertEquals(1 to 0, votes(id))
        // An odd number of clicks at once is one vote.
        List(5) { async { service.vote(id, 3L, true) } }.awaitAll()
        assertEquals(2 to 0, votes(id))

        service.setStatus(id, FeedbackStatus.IN_REVIEW, null)
        assertTrue(service.vote(id, 4L, true))
        service.setStatus(id, FeedbackStatus.REJECTED, "no")
        assertFalse(service.vote(id, 5L, true))
        assertEquals(3 to 0, votes(id))
        assertNull(service.find(id, 99L), "other servers must not see it")
    }

    @Test
    fun `a category has one channel`() = runBlocking<Unit> {
        target(5L)
        service.setTarget(Target(GUILD, FeedbackCategory.DISCORD, 6L, 7L))
        assertEquals(listOf(Target(GUILD, FeedbackCategory.DISCORD, 6L, 7L)), service.targets(GUILD))
        assertTrue(service.removeTarget(GUILD, FeedbackCategory.DISCORD))
        assertFalse(service.removeTarget(GUILD, FeedbackCategory.DISCORD))
    }

    @Test
    fun `only admins and the team role are the team`() {
        fun member(admin: Boolean, role: Long) = mockk<Member> {
            every { hasPermission(Permission.ADMINISTRATOR) } returns admin
            every { roles } returns listOf(mockk { every { idLong } returns role })
        }
        val target = Target(GUILD, FeedbackCategory.DISCORD, CHANNEL, 7L)
        assertTrue(FeedbackManager.isTeam(member(true, 0L), null))
        assertTrue(FeedbackManager.isTeam(member(false, 7L), target))
        assertFalse(FeedbackManager.isTeam(member(false, 8L), target))
        assertFalse(FeedbackManager.isTeam(member(false, 7L), target.copy(teamRoleId = null)))
    }

    @Test
    fun `feedback is posted, and only kept if that worked`() = runBlocking<Unit> {
        assertEquals(Problem.NO_CHANNEL, submit().problem)
        target()
        coEvery { sender.send(any(), any(), any()) } returns null
        assertEquals(Problem.FAILED, submit().problem)

        // The failed try does not count for the cooldown.
        coEvery { sender.send(any(), any(), any()) } returns
            LogMessageSender.Sent(channel, mockk<Message> { every { idLong } returns MESSAGE })
        assertEquals("https://discord.com/channels/$GUILD/$CHANNEL/$MESSAGE", submit().url)
        assertEquals(Problem.COOLDOWN, submit().problem)
    }

    @Test
    fun `feedback in a forum is a post, which loses its text and title after erasure`() = runBlocking<Unit> {
        val renamed = mockk<ThreadChannelManager> {
            every { setName(any()) } returns this
            every { setArchived(false) } returns this
            every { submit(true) } returns CompletableFuture.completedFuture(null)
        }
        val thread = mockk<ThreadChannel> {
            every { idLong } returns THREAD
            every { isArchived } returns true
            every { this@mockk.manager } returns renamed
        }
        val action = mockk<ForumPostAction> {
            every { setAllowedMentions(any()) } returns this
            every { setAutoArchiveDuration(any()) } returns this
            every { submit(true) } returns
                CompletableFuture.completedFuture(ForumPost(mockk<Message> { every { idLong } returns THREAD }, thread))
        }
        val forum = mockk<ForumChannel> {
            every { guild } returns this@FeedbackTest.guild
            every { isTagRequired } returns false
            every { createForumPost("title", any()) } returns action
        }
        every { guild.selfMember.hasPermission(forum, *anyVararg<Permission>()) } returns true
        every { guild.getGuildChannelById(FORUM) } returns forum
        every { hint(GuildMessageChannel::class); guild.getChannelById(GuildMessageChannel::class.java, THREAD) } returns thread
        target(FORUM)
        assertNull(submit().problem)

        manager.cleanErased(guild)
        verify(exactly = 0) { renamed.setName(any()) }
        GdprService(db, MessageCache(), UserCacheView(db)).eraseUserData(AUTHOR, GUILD)
        manager.cleanErased(guild)
        manager.cleanErased(guild)
        verify(exactly = 1) { renamed.setName(FeedbackMessages.erasedTitle(Texts.of(1L))) }
        coVerify(exactly = 1) { sender.edit(thread, THREAD, any()) }
    }

    @Test
    fun `erasing a user removes their text, votes and saved permissions, only on that server`() = runBlocking<Unit> {
        val persistence = PersistenceService(db)
        persistence.ensureUser(AUTHOR, "author")
        val own = create()
        service.setStatus(own.id, FeedbackStatus.ACCEPTED, "thanks, author")
        val other = service.create(GUILD, FeedbackCategory.DISCORD, 8L, "other", "text")
        val elsewhere = service.create(99L, FeedbackCategory.DISCORD, AUTHOR, "elsewhere", "text")
        service.vote(other.id, AUTHOR, true)
        service.vote(elsewhere.id, AUTHOR, true)
        val archive = ArchiveService(db)
        archive.save(ArchiveService.Archived(GUILD, 30L, null, listOf(SavedOverride(AUTHOR, 1L, 2L), SavedOverride(5L, 3L, 4L))))

        GdprService(db, MessageCache(), UserCacheView(db)).eraseUserData(AUTHOR, GUILD)

        val erased = service.find(own.id, GUILD)!!
        assertNull(erased.authorId)
        assertEquals("" to "", erased.title to erased.text)
        assertNull(erased.comment)
        assertEquals(0 to 0, votes(other.id))
        assertEquals("elsewhere", service.find(elsewhere.id, 99L)?.title)
        assertEquals(1, db.doTransaction { FeedbackVoteEntity.all().count() })
        assertEquals(listOf(SavedOverride(5L, 3L, 4L)), archive.find(30L)?.overrides)
    }

    private companion object {
        const val GUILD = 1L
        const val AUTHOR = 10L
        const val CHANNEL = 20L
        const val MESSAGE = 21L
        const val FORUM = 22L
        const val THREAD = 23L
    }
}
