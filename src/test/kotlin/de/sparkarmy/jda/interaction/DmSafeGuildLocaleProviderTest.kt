package de.sparkarmy.jda.interaction

import io.mockk.every
import io.mockk.mockk
import net.dv8tion.jda.api.interactions.DiscordLocale
import net.dv8tion.jda.api.interactions.Interaction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.Locale

/** Added: the locale lookup must not fail in DMs. */
class DmSafeGuildLocaleProviderTest {

    private fun interaction(fromGuild: Boolean) = mockk<Interaction> {
        every { isFromGuild } returns fromGuild
        every { userLocale } returns DiscordLocale.GERMAN
        // Like JDA, which throws outside of guilds.
        every { guildLocale } answers {
            check(fromGuild) { "This interaction did not happen in a guild" }
            DiscordLocale.FRENCH
        }
    }

    @Test
    fun `uses the guild locale and falls back to the user locale in DMs`() {
        val provider = DmSafeGuildLocaleProvider()
        assertEquals(Locale.FRENCH, provider.getLocale(interaction(fromGuild = true)))
        assertEquals(Locale.GERMAN, provider.getLocale(interaction(fromGuild = false)))
    }
}
