package de.sparkarmy.jda.interaction.slash.admin

import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.feedback.FeedbackCategory
import de.sparkarmy.service.feedback.FeedbackManager
import de.sparkarmy.service.feedback.FeedbackService
import de.sparkarmy.service.logging.LogMessages
import de.sparkarmy.service.persistence.PersistenceService
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.commands.annotations.Command
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandManager
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandProvider
import io.github.freya022.botcommands.api.commands.application.slash.GuildSlashEvent
import io.github.freya022.botcommands.api.commands.application.slash.annotations.ChannelTypes
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.annotations.LocalizationBundle
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.freya022.botcommands.api.localization.context.localizeUser
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.entities.channel.ChannelType
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

/**
 * Command: /feedback-channel
 *
 * Added: where `/feedback` is posted. A command of its own, as Discord only knows permissions for
 * whole commands and everyone may use `/feedback`.
 */
@Command
@BService
class FeedbackChannelCommand(
    private val service: FeedbackService,
    private val manager: FeedbackManager,
    private val persistenceService: PersistenceService
) : GuildApplicationCommandProvider {

    override fun declareGuildApplicationCommands(manager: GuildApplicationCommandManager) {
        val guildEntity = transaction {
            Guild.find { Guilds.id eq manager.guild.idLong }.firstOrNull()
        }
        if (guildEntity?.guildFeatures?.contains(GuildFeature.FEEDBACK) != true) return

        manager.ofSubcommands("feedback-channel") {
            userPermissions += Permission.ADMINISTRATOR
            subcommand("set", ::set) {
                description = "Sets where feedback of a category is posted"
                option("category") {
                    description = "What the feedback is about"
                    usePredefinedChoices = true
                }
                option("channel") { description = "Text channel, thread or forum" }
                option("teamRole") { description = "May set the status, besides admins" }
                customOption("localizationContext")
            }
            subcommand("remove", ::remove) {
                description = "Stops feedback of a category, posted feedback stays"
                option("category") {
                    description = "What the feedback is about"
                    usePredefinedChoices = true
                }
                customOption("localizationContext")
            }
            subcommand("list", ::list) {
                description = "Lists where feedback is posted"
                customOption("localizationContext")
            }
        }
    }

    suspend fun set(
        event: GuildSlashEvent,
        category: FeedbackCategory,
        @ChannelTypes(
            ChannelType.TEXT, ChannelType.FORUM, ChannelType.GUILD_PUBLIC_THREAD, ChannelType.GUILD_PRIVATE_THREAD
        ) channel: GuildChannel,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        teamRole: Role? = null
    ) = answer(event, localizationContext) {
        val problem = manager.checkChannel(channel)
        when {
            problem != null -> localizationContext.localizeUser(problem.key)
            teamRole?.isPublicRole == true -> localizationContext.localizeUser("feedback.role_everyone")
            else -> {
                persistenceService.ensureGuild(event.guild.idLong)
                service.setTarget(FeedbackService.Target(event.guild.idLong, category, channel.idLong, teamRole?.idLong))
                manager.postLog(
                    event.guild,
                    LogMessages.of(event.guild.idLong).feedbackChannel(category.displayName, channel.idLong, teamRole?.idLong, event.user.idLong)
                )
                localizationContext.localizeUser("feedback.channel_set")
            }
        }
    }

    suspend fun remove(
        event: GuildSlashEvent,
        category: FeedbackCategory,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) = answer(event, localizationContext) {
        val removed = service.removeTarget(event.guild.idLong, category)
        if (removed) {
            manager.postLog(event.guild, LogMessages.of(event.guild.idLong).feedbackChannel(category.displayName, null, null, event.user.idLong))
        }
        localizationContext.localizeUser(if (removed) "feedback.channel_removed" else "feedback.no_channel")
    }

    suspend fun list(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) = answer(event, localizationContext) {
        service.targets(event.guild.idLong).joinToString("\n") {
            "**${it.category.displayName}:** <#${it.channelId}>" + it.teamRoleId?.let { id -> " · <@&$id>" }.orEmpty()
        }.ifEmpty { localizationContext.localizeUser("feedback.list_empty") }
    }

    /** [action] returns the text of the answer. */
    private suspend fun answer(event: GuildSlashEvent, ctx: AppLocalizationContext, action: suspend () -> String) {
        val hook = event.deferReply(true).await()
        val text = if (event.member.hasPermission(Permission.ADMINISTRATOR)) action() else ctx.localizeUser("feedback.permission_denied")
        hook.sendMessage(text).setAllowedMentions(emptyList<Message.MentionType>()).setEphemeral(true).await()
    }
}
