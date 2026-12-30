package de.sparkarmy.jda.interaction.slash.admin

import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.service.archive.ArchiveManager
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
import net.dv8tion.jda.api.entities.channel.ChannelType
import net.dv8tion.jda.api.entities.channel.concrete.Category
import net.dv8tion.jda.api.entities.channel.middleman.StandardGuildChannel
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

/**
 * Command: /archive
 *
 * Added: moves channels to an archive category, where they are read-only, and back.
 */
@Command
@BService
class ArchiveCommand(private val manager: ArchiveManager) : GuildApplicationCommandProvider {

    override fun declareGuildApplicationCommands(manager: GuildApplicationCommandManager) {
        val guildEntity = transaction {
            Guild.find { Guilds.id eq manager.guild.idLong }.firstOrNull()
        }
        if (guildEntity?.guildFeatures?.contains(GuildFeature.ARCHIVE) != true) return

        manager.ofSubcommands("archive") {
            userPermissions += Permission.ADMINISTRATOR
            subcommand("set-category", ::setCategory) {
                description = "Sets the category archived channels are moved to"
                option("category") { description = "Archive category" }
                customOption("localizationContext")
            }
            subcommand("channel", ::archive) {
                description = "Moves a channel to the archive and makes it read-only"
                option("channel") { description = "This channel by default" }
                customOption("localizationContext")
            }
            subcommand("restore", ::restore) {
                description = "Moves a channel back from the archive"
                option("channel") { description = "This channel by default" }
                customOption("localizationContext")
            }
        }
    }

    suspend fun setCategory(
        event: GuildSlashEvent,
        category: Category,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) = answer(event, localizationContext) {
        manager.setCategory(event.guild, category, event.user.idLong)?.key ?: "archive.category_set"
    }

    suspend fun archive(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        @ChannelTypes(ChannelType.TEXT, ChannelType.NEWS, ChannelType.FORUM) channel: StandardGuildChannel? = null
    ) = answer(event, localizationContext) {
        val target = channel ?: event.channel as? StandardGuildChannel
        if (target == null || target.type !in TYPES) "archive.wrong_type"
        else manager.archive(event.guild, target, event.user.idLong)?.key ?: "archive.archived"
    }

    suspend fun restore(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        @ChannelTypes(ChannelType.TEXT, ChannelType.NEWS, ChannelType.FORUM) channel: StandardGuildChannel? = null
    ) = answer(event, localizationContext) {
        val target = channel ?: event.channel as? StandardGuildChannel
        if (target == null) "archive.wrong_type"
        else {
            val result = manager.restore(event.guild, target, event.user.idLong)
            result.problem?.key ?: if (result.withoutCategory) "archive.restored_no_category" else "archive.restored"
        }
    }

    /** [action] returns the localization key of the answer. */
    private suspend fun answer(event: GuildSlashEvent, ctx: AppLocalizationContext, action: suspend () -> String) {
        // Discord limits how often a channel can be changed, so this may take longer than 3 seconds.
        val hook = event.deferReply(true).await()
        val key = if (event.member.hasPermission(Permission.ADMINISTRATOR)) action() else "archive.permission_denied"
        hook.sendMessage(ctx.localizeUser(key)).setEphemeral(true).await()
    }

    private companion object {
        val TYPES = setOf(ChannelType.TEXT, ChannelType.NEWS, ChannelType.FORUM)
    }
}
