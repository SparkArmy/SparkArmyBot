package de.sparkarmy.service.logging

import de.sparkarmy.createTestSchema
import de.sparkarmy.testDb
import de.sparkarmy.database.entity.GuildLogChannelEntity
import de.sparkarmy.database.table.GuildLogChannels
import de.sparkarmy.model.LogChannelType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import kotlinx.coroutines.runBlocking

class LoggingServiceTest {

    @Test
    fun `getLogChannel returns null when none configured (default GENERAL)`() = runBlockingTest {
        val db = testDb()
        db.createTestSchema()
        val service = LoggingService(db)

        assertNull(service.getLogChannel(1L))
        assertNull(service.getLogChannel(1L, LogChannelType.GDPR))
    }

    @Test
    fun `setGetRemoveDefaultToGeneralType`() = runBlockingTest {
        val db = testDb()
        db.createTestSchema()
        val service = LoggingService(db)

        service.setLogChannel(1L, 100L)
        assertEquals(100L, service.getLogChannel(1L))
        assertEquals(100L, service.getLogChannel(1L, LogChannelType.GENERAL))
        assertNull(service.getLogChannel(1L, LogChannelType.GDPR))

        service.removeLogChannel(1L)
        assertNull(service.getLogChannel(1L))
    }

    // Added: channels are cached, but changes by commands take effect at once.
    @Test
    fun `cached channels are reloaded after a change or the TTL`() = runBlockingTest {
        val db = testDb()
        val service = LoggingService(db)
        service.setLogChannel(1L, 100L)
        assertEquals(100L, service.getLogChannel(1L))

        // Another instance stands for a change directly in the database.
        LoggingService(db).setLogChannel(1L, 200L)
        assertEquals(100L, service.getLogChannel(1L))
        service.cacheTtl = kotlin.time.Duration.ZERO
        assertEquals(200L, service.getLogChannel(1L))
    }

    @Test
    fun `multiple types per guild are independent`() = runBlockingTest {
        val db = testDb()
        db.createTestSchema()
        val service = LoggingService(db)

        val guild = 7L
        service.setLogChannel(guild, 100L, LogChannelType.GENERAL)
        service.setLogChannel(guild, 200L, LogChannelType.GDPR)
        service.setLogChannel(guild, 300L, LogChannelType.MODERATION)

        assertEquals(100L, service.getLogChannel(guild, LogChannelType.GENERAL))
        assertEquals(200L, service.getLogChannel(guild, LogChannelType.GDPR))
        assertEquals(300L, service.getLogChannel(guild, LogChannelType.MODERATION))

        // Removing GDPR must not affect GENERAL or MODERATION.
        service.removeLogChannel(guild, LogChannelType.GDPR)
        assertNull(service.getLogChannel(guild, LogChannelType.GDPR))
        assertEquals(100L, service.getLogChannel(guild, LogChannelType.GENERAL))
        assertEquals(300L, service.getLogChannel(guild, LogChannelType.MODERATION))
    }

    @Test
    fun `setLogChannel overwrites existing row for the same guild and type`() = runBlockingTest {
        val db = testDb()
        db.createTestSchema()
        val service = LoggingService(db)

        service.setLogChannel(1L, 100L, LogChannelType.GDPR)
        service.setLogChannel(1L, 200L, LogChannelType.GDPR)

        // Only one GDPR row should exist for the guild.
        val rows = db.doTransaction {
            GuildLogChannelEntity.find {
                (GuildLogChannels.guildId eq 1L) and (GuildLogChannels.type eq LogChannelType.GDPR.ordinal)
            }.toList()
        }
        assertEquals(1, rows.size)
        assertEquals(200L, service.getLogChannel(1L, LogChannelType.GDPR))
    }

    private fun runBlockingTest(block: suspend () -> Unit) = runBlocking { block() }
}
