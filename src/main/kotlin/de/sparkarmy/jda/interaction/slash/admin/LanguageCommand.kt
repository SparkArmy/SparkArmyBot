package de.sparkarmy.jda.interaction.slash.admin

import de.sparkarmy.model.LanguageChoice
import de.sparkarmy.model.LogChannelType
import de.sparkarmy.service.language.LanguageService
import de.sparkarmy.service.language.Texts
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LogMessages
import de.sparkarmy.service.logging.LoggingService
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.commands.annotations.Command
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandManager
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandProvider
import io.github.freya022.botcommands.api.commands.application.slash.GuildSlashEvent
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.annotations.LocalizationBundle
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.freya022.botcommands.api.localization.context.localizeUser
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel

/**
 * Command: /language
 *
 * Added: shows or changes the language of everything several people can see. Without a choice it is
 * the preferred language of community servers. Others cannot set one in Discord, they get German.
 */
@Command
@BService
class LanguageCommand(
    private val service: LanguageService,
    private val loggingService: LoggingService,
    private val logMessageSender: LogMessageSender
) : GuildApplicationCommandProvider {

    override fun declareGuildApplicationCommands(manager: GuildApplicationCommandManager) {
        // Like /features independent of the features, as all of them have such texts.
        manager.slashCommand("language", function = ::language) {
            description = "Show or change the language of logs, tickets and other public messages"
            userPermissions += Permission.ADMINISTRATOR
            option("language") {
                description = "The new language"
                usePredefinedChoices = true
            }
            customOption("localizationContext")
        }
    }

    suspend fun language(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        language: LanguageChoice? = null
    ) {
        val hook = event.deferReply(true).await()
        val guild = event.guild
        val current = if (Texts.isChosen(guild.idLong)) Texts.languageOf(guild.idLong) else null
        val key = when {
            !event.member.hasPermission(Permission.ADMINISTRATOR) -> "language.permission_denied"
            language == null || language.language == current ->
                if (current == null) "language.current_automatic" else "language.current"
            else -> {
                service.setLanguage(guild.idLong, language.language)
                loggingService.getActiveChannels(guild.idLong)[LogChannelType.GENERAL]
                    ?.let { guild.getChannelById(GuildMessageChannel::class.java, it) }
                    ?.takeIf { it.canTalk() }
                    ?.let {
                        val message = LogMessages.of(guild.idLong).language(describe(guild.idLong), event.user.idLong)
                        logMessageSender.enqueue(listOf(it), message)
                    }
                "language.changed"
            }
        }
        hook.sendMessage(localizationContext.localizeUser(key, "language" to Texts.languageOf(guild.idLong).displayName))
            .setEphemeral(true).await()
    }

    private fun describe(guildId: Long): String {
        val name = Texts.languageOf(guildId).displayName
        return if (Texts.isChosen(guildId)) name else "$name (${Texts.of(guildId)["log.automatic"]})"
    }
}
