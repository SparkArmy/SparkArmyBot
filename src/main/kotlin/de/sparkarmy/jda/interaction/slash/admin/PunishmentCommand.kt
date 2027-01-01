package de.sparkarmy.jda.interaction.slash.admin

import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.entity.ModerationLogEntity
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.honeypot.ModerationAction
import de.sparkarmy.service.language.Texts
import de.sparkarmy.service.moderation.ModerationService
import de.sparkarmy.service.persistence.PersistenceService
import de.sparkarmy.service.punishment.DurationParser
import de.sparkarmy.service.punishment.PunishmentExecutor
import de.sparkarmy.service.punishment.PunishmentService
import dev.freya02.botcommands.jda.ktx.components.TextInput
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.commands.annotations.Command
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandManager
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandProvider
import io.github.freya022.botcommands.api.commands.application.slash.GuildSlashEvent
import io.github.freya022.botcommands.api.commands.application.slash.builder.SlashSubcommandBuilder
import io.github.freya022.botcommands.api.components.Button
import io.github.freya022.botcommands.api.components.Buttons
import io.github.freya022.botcommands.api.components.annotations.ComponentData
import io.github.freya022.botcommands.api.components.annotations.JDAButtonListener
import io.github.freya022.botcommands.api.components.event.ButtonEvent
import io.github.freya022.botcommands.api.core.entities.InputUser
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.annotations.LocalizationBundle
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.freya022.botcommands.api.localization.context.localizeUser
import io.github.freya022.botcommands.api.localization.context.replyLocalizedEphemeral
import io.github.freya022.botcommands.api.modals.ModalEvent
import io.github.freya022.botcommands.api.modals.Modals
import io.github.freya022.botcommands.api.modals.annotations.ModalData
import io.github.freya022.botcommands.api.modals.annotations.ModalHandler
import io.github.freya022.botcommands.api.modals.annotations.ModalInput
import io.github.freya022.botcommands.api.modals.create
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.textinput.TextInputStyle
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

private const val APPEAL = "Punishment: appeal"

/**
 * Command: /punishment
 *
 * Added: issues, forgives and deletes punishments, and handles appeals against them.
 *
 * Moderators need the Discord permission belonging to the action. The command itself is shown to
 * everyone who may time out members, admins can change that in the server settings.
 */
@Command
@BService
class PunishmentCommand(
    private val service: PunishmentService,
    private val executor: PunishmentExecutor,
    private val moderationService: ModerationService,
    private val persistenceService: PersistenceService,
    private val buttons: Buttons,
    private val modals: Modals
) : GuildApplicationCommandProvider {

    override fun declareGuildApplicationCommands(manager: GuildApplicationCommandManager) {
        val guildEntity = transaction {
            Guild.find { Guilds.id eq manager.guild.idLong }.firstOrNull()
        }
        if (guildEntity?.guildFeatures?.contains(GuildFeature.PUNISHMENT) != true) return

        manager.ofSubcommands("punishment") {
            userPermissions += Permission.MODERATE_MEMBERS
            subcommand("warn", ::warn) {
                description = "Warns a member"
                targetOptions()
            }
            subcommand("mute", ::mute) {
                description = "Gives a member the mute role"
                targetOptions()
                durationOption("Duration, e.g. 30m, 12h, 7d; permanent if left out")
            }
            subcommand("timeout", ::timeout) {
                description = "Times out a member"
                targetOptions()
                durationOption("Duration, e.g. 30m, 12h, 7d; at most 28d")
            }
            subcommand("kick", ::kick) {
                description = "Kicks a member"
                targetOptions()
            }
            subcommand("ban", ::ban) {
                description = "Bans a user permanently"
                targetOptions()
            }
            subcommand("tempban", ::tempban) {
                description = "Bans a user for some time"
                targetOptions()
                durationOption("Duration, e.g. 12h, 7d, 2w")
            }
            subcommand("forgive", ::forgive) {
                description = "Takes back a punishment"
                // Changed: a string, as Discord rejects user ids in number options (above 2^53).
                option("userId") { description = "ID of the punished user" }
                option("type") {
                    description = "Needed for kicks and role changes, or if several punishments are in force"
                    usePredefinedChoices = true
                }
                reasonOption()
                customOption("localizationContext")
            }
            subcommand("delete", ::delete) {
                description = "Deletes the entry of a finished punishment (administrators only)"
                entryOptions()
            }
            subcommand("setup", ::setup) {
                description = "Shows or changes the settings (administrators only)"
                option("warnRole") { description = "Role for warned members" }
                option("muteRole") { description = "Role for muted members" }
                option("appealChannel") { description = "Channel for appeals, not visible to everyone" }
                // Added: for bans, where the button cannot work.
                option("appealLink") {
                    description = "Link for appeals after a ban or kick, e.g. a form or an appeal server"
                    lengthRange(1..PunishmentService.MAX_LINK_LENGTH)
                }
                option("reset") { description = "Clear all settings first" }
                customOption("localizationContext")
            }
        }
    }

    private fun SlashSubcommandBuilder.targetOptions() {
        option("user") { description = "Who is punished" }
        option("reason") {
            description = "Reason, also sent to the user"
            lengthRange(1..PunishmentExecutor.MAX_REASON_LENGTH)
        }
        customOption("localizationContext")
    }

    private fun SlashSubcommandBuilder.durationOption(text: String) {
        option("duration") { description = text }
    }

    private fun SlashSubcommandBuilder.entryOptions() {
        // Changed: says that this is not the user id.
        option("id") { description = "Number of the punishment from /moderation-log list, not the user ID" }
        reasonOption()
        customOption("localizationContext")
    }

    private fun SlashSubcommandBuilder.reasonOption() {
        option("reason") {
            description = "Reason, shown in the log channel"
            lengthRange(1..PunishmentExecutor.MAX_REASON_LENGTH)
        }
    }

    suspend fun warn(
        event: GuildSlashEvent,
        user: InputUser,
        reason: String,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) = punish(event, localizationContext, user, reason, ModerationAction.WARN)

    suspend fun mute(
        event: GuildSlashEvent,
        user: InputUser,
        reason: String,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        duration: String? = null
    ) = punish(event, localizationContext, user, reason, ModerationAction.MUTE, duration)

    suspend fun timeout(
        event: GuildSlashEvent,
        user: InputUser,
        reason: String,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        duration: String
    ) = punish(event, localizationContext, user, reason, ModerationAction.TIMEOUT, duration)

    suspend fun kick(
        event: GuildSlashEvent,
        user: InputUser,
        reason: String,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) = punish(event, localizationContext, user, reason, ModerationAction.KICK)

    suspend fun ban(
        event: GuildSlashEvent,
        user: InputUser,
        reason: String,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) = punish(event, localizationContext, user, reason, ModerationAction.BAN)

    suspend fun tempban(
        event: GuildSlashEvent,
        user: InputUser,
        reason: String,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        duration: String
    ) = punish(event, localizationContext, user, reason, ModerationAction.TEMPBAN, duration)

    private suspend fun punish(
        event: GuildSlashEvent,
        ctx: AppLocalizationContext,
        user: InputUser,
        reason: String,
        action: ModerationAction,
        duration: String? = null
    ) {
        if (!checkPermission(event, ctx, PunishmentExecutor.requiredPermission(action))) return

        val minutes = duration?.let {
            DurationParser.parseMinutes(it) ?: run {
                event.replyLocalizedEphemeral(ctx, "punishment.invalid_duration").queue()
                return
            }
        }
        if (action == ModerationAction.TIMEOUT && minutes!! > PunishmentExecutor.MAX_TIMEOUT_MINUTES) {
            event.replyLocalizedEphemeral(ctx, "punishment.timeout_too_long").queue()
            return
        }

        // DM and action may take longer than Discord's 3 second reply window.
        val hook = event.deferReply(true).await()
        val result = executor.punish(
            PunishmentExecutor.Order(
                guild = event.guild,
                moderator = event.member,
                target = user,
                member = user.member,
                action = action,
                reason = reason,
                durationMinutes = minutes,
                channelId = event.channel.idLong
            ),
            { appealButton(it, event.guild.idLong) }
        )
        val text = when {
            result.problem != null -> ctx.localizeUser(result.problem.key)
            result.dmSent -> ctx.localizeUser("punishment.done", "id" to result.logId)
            else -> ctx.localizeUser("punishment.done_no_dm", "id" to result.logId)
        }
        hook.sendMessage(text).setEphemeral(true).queue()
    }

    /** Changed: looks up the punishment by the user's id instead of its own number. */
    suspend fun forgive(
        event: GuildSlashEvent,
        userId: String,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        type: ModerationAction? = null,
        reason: String? = null
    ) {
        val targetId = PunishmentService.parseUserId(userId) ?: run {
            event.replyLocalizedEphemeral(localizationContext, "punishment.invalid_user_id").queue()
            return
        }
        val rows = service.findForgivable(event.guild.idLong, targetId, type)
        if (rows.size > 1) {
            val types = rows.joinToString { moderationService.ordinalToAction(it.logActionType).choiceName }
            event.replyLocalizedEphemeral(localizationContext, "punishment.forgive_choose", "types" to types).queue()
            return
        }
        val row = rows.firstOrNull() ?: run {
            event.replyLocalizedEphemeral(localizationContext, "punishment.forgive_none").queue()
            return
        }
        val action = moderationService.ordinalToAction(row.logActionType)
        if (!checkPermission(event, localizationContext, PunishmentExecutor.requiredPermission(action))) return

        val hook = event.deferReply(true).await()
        val problem = executor.forgive(event.guild, event.member, row, reason)
        val key = when {
            problem != null -> problem.key
            // Changed: after a softban the user has to rejoin as well.
            action == ModerationAction.KICK || action == ModerationAction.SOFTBAN -> "punishment.forgiven_kick"
            else -> "punishment.forgiven"
        }
        // Changed: names what was taken back, as the moderator no longer picks the entry.
        val text = localizationContext.localizeUser(key, "id" to row.id.value, "type" to action.choiceName)
        hook.sendMessage(text).setEphemeral(true).queue()
    }

    suspend fun delete(
        event: GuildSlashEvent,
        id: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        reason: String? = null
    ) {
        if (!checkPermission(event, localizationContext, Permission.ADMINISTRATOR)) return
        val row = findEntry(event, localizationContext, id) ?: return
        val deleted = executor.delete(event.guild, event.user.idLong, row, reason)
        val key = if (deleted) "punishment.deleted" else "punishment.still_active"
        event.replyLocalizedEphemeral(localizationContext, key).queue()
    }

    /** Changes the given settings and keeps the others, then shows all of them. */
    suspend fun setup(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        warnRole: Role? = null,
        muteRole: Role? = null,
        appealChannel: GuildMessageChannel? = null,
        appealLink: String? = null,
        reset: Boolean? = null
    ) {
        if (!checkPermission(event, localizationContext, Permission.ADMINISTRATOR)) return
        val guild = event.guild

        val badRole = listOfNotNull(warnRole, muteRole)
            .any { it.isPublicRole || it.isManaged || !guild.selfMember.canInteract(it) }
        val problem = when {
            badRole -> "punishment.role_not_assignable"
            appealLink != null && !PunishmentService.isValidLink(appealLink) -> "punishment.appeal_link_invalid"
            appealChannel?.canTalk() == false -> "punishment.appeal_cannot_send"
            // Appeals are personal and only meant for the team.
            appealChannel != null && guild.publicRole.hasPermission(appealChannel, Permission.VIEW_CHANNEL) ->
                "punishment.appeal_channel_public"
            else -> null
        }
        if (problem != null) {
            event.replyLocalizedEphemeral(localizationContext, problem).queue()
            return
        }

        val old = if (reset == true) PunishmentService.Config() else service.getConfig(guild.idLong)
        val config = PunishmentService.Config(
            warnRoleId = warnRole?.idLong ?: old.warnRoleId,
            muteRoleId = muteRole?.idLong ?: old.muteRoleId,
            appealChannelId = appealChannel?.idLong ?: old.appealChannelId,
            appealLink = appealLink ?: old.appealLink
        )
        persistenceService.ensureGuild(guild.idLong)
        service.saveConfig(guild.idLong, config)

        val none = localizationContext.localizeUser("punishment.setup_none")
        val text = localizationContext.localizeUser(
            "punishment.setup_result",
            "warnRole" to (config.warnRoleId?.let { "<@&$it>" } ?: none),
            "muteRole" to (config.muteRoleId?.let { "<@&$it>" } ?: none),
            "appealChannel" to (config.appealChannelId?.let { "<#$it>" } ?: none),
            // The brackets keep Discord from showing a preview.
            "appealLink" to (config.appealLink?.let { "<$it>" } ?: none)
        )
        event.reply(text).setAllowedMentions(emptyList<Message.MentionType>()).setEphemeral(true).queue()
    }

    private fun checkPermission(event: GuildSlashEvent, ctx: AppLocalizationContext, permission: Permission): Boolean {
        if (event.member.hasPermission(permission)) return true
        event.replyLocalizedEphemeral(ctx, "punishment.permission_denied").queue()
        return false
    }

    private suspend fun findEntry(event: GuildSlashEvent, ctx: AppLocalizationContext, id: Long): ModerationLogEntity? {
        val row = service.find(id, event.guild.idLong)
        if (row == null) event.replyLocalizedEphemeral(ctx, "punishment.not_found").queue()
        return row
    }

    /** Works after a restart and without a time limit, the user may only see the DM much later. */
    private suspend fun appealButton(punishmentId: Long, guildId: Long): Button =
        buttons.primary(Texts.of(guildId)["button.appeal"]).persistent {
            bindTo(APPEAL, punishmentId)
            noTimeout()
        }

    /** Clicked in the DM about a punishment, so there is no guild in the event. */
    @JDAButtonListener(APPEAL)
    suspend fun onAppealButton(
        event: ButtonEvent,
        @ComponentData punishmentId: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val row = service.findForAppeal(punishmentId)
        appealProblem(row, event.user.idLong)?.let {
            event.reply(localizationContext.localizeUser(it)).setEphemeral(true).queue()
            return
        }
        val modal = modals.create(localizationContext.localizeUser("punishment.appeal_title")) {
            label(localizationContext.localizeUser("punishment.appeal_label")) {
                child = TextInput("text", TextInputStyle.PARAGRAPH, isRequired = true) { maxLength = MAX_APPEAL_LENGTH }
            }
            bindTo(APPEAL, punishmentId)
        }
        event.replyModal(modal).queue()
    }

    @ModalHandler(APPEAL)
    suspend fun onAppeal(
        event: ModalEvent,
        @ModalData punishmentId: Long,
        @ModalInput("text") text: String,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val hook = event.deferReply(true).await()
        val row = service.findForAppeal(punishmentId)
        val key = appealProblem(row, event.user.idLong) ?: submitAppeal(event, row!!, text)
        hook.sendMessage(localizationContext.localizeUser(key)).setEphemeral(true).queue()
    }

    private suspend fun submitAppeal(event: ModalEvent, row: ModerationLogEntity, text: String): String {
        val id = row.id.value
        // Marked before posting, so two modals opened at once cannot both be sent.
        if (!service.markAppealed(id)) return "punishment.appeal_already"

        // DMs arrive on the first shard, the server can be on another one.
        val guild = event.jda.shardManager?.getGuildById(row.guildId) ?: event.jda.getGuildById(row.guildId)
        if (guild == null || !executor.postAppeal(guild, row, text)) {
            service.clearAppealed(id)
            return "punishment.appeal_unavailable"
        }
        return "punishment.appeal_sent"
    }

    /** Localization key of the reason why [userId] cannot appeal, or null. */
    private fun appealProblem(row: ModerationLogEntity?, userId: Long): String? = when {
        row == null || row.targetUserId != userId -> "punishment.not_found"
        row.revertedAt != null -> "punishment.already_forgiven"
        row.appealedAt != null -> "punishment.appeal_already"
        else -> null
    }

    private companion object {
        const val MAX_APPEAL_LENGTH = 900
    }
}
