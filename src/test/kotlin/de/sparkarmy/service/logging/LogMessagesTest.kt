package de.sparkarmy.service.logging

import de.sparkarmy.model.honeypot.ModerationAction
import net.dv8tion.jda.api.components.container.Container
import net.dv8tion.jda.api.components.textdisplay.TextDisplay
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

/** Added: content and limits of the log containers. */
class LogMessagesTest {

    private fun text(message: MessageCreateData): String {
        assertTrue(message.isUsingComponentsV2)
        return (message.components.single() as Container).components
            .filterIsInstance<TextDisplay>().joinToString("\n") { it.content }
    }

    @Test
    fun `fields without a value are left out`() {
        val text = text(LogMessages.of(1L).catchZoneHit(1L, 2L, ModerationAction.BAN, null, null, "spam"))
        assertTrue("Catch-Zone ausgelöst" in text)
        assertTrue("<@1>" in text && "<#2>" in text && "**Grund:** spam" in text)
        assertFalse("Rolle" in text || "Dauer" in text)
    }

    @Test
    fun `many roles and a long reason stay below the limit`() {
        val ids = List(250) { 1_000_000_000_000_000_000L + it }
        val text = text(
            LogMessages.of(1L).moderationAction(null, 1L, 2L, ids, ids, null, "*".repeat(5000), Instant.now())
        )
        assertTrue(text.length <= Message.MAX_CONTENT_LENGTH_COMPONENT_V2) { "${text.length}" }
        assertTrue("und 225 weitere" in text)
    }

    @Test
    fun `text of users has no effect as markdown and stays on one line`() {
        assertEquals("\\*\\*a\\*\\* \\[b\\](c) \\<@1>", LogMessages.userText("**a**\n[b](c) <@1>"))
        assertEquals(null, LogMessages.userText("  \n "))
    }

    @Test
    fun `durations are split into days, hours and minutes`() {
        assertEquals("1 Tg. 1 Std. 1 Min.", LogMessages.of(1L).duration(1501))
        assertEquals("2 Std.", LogMessages.of(1L).duration(120))
    }
}
