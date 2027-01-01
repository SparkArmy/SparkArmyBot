package de.sparkarmy.config

import com.fasterxml.jackson.module.kotlin.readValue
import io.github.freya022.botcommands.api.core.utils.DefaultObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Added: existing config files with the removed `features` block must still load. */
class ConfigTest {

    @Test
    fun `a config with the removed features block is still readable`() {
        val config: Config = DefaultObjectMapper.mapper.readValue(
            """
            {
              "discord": {"clientId": "id", "token": "t", "secret": "s", "redirect": "r"},
              "database": {"host": "h", "database": "d", "schema": "s", "port": 5432, "username": "u", "password": "p"},
              "features": {"encryptionSecret": "x"}
            }
            """.trimIndent()
        )

        assertEquals("id", config.discord.clientId)
        // Added: existing files do not ask for the privileged intent.
        assertEquals(false, config.discord.messageContent)
        // Added: nobody gets /bot-status by default.
        assertEquals(null, config.discord.developerGuildId)
        // Added: YouTube and Twitch are optional.
        assertEquals(null, config.youtube)
        assertEquals(null, config.twitch)
    }
}
