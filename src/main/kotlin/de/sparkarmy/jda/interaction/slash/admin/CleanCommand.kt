package de.sparkarmy.jda.interaction.slash.admin

import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.jda.interaction.replyLines
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.service.clean.CleanManager
import de.sparkarmy.service.clean.CleanService
import dev.freya02.botcommands.jda.ktx.components.into
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.commands.annotations.Command
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandManager
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandProvider
import io.github.freya022.botcommands.api.commands.application.slash.GuildSlashEvent
import io.github.freya022.botcommands.api.commands.application.slash.annotations.ChannelTypes
import io.github.freya022.botcommands.api.components.Buttons
import io.github.freya022.botcommands.api.components.event.ButtonEvent
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.annotations.LocalizationBundle
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.freya022.botcommands.api.localization.context.localizeUser
import io.github.freya022.botcommands.api.localization.context.replyLocalizedEphemeral
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.entities.channel.ChannelType
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.utils.TimeFormat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.Instant
import kotlin.time.Duration.Companion.minutes

/**
 * Command: /clean
 *
 * Added: deletes the last messages of a channel, or empties channels regularly.
 */
@Command
@BService
class CleanCommand(
    private val manager: CleanManager,
    private val service: CleanService,
    private val buttons: Buttons
) : GuildApplicationCommandProvider {

    override fun declareGuildApplicationCommands(manager: GuildApplicationCommandManager) {
        val guildEntity = transaction {
            Guild.find { Guilds.id eq manager.guild.idLong }.firstOrNull()
        }
        if (guildEntity?.guildFeatures?.contains(GuildFeature.CLEAN) != true) return

        manager.ofSubcommands("clean") {
            // The schedules need an administrator, which is checked when they are used.
            userPermissions += Permission.MESSAGE_MANAGE
            subcommand("messages", ::messages) {
                description = "Deletes the last messages of this channel, pinned ones stay"
                option("count") {
                    description = "How many messages"
                    valueRange(1L..MAX_MESSAGES)
                }
                option("user") { description = "Only messages of this person" }
                option("days") {
                    description = "Only messages of the last days"
                    valueRange(1L..MAX_DAYS)
                }
                customOption("localizationContext")
            }
            subcommand("schedule-add", ::scheduleAdd) {
                description = "Empties a channel regularly, pinned messages stay (administrators only)"
                option("channel") { description = "Channel to empty" }
                option("days") {
                    description = "Every how many days"
                    valueRange(1L..MAX_DAYS)
                }
                customOption("localizationContext")
            }
            subcommand("schedule-list", ::scheduleList) {
                description = "Lists the channels which are emptied regularly (administrators only)"
                customOption("localizationContext")
            }
            subcommand("schedule-remove", ::scheduleRemove) {
                description = "Stops emptying a channel regularly (administrators only)"
                option("id") { description = "Number from /clean schedule-list" }
                customOption("localizationContext")
            }
        }
    }

    suspend fun messages(
        event: GuildSlashEvent,
        count: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        user: User? = null,
        days: Long? = null
    ) {
        // Old messages are deleted one by one, which takes a while.
        val hook = event.deferReply(true).await()
        val channel = event.channel as? GuildMessageChannel
        // Server admins can allow commands to people without this permission.
        val text = if (channel == null || !event.member.hasPermission(channel, Permission.MESSAGE_MANAGE)) {
            localizationContext.localizeUser("clean.permission_denied")
        } else {
            val result = manager.cleanMessages(
                event.guild, channel, count.toInt(), user?.idLong, days?.toInt(), event.user.idLong
            )
            val key = result.problem?.key ?: if (result.deleted < count) "clean.deleted_fewer" else "clean.deleted"
            localizationContext.localizeUser(key, "count" to result.deleted, "max" to count)
        }
        hook.sendMessage(text).setEphemeral(true).await()
    }

    /** Only asks, as deleted messages cannot be restored. */
    suspend fun scheduleAdd(
        event: GuildSlashEvent,
        @ChannelTypes(ChannelType.TEXT, ChannelType.NEWS) channel: GuildMessageChannel,
        days: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        if (!checkAdmin(event, localizationContext)) return
        val hook = event.deferReply(true).await()
        manager.checkSchedule(event.guild, channel)?.let {
            hook.sendMessage(problemText(localizationContext, it)).setEphemeral(true).await()
            return
        }

        val confirm = buttons.danger(localizationContext.localizeUser("clean.confirm_button")).ephemeral {
            singleUse = true
            // Below the 15 minutes in which the question can be edited.
            timeout(CONFIRM_TIMEOUT)
            bindTo { onConfirm(it, channel, days.toInt(), localizationContext) }
        }
        hook.sendMessage(
            localizationContext.localizeUser(
                "clean.confirm",
                "channel" to channel.asMention,
                "days" to days,
                "time" to TimeFormat.DATE_TIME_SHORT.format(manager.firstRun(days.toInt()))
            )
        ).setComponents(confirm.into()).setEphemeral(true).await()
    }

    private suspend fun onConfirm(event: ButtonEvent, channel: GuildMessageChannel, days: Int, ctx: AppLocalizationContext) {
        val guild = event.guild ?: return
        event.deferEdit().await()
        // The permission may be gone since the question was asked.
        val text = if (event.member?.hasPermission(Permission.ADMINISTRATOR) != true) {
            ctx.localizeUser("clean.admin_only")
        } else {
            manager.addSchedule(guild, channel, days, event.user.idLong)?.let { problemText(ctx, it) }
                ?: ctx.localizeUser("clean.schedule_saved", "channel" to channel.asMention, "days" to days)
        }
        // Replaces the question together with its button.
        event.hook.editOriginal(text).setComponents().await()
    }

    suspend fun scheduleList(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        if (!checkAdmin(event, localizationContext)) return
        val lines = service.list(event.guild.idLong).map {
            localizationContext.localizeUser(
                "clean.schedule_line",
                "id" to it.id,
                "channel" to "<#${it.channelId}>",
                "days" to it.intervalDays,
                "time" to TimeFormat.DATE_TIME_SHORT.format(Instant.ofEpochMilli(it.nextAt))
            )
        }
        event.replyLines(lines.ifEmpty { listOf(localizationContext.localizeUser("clean.schedule_none")) })
    }

    suspend fun scheduleRemove(
        event: GuildSlashEvent,
        id: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        if (!checkAdmin(event, localizationContext)) return
        val removed = manager.removeSchedule(event.guild, id, event.user.idLong)
        event.replyLocalizedEphemeral(localizationContext, if (removed) "clean.schedule_removed" else "clean.schedule_not_found").queue()
    }

    private fun checkAdmin(event: GuildSlashEvent, ctx: AppLocalizationContext): Boolean {
        if (event.member.hasPermission(Permission.ADMINISTRATOR)) return true
        event.replyLocalizedEphemeral(ctx, "clean.admin_only").queue()
        return false
    }

    private fun problemText(ctx: AppLocalizationContext, problem: CleanManager.Problem) =
        ctx.localizeUser(problem.key, "count" to 0, "max" to CleanManager.MAX_SCHEDULES)

    private companion object {
        const val MAX_MESSAGES = 100L
        const val MAX_DAYS = 30L
        val CONFIRM_TIMEOUT = 5.minutes
    }
}
