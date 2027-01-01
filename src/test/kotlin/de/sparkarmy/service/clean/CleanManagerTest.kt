package de.sparkarmy.service.clean

import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.LogChannelType
import de.sparkarmy.service.archive.ArchiveService
import de.sparkarmy.service.clean.CleanManager.Problem
import de.sparkarmy.service.clean.CleanManager.Result
import de.sparkarmy.service.feature.FeatureService
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.logging.MessageCache
import de.sparkarmy.service.persistence.PersistenceService
import de.sparkarmy.testDb
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.components.selections.SelectMenu
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.MessageType
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import net.dv8tion.jda.api.requests.restaction.pagination.MessagePaginationAction
import net.dv8tion.jda.api.utils.TimeUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CompletableFuture

/** Added: deleting against a channel which behaves like one of Discord. */
class CleanManagerTest {

    private val db = testDb()
    private val service = CleanService(db)
    private val logging = LoggingService(db)
    private val cache = MessageCache()
    private var active = true
    private val features = mockk<FeatureService> { coEvery { isActive(GUILD, GuildFeature.CLEAN) } answers { active } }
    private var now: Instant = Instant.parse("2027-01-01T12:00:00Z")
    private val manager = CleanManager(service, features, PersistenceService(db), logging, LogMessageSender(), cache)
        .also { it.now = { now } }

    private var permitted = true
    private var broken = false
    private var messages = listOf<Message>()
    private val bulk = mutableListOf<Int>()
    private val singles = mutableListOf<Long>()
    /** Deleted by somebody else just before the bot does. */
    private val gone = mutableSetOf<Long>()

    private val guild = mockk<Guild> {
        every { idLong } returns GUILD
        every { selfMember.idLong } returns SELF
        every { selfMember.hasPermission(any<net.dv8tion.jda.api.entities.channel.middleman.GuildChannel>(), *anyVararg<Permission>()) } answers { permitted }
    }
    private val channel = mockk<TextChannel> {
        every { idLong } returns CHANNEL
        every { guild } returns this@CleanManagerTest.guild
        every { iterableHistory } answers { history() }
        every { deleteMessagesByIds(any()) } answers {
            val ids = firstArg<Collection<String>>().map { it.toLong() }.toSet()
            // What Discord refuses.
            check(ids.size in 2..100)
            check(ids.all { TimeUtil.getTimeCreated(it).toInstant().isAfter(now.minus(Duration.ofDays(14))) })
            mockk { every { submit(any()) } answers { bulk += ids.size; messages = messages.filter { it.idLong !in ids }; done() } }
        }
        every { deleteMessageById(any<Long>()) } answers {
            val id = firstArg<Long>()
            mockk {
                every { submit(any()) } answers {
                    if (id in gone) CompletableFuture.failedFuture(
                        mockk<ErrorResponseException>(relaxed = true) { every { errorResponse } returns ErrorResponse.UNKNOWN_MESSAGE }
                    ) else {
                        singles += id
                        messages = messages.filter { it.idLong != id }
                        done()
                    }
                }
            }
        }
    }

    init {
        every {
            hint(GuildMessageChannel::class)
            guild.getChannelById(GuildMessageChannel::class.java, CHANNEL)
        } returns channel
    }

    private fun done(): CompletableFuture<Void> = CompletableFuture.completedFuture(null)

    private fun history(): MessagePaginationAction {
        var before = Long.MAX_VALUE
        var count = 0
        return mockk {
            every { limit(any()) } answers { count = firstArg(); this@mockk }
            every { skipTo(any()) } answers { before = firstArg(); this@mockk }
            every { submit(any()) } answers {
                if (broken) CompletableFuture.failedFuture(IllegalStateException("rejected"))
                else CompletableFuture.completedFuture(messages.filter { it.idLong < before }.sortedByDescending { it.idLong }.take(count))
            }
        }
    }

    private var sequence = 0L

    private fun message(
        age: Duration, author: Long = USER, pinned: Boolean = false, type: MessageType = MessageType.DEFAULT, button: Button? = null
    ): Message {
        val id = TimeUtil.getDiscordTimestamp(now.minus(age).toEpochMilli()) + sequence++
        return mockk {
            every { idLong } returns id
            every { this@mockk.id } returns id.toString()
            every { this@mockk.author.idLong } returns author
            every { isPinned } returns pinned
            every { this@mockk.type } returns type
            every { timeCreated } returns TimeUtil.getTimeCreated(id).withOffsetSameInstant(ZoneOffset.UTC)
            every { componentTree } returns mockk {
                every { findAll(Button::class.java) } returns listOfNotNull(button)
                every { findAll(SelectMenu::class.java) } returns emptyList()
            }
        }
    }

    private fun write(count: Int, age: Duration, author: Long = USER) = List(count) { message(age, author) }.also { messages += it }

    private suspend fun clean(count: Int, author: Long? = null, days: Int? = null) =
        manager.cleanMessages(guild, channel, count, author, days, ADMIN)

    private suspend fun runDue() = manager.runDue { id -> guild.takeIf { id == GUILD } }

    @Test
    fun `deletes only the newest messages`() = runBlocking<Unit> {
        val old = write(5, Duration.ofHours(2))
        write(3, Duration.ofHours(1))
        assertEquals(3, clean(3).deleted)
        assertEquals(old, messages)
        assertEquals(listOf(3), bulk)
        // Discord does not delete a single one together.
        assertEquals(1, clean(1).deleted)
        assertEquals(1, singles.size)
    }

    @Test
    fun `keeps pinned messages, those of Discord and the panels of the bot`() = runBlocking<Unit> {
        val kept = listOf(
            message(Duration.ofHours(1), pinned = true),
            message(Duration.ofHours(1), type = MessageType.RECIPIENT_ADD),
            message(Duration.ofHours(1), author = SELF, button = Button.primary("id", "label"))
        )
        messages = kept + message(Duration.ofHours(1), author = SELF, button = Button.link("https://example.org", "label")) +
            message(Duration.ofHours(1), button = Button.primary("id", "other bot")) + message(Duration.ofHours(1))
        assertEquals(Result(null, 3), clean(100))
        assertEquals(kept, messages)
    }

    @Test
    fun `can be limited to a person and to the last days`() = runBlocking<Unit> {
        write(2, Duration.ofDays(5))
        write(150, Duration.ofHours(3), author = 77L)
        write(2, Duration.ofHours(1))
        // Also finds those behind many others.
        assertEquals(2, clean(100, USER, days = 2).deleted)
        assertEquals(2, clean(100, USER).deleted)
        assertEquals(150, messages.size)
        assertEquals(0, clean(100, USER).deleted)
    }

    @Test
    fun `old messages are deleted one by one and not logged one by one`() = runBlocking<Unit> {
        val old = write(3, Duration.ofDays(20))
        write(2, Duration.ofDays(1))
        gone += old[0].idLong
        assertEquals(4, clean(100).deleted)
        assertEquals(listOf(2), bulk)
        assertEquals(2, singles.size)
        assertTrue(cache.isDeletionIgnored(old[1].idLong))
        assertFalse(cache.isDeletionIgnored(old[1].idLong))
    }

    @Test
    fun `tells what went wrong`() = runBlocking<Unit> {
        write(2, Duration.ofHours(1))
        broken = true
        assertEquals(Problem.FAILED, clean(2).problem)
        broken = false
        permitted = false
        assertEquals(Problem.BOT_PERMISSIONS, clean(2).problem)
        assertEquals(Problem.BOT_PERMISSIONS, manager.addSchedule(guild, channel, 1, ADMIN))
        permitted = true
        // The channel is free again after a failure.
        assertEquals(2, clean(2).deleted)
    }

    @Test
    fun `a schedule only deletes what was written before it was due`() = runBlocking<Unit> {
        assertNull(manager.addSchedule(guild, channel, 7, ADMIN))
        val start = now
        write(150, Duration.ZERO)
        runDue()
        assertEquals(150, messages.size)

        // The bot was offline for a while.
        now = start.plus(Duration.ofDays(16))
        val late = write(3, Duration.ofDays(2))
        runDue()
        assertEquals(late, messages)
        // At the usual time of day.
        assertEquals(start.plus(Duration.ofDays(21)).toEpochMilli(), service.list(GUILD).single().nextAt)
    }

    @Test
    fun `a large channel takes several runs`() = runBlocking<Unit> {
        manager.addSchedule(guild, channel, 1, ADMIN)
        write(CleanManager.MAX_OLD_PER_RUN + 50, Duration.ofDays(30))
        now = now.plus(Duration.ofDays(1))
        val due = service.list(GUILD).single().nextAt
        runDue()
        assertEquals(50, messages.size)
        assertEquals(due, service.list(GUILD).single().nextAt)

        now = now.plusSeconds(600)
        val new = write(1, Duration.ZERO)
        runDue()
        assertEquals(new, messages)
        assertTrue(service.list(GUILD).single().nextAt > now.toEpochMilli())
    }

    @Test
    fun `nothing is deleted while the feature is off or the channel is needed for logs`() = runBlocking<Unit> {
        manager.addSchedule(guild, channel, 1, ADMIN)
        write(5, Duration.ZERO)
        active = false
        now = now.plus(Duration.ofDays(1))
        runDue()
        active = true
        runDue()
        assertEquals(5, messages.size)

        logging.setLogChannel(GUILD, CHANNEL, LogChannelType.MESSAGE)
        now = now.plus(Duration.ofDays(1))
        runDue()
        assertEquals(5, messages.size)
        assertEquals(Problem.PROTECTED, manager.addSchedule(guild, channel, 1, ADMIN))
    }

    @Test
    fun `archived channels cannot be emptied regularly`() = runBlocking<Unit> {
        assertFalse(service.isProtected(GUILD, CHANNEL))
        ArchiveService(db).save(ArchiveService.Archived(GUILD, CHANNEL, null, emptyList()))
        assertTrue(service.isProtected(GUILD, CHANNEL))
    }

    @Test
    fun `each channel has one schedule, which only its server can remove`() = runBlocking<Unit> {
        manager.addSchedule(guild, channel, 1, ADMIN)
        manager.addSchedule(guild, channel, 3, ADMIN)
        val schedule = service.list(GUILD).single()
        assertEquals(3, schedule.intervalDays)
        assertNull(service.remove(schedule.id, 999L))
        assertTrue(manager.removeSchedule(guild, schedule.id, ADMIN))
        assertFalse(manager.removeSchedule(guild, schedule.id, ADMIN))

        manager.addSchedule(guild, channel, 1, ADMIN)
        service.removeChannel(CHANNEL)
        assertEquals(0, service.list(GUILD).size)
    }

    private companion object {
        const val GUILD = 1L
        const val CHANNEL = 2L
        const val SELF = 3L
        const val USER = 4L
        const val ADMIN = 5L
    }
}
