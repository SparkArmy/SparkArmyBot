package de.sparkarmy.jda.interaction.slash.admin

import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.LogChannelType
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.logging.MessageCache
import io.github.freya022.botcommands.api.commands.annotations.Command
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandManager
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandProvider
import io.github.freya022.botcommands.api.commands.application.slash.GuildSlashEvent
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.annotations.LocalizationBundle
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.freya022.botcommands.api.localization.context.replyLocalizedEphemeral
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

/**
 * Command: /logging
 *
 * Standalone, optional feature for mapping a guild to log channels, one per [LogChannelType].
 * Independent of the honeypot core and moderation log features.
 *
 * Only registered when the guild has the [GuildFeature.LOGGING] feature flag.
 */
@Command
@BService
class LoggingCommand(
    private val service: LoggingService,
    // Added: to be emptied when the message log is turned off.
    private val messageCache: MessageCache
) : GuildApplicationCommandProvider {

    override fun declareGuildApplicationCommands(manager: GuildApplicationCommandManager) {
        val guildEntity = transaction {
            Guild.find { Guilds.id eq manager.guild.idLong }.firstOrNull()
        }
        if (guildEntity?.guildFeatures?.contains(GuildFeature.LOGGING) != true) return

        manager.ofSubcommands("logging") {
            userPermissions += Permission.ADMINISTRATOR
            // Changed: typed "type" and "channel" options replace the channel modal, which could
            // only set the GENERAL type that nothing reads.
            subcommand("set-channel", ::setChannel) {
                option("type") {
                    description = "Kind of notifications"
                    usePredefinedChoices = true
                }
                option("channel") { description = "Target channel" }
                customOption("localizationContext")
            }
            subcommand("remove", ::remove) {
                option("type") {
                    description = "Kind of notifications"
                    usePredefinedChoices = true
                }
                customOption("localizationContext")
            }
        }
    }

    /**
     * Sets the log channel of one notification type for this guild.
     */
    suspend fun setChannel(
        event: GuildSlashEvent,
        type: LogChannelType,
        channel: GuildMessageChannel,
        // Changed: renamed from "ctx" to match customOption("localizationContext").
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        if (!event.member.hasPermission(Permission.ADMINISTRATOR)) {
            event.replyLocalizedEphemeral(localizationContext, "logging.permission_denied").queue()
            return
        }
        // Added: refuse channels the bot cannot post in.
        if (!channel.canTalk()) {
            event.replyLocalizedEphemeral(localizationContext, "logging.cannot_send").queue()
            return
        }

        service.setLogChannel(event.guild.idLong, channel.idLong, type)
        // Added: point out the missing permission, the bot then posts the messages itself.
        val key = if (LogMessageSender.canUseWebhook(channel)) "logging.channel_set" else "logging.channel_set_no_webhook"
        event.replyLocalizedEphemeral(localizationContext, key).queue()
    }

    /**
     * Removes the log channel mapping of one notification type for this guild.
     */
    suspend fun remove(
        event: GuildSlashEvent,
        type: LogChannelType,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        if (!event.member.hasPermission(Permission.ADMINISTRATOR)) {
            event.replyLocalizedEphemeral(localizationContext, "logging.permission_denied").queue()
            return
        }

        service.removeLogChannel(event.guild.idLong, type)
        // Added: without the log there is no reason to keep the messages any longer.
        if (type == LogChannelType.MESSAGE) messageCache.removeGuild(event.guild.idLong)
        event.replyLocalizedEphemeral(localizationContext, "logging.channel_removed").queue()
    }
}
