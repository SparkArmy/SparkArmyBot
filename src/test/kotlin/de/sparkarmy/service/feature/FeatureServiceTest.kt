package de.sparkarmy.service.feature

import de.sparkarmy.database.entity.Guild
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.GuildFeature.ARCHIVE
import de.sparkarmy.model.GuildFeature.FEEDBACK
import de.sparkarmy.model.GuildFeature.LEVELING
import de.sparkarmy.model.GuildFeature.LOGGING
import de.sparkarmy.model.LogChannelType
import de.sparkarmy.service.feature.FeatureService.Result
import de.sparkarmy.service.honeypot.HoneypotService
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.logging.MessageCache
import de.sparkarmy.testDb
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.EnumSet

/** Added: changing features while the bot is running, and how often that is possible. */
class FeatureServiceTest {

    private val db = testDb()
    private val logging = LoggingService(db)
    private val messages = MessageCache()
    private var time = Instant.parse("2026-12-30T12:00:00Z")
    private var updates = 0

    private fun service() = FeatureService(db, logging, HoneypotService(db), messages).also { it.now = { time } }
    private val service = service()

    private suspend fun guild(id: Long, vararg features: GuildFeature) = db.doTransaction {
        Guild.new(id) {
            guildName = "Test"
            guildOwner = 1
            guildFeatures = EnumSet.noneOf(GuildFeature::class.java).apply { addAll(features) }
        }
    }

    private suspend fun saved(id: Long = 1L) = db.doTransaction { Guild.findById(id)!!.guildFeatures!!.toSet() }

    private suspend fun release(shown: Set<GuildFeature>, wanted: Set<GuildFeature>, id: Long = 1L) =
        service.release(id, shown, wanted) { updates++; true }

    @Test
    fun `saves the features before the commands are updated and keeps hidden ones`() = runBlocking {
        guild(1, LEVELING, FEEDBACK)
        assertEquals(setOf(FEEDBACK), service.state(1).active)

        val result = service.release(1, setOf(FEEDBACK), setOf(ARCHIVE)) {
            assertEquals(setOf(LEVELING, ARCHIVE), saved())
            true
        }

        assertEquals(Result.RELEASED, result)
        assertEquals(setOf(LEVELING, ARCHIVE), saved())
        assertEquals(1, service.state(1).remaining)
    }

    @Test
    fun `allows two updates in 24 hours, for each server and also after a restart`() = runBlocking {
        guild(1)
        guild(2)
        val first = time
        assertEquals(Result.RELEASED, release(emptySet(), setOf(ARCHIVE)))
        time += Duration.ofHours(10)
        assertEquals(Result.RELEASED, release(setOf(ARCHIVE), emptySet()))

        assertEquals(Result.LIMIT_REACHED, release(emptySet(), setOf(FEEDBACK)))
        assertEquals(emptySet<GuildFeature>(), saved())
        assertEquals(2, updates)
        assertEquals(first + Duration.ofHours(24), service().state(1).nextAt)
        assertEquals(Result.RELEASED, release(emptySet(), setOf(FEEDBACK), id = 2))

        // The first one no longer counts, the second one still does.
        time = first + Duration.ofHours(24)
        assertEquals(1, service.state(1).remaining)
        assertNull(service.state(1).nextAt)
        assertEquals(Result.RELEASED, release(emptySet(), setOf(FEEDBACK)))
        assertEquals(Result.LIMIT_REACHED, release(setOf(FEEDBACK), emptySet()))
    }

    @Test
    fun `restores everything if Discord refuses, without counting it`() = runBlocking {
        guild(1, FEEDBACK)
        val refused = service.release(1, setOf(FEEDBACK), setOf(ARCHIVE)) { error("refused") }

        assertEquals(Result.FAILED, refused)
        assertEquals(setOf(FEEDBACK), saved())
        assertEquals(2, service.state(1).remaining)
        assertEquals(Result.RELEASED, release(setOf(FEEDBACK), setOf(ARCHIVE)))
    }

    @Test
    fun `refuses unchanged, outdated and simultaneous changes without counting them`() = runBlocking {
        guild(1, FEEDBACK)
        assertEquals(Result.UNCHANGED, release(setOf(FEEDBACK), setOf(FEEDBACK)))
        assertEquals(Result.OUTDATED, release(emptySet(), setOf(ARCHIVE)))
        assertEquals(0, updates)

        service.release(1, setOf(FEEDBACK), setOf(ARCHIVE)) {
            assertEquals(Result.BUSY, release(setOf(ARCHIVE), emptySet()))
            true
        }
        assertEquals(setOf(ARCHIVE), saved())
        assertEquals(1, service.state(1).remaining)
    }

    @Test
    fun `turning logging on or off takes effect at once`() = runBlocking {
        guild(1)
        logging.setLogChannel(1, 5, LogChannelType.MESSAGE)
        assertEquals(emptyMap<LogChannelType, Long>(), logging.getActiveChannels(1))

        release(emptySet(), setOf(LOGGING))
        assertEquals(mapOf(LogChannelType.MESSAGE to 5L), logging.getActiveChannels(1))

        messages.put(7, MessageCache.Entry(guildId = 1, authorId = 2, text = "text"))
        release(setOf(LOGGING), emptySet())
        assertEquals(emptyMap<LogChannelType, Long>(), logging.getActiveChannels(1))
        assertNull(messages.get(7))
    }
}
