package de.sparkarmy.jda.interaction.slash.admin

import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.model.DeletedUser
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.service.moderation.ModerationService
import io.github.freya022.botcommands.api.commands.annotations.Command
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandManager
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandProvider
import io.github.freya022.botcommands.api.commands.application.slash.GuildSlashEvent
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.annotations.LocalizationBundle
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.freya022.botcommands.api.localization.context.replyLocalizedEphemeral
import net.dv8tion.jda.api.Permission
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

const val MODERATION_LOG_LIST_LIMIT_DEFAULT = 10
const val MODERATION_LOG_LIST_LIMIT_MAX = 50

@Command
@BService
class ModerationLogCommand(private val service: ModerationService) : GuildApplicationCommandProvider {

    override fun declareGuildApplicationCommands(manager: GuildApplicationCommandManager) {
        val guildEntity = transaction {
            Guild.find { Guilds.id eq manager.guild.idLong }.firstOrNull()
        }
        if (guildEntity?.guildFeatures?.contains(GuildFeature.MODERATION_LOG) != true) return

        manager.ofSubcommands("moderation-log") {
            userPermissions += Permission.ADMINISTRATOR
            subcommand("list", ::list) {
                option("limit") { }
                option("filter") { }
                customOption("localizationContext")
            }
        }
    }

    // Changed: the context parameter was named "ctx", which does not match
    // customOption("localizationContext") and made the command declaration fail.
    // Changed: undo was removed, /punishment forgive takes back all actions listed here.
    suspend fun list(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        limit: String? = null,
        filter: String? = null
    ) {
        val parsedLimit = limit?.toIntOrNull()?.coerceIn(1, MODERATION_LOG_LIST_LIMIT_MAX)
            ?: MODERATION_LOG_LIST_LIMIT_DEFAULT
        val includeReverted = filter?.equals("all", ignoreCase = true) == true ||
            filter?.equals("reverted", ignoreCase = true) == true

        val logs = service.listLogs(event.guild.idLong, parsedLimit, includeReverted)

        // Added: shown instead of the id once the data of the user was erased.
        val erased = localizationContext.localizeUser("moderationlog.user_erased")
        val lines = logs.map { row ->
            val target = if (row.targetUserId == DeletedUser.ID) erased else row.targetUserId.toString()
            val action = service.ordinalToAction(row.logActionType)
            val executed = java.time.Instant.ofEpochMilli(row.executedAt).toString()
            // Added: punishments which expired or were lifted by hand.
            val status = when {
                row.revertedAt != null -> "REVERTED"
                row.endedAt != null -> "ENDED"
                else -> "ACTIVE"
            }
            "#${row.id.value} $action target=$target $executed [$status]"
        }

        val header = localizationContext.localizeUser("moderationlog.list_header")
        val body = if (lines.isEmpty()) {
            localizationContext.localizeUser("moderationlog.list_empty")
        } else {
            (listOf(header) + lines).joinToString("\n")
        }

        event.replyLocalizedEphemeral(localizationContext, "moderationlog.list_result", "list" to body).queue()
    }
}
