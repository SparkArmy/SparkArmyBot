package de.sparkarmy.jda.interaction

import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.interaction.GuildLocaleProvider
import net.dv8tion.jda.api.interactions.Interaction
import java.util.Locale

/**
 * Added: BotCommands asks for the guild's locale before every handler with a localization context.
 * Its default implementation throws in DMs, so the appeal button there could never work.
 * Falls back to the user's locale, as there is no guild.
 */
@BService
class DmSafeGuildLocaleProvider : GuildLocaleProvider {
    override fun getLocale(interaction: Interaction): Locale =
        (if (interaction.isFromGuild) interaction.guildLocale else interaction.userLocale).toLocale()
}
