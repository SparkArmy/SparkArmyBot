package de.sparkarmy.jda.interaction.slash.admin

import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.honeypot.ModerationAction
import de.sparkarmy.service.moderation.ModerationService
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.commands.annotations.Command
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandManager
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandProvider
import io.github.freya022.botcommands.api.commands.application.slash.GuildSlashEvent
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.annotations.LocalizationBundle
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.freya022.botcommands.api.localization.context.replyLocalizedEphemeral
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.entities.UserSnowflake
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
            subcommand("undo", ::undo) {
                option("logId") { }
                customOption("localizationContext")
            }
            subcommand("list", ::list) {
                option("limit") { }
                option("filter") { }
                customOption("localizationContext")
            }
        }
    }

    // Changed in undo and list: the context parameter was named "ctx", which does not match
    // customOption("localizationContext") and made the command declaration fail.
    suspend fun undo(
        event: GuildSlashEvent,
        logId: String,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val id = logId.toLongOrNull() ?: run {
            event.replyLocalizedEphemeral(localizationContext, "moderationlog.invalid_id").queue()
            return
        }

        val row = service.findNotRevertedById(id, event.guild.idLong)
        if (row == null) {
            event.replyLocalizedEphemeral(localizationContext, "moderationlog.not_found_or_reverted").queue()
            return
        }

        val guild = event.guild
        val targetUserId = row.targetUserId
        val targetSnowflake = UserSnowflake.fromId(targetUserId)
        val targetMember = guild.getMember(targetSnowflake)
            ?: try {
                guild.retrieveMember(targetSnowflake).await()
            } catch (e: Exception) {
                null
            }

        val action = service.ordinalToAction(row.logActionType)
        val roleId = row.roleId

        val success = try {
            when (action) {
                ModerationAction.BAN -> {
                    guild.unban(targetSnowflake).await()
                    true
                }
                ModerationAction.TIMEOUT -> {
                    if (targetMember != null) {
                        targetMember.removeTimeout().await()
                        true
                    } else false
                }
                ModerationAction.KICK -> {
                    // A kick cannot be reversed through the Discord API; mark the log reverted instead.
                    true
                }
                ModerationAction.ROLE_ADD,
                ModerationAction.HONEYPOT_ROLE,
                ModerationAction.SPY_ROLE,
                ModerationAction.UNDERCOVER_ROLE -> {
                    roleId?.let { rid ->
                        val role = guild.getRoleById(rid)
                        if (targetMember != null && role != null) {
                            guild.removeRoleFromMember(targetMember, role).await()
                            true
                        } else false
                    } ?: false
                }
                ModerationAction.ROLE_REMOVE -> {
                    roleId?.let { rid ->
                        val role = guild.getRoleById(rid)
                        if (targetMember != null && role != null) {
                            guild.addRoleToMember(targetMember, role).await()
                            true
                        } else false
                    } ?: false
                }
                else -> false
            }
        } catch (e: Exception) {
            false
        }

        if (success) {
            service.markReverted(id, event.user.idLong, "Reverted via /moderation-log undo")
            event.replyLocalizedEphemeral(localizationContext, "moderationlog.reverted").queue()
        } else {
            event.replyLocalizedEphemeral(localizationContext, "moderationlog.revert_failed").queue()
        }
    }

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

        val lines = logs.map { row ->
            val action = service.ordinalToAction(row.logActionType)
            val executed = java.time.Instant.ofEpochMilli(row.executedAt).toString()
            val status = if (row.revertedAt != null) "REVERTED" else "ACTIVE"
            "#${row.id.value} $action target=${row.targetUserId} $executed [$status]"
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
