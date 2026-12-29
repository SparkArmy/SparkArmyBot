package de.sparkarmy.service.moderation

import de.sparkarmy.database.entity.ModerationLogEntity
import de.sparkarmy.model.honeypot.LogSource
import de.sparkarmy.model.honeypot.ModerationAction
import de.sparkarmy.testDb
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Added: writing, reverting and listing moderation log entries. */
class ModerationServiceTest {

    private fun entry(guildId: Long = 1L, target: Long = 2L) = ModerationService.LogEntry(
        guildId, target, null, LogSource.HONEYPOT, ModerationAction.ROLE_ADD, 3L, "reason", null
    )

    private suspend fun ModerationService.allIds(guildId: Long = 1L) =
        listLogs(guildId, 50, includeReverted = true).map { it.id.value }

    @Test
    fun `logAction stores every entry, also repeated ones`() = runBlocking<Unit> {
        val service = ModerationService(testDb())
        service.logAction(entry())
        service.logAction(entry())

        val logs = service.listLogs(1L, 10, includeReverted = false)
        assertEquals(2, logs.size)
        val row: ModerationLogEntity = logs.first()
        assertEquals(ModerationAction.ROLE_ADD.ordinal, row.logActionType)
        assertEquals(LogSource.HONEYPOT.ordinal, row.logSource)
        assertEquals(3L, row.roleId)
    }

    @Test
    fun `logs are scoped to their guild`() = runBlocking<Unit> {
        val service = ModerationService(testDb())
        service.logAction(entry(guildId = 1L))
        val id = service.allIds().single()

        assertNotNull(service.findNotRevertedById(id, 1L))
        assertNull(service.findNotRevertedById(id, 2L))
        assertEquals(emptyList<Long>(), service.allIds(guildId = 2L))
    }

    @Test
    fun `markReverted hides only the reverted entry`() = runBlocking<Unit> {
        val service = ModerationService(testDb())
        service.logAction(entry(target = 2L))
        service.logAction(entry(target = 4L))
        val (first, second) = service.allIds().sorted()

        service.markReverted(first, 9L, "undo")

        assertNull(service.findNotRevertedById(first, 1L))
        assertNotNull(service.findNotRevertedById(second, 1L))
        assertEquals(listOf(second), service.listLogs(1L, 10, includeReverted = false).map { it.id.value })
        assertEquals(2, service.allIds().size)
    }
}
