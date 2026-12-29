package de.sparkarmy.jda.listener

import de.sparkarmy.jda.listener.AuditLogListener.DerivedAction
import de.sparkarmy.model.honeypot.ModerationAction
import io.mockk.every
import io.mockk.mockk
import net.dv8tion.jda.api.audit.ActionType
import net.dv8tion.jda.api.audit.AuditLogChange
import net.dv8tion.jda.api.audit.AuditLogEntry
import net.dv8tion.jda.api.audit.AuditLogKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.OffsetDateTime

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
    fun `removed timeouts and other member updates are ignored`() {
        val past = OffsetDateTime.now().minusMinutes(1).toString()
        listOf(
            entry(ActionType.MEMBER_UPDATE, AuditLogKey.MEMBER_TIME_OUT to past),
            entry(ActionType.MEMBER_UPDATE, AuditLogKey.MEMBER_TIME_OUT to null),
            entry(ActionType.MEMBER_UPDATE),
            entry(ActionType.CHANNEL_CREATE)
        ).forEach { assertEquals(emptyList<DerivedAction>(), AuditLogListener.deriveActions(it)) }
    }
}
