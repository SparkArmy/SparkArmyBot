package de.sparkarmy.localization

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Added: an update of BotCommands may bring new messages, which would silently be shown in English. */
class BotCommandsMessagesTest {

    private fun read(name: String): Map<String, String> {
        val json = checkNotNull(javaClass.getResourceAsStream("/bc_localization/$name.json")) { "$name is missing" }
            .use { ObjectMapper().readTree(it) }
        return json.properties().associate { it.key to it.value.asText() }
    }

    private fun placeholders(text: String) = Regex("\\{[^}]*}").findAll(text).map { it.value }.toSet()

    @Test
    fun `the german messages match those of BotCommands`() {
        val original = read("BotCommandsMessages-default").mapValues { placeholders(it.value) }
        val german = read("BotCommandsMessages_de").mapValues { placeholders(it.value) }
        assertEquals(original, german)
    }
}
