package de.sparkarmy.jda.listener

import de.sparkarmy.model.BotLanguage
import de.sparkarmy.service.language.Texts
import io.github.freya022.botcommands.api.core.annotations.BEventListener
import io.github.freya022.botcommands.api.core.annotations.BEventListener.RunMode
import io.github.freya022.botcommands.api.core.service.annotations.BService
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.events.guild.GuildJoinEvent
import net.dv8tion.jda.api.events.guild.GuildReadyEvent
import net.dv8tion.jda.api.events.guild.update.GuildUpdateFeaturesEvent
import net.dv8tion.jda.api.events.guild.update.GuildUpdateLocaleEvent
import net.dv8tion.jda.api.interactions.DiscordLocale

/** Added: keeps the preferred languages of community servers up to date for [Texts]. */
@BService
class LanguageListener {

    // Blocking, so it is known before other events of the server are handled.
    @BEventListener(mode = RunMode.BLOCKING)
    fun onReady(event: GuildReadyEvent) = update(event.guild)

    @BEventListener(mode = RunMode.BLOCKING)
    fun onJoin(event: GuildJoinEvent) = update(event.guild)

    @BEventListener(mode = RunMode.BLOCKING)
    fun onLocale(event: GuildUpdateLocaleEvent) = update(event.guild)

    /** The community features were turned on or off. */
    @BEventListener(mode = RunMode.BLOCKING)
    fun onFeatures(event: GuildUpdateFeaturesEvent) = update(event.guild)

    private fun update(guild: Guild) = Texts.setPreferred(guild.idLong, preferredLanguage(guild))

    internal companion object {
        /** Null without the community features: the language cannot be set then and is always English. */
        fun preferredLanguage(guild: Guild): BotLanguage? = when {
            "COMMUNITY" !in guild.features -> null
            guild.locale == DiscordLocale.GERMAN -> BotLanguage.GERMAN
            // Also for languages the bot does not speak.
            else -> BotLanguage.ENGLISH
        }
    }
}
