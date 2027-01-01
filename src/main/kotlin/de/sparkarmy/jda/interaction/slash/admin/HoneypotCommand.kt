package de.sparkarmy.jda.interaction.slash.admin

import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.jda.interaction.replyLines
import de.sparkarmy.service.honeypot.HoneypotMessages
import de.sparkarmy.service.honeypot.HoneypotService
import de.sparkarmy.service.persistence.PersistenceService
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.honeypot.HoneypotAction
import dev.freya02.botcommands.jda.ktx.components.TextInput
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.commands.annotations.Command
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandManager
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandProvider
import io.github.freya022.botcommands.api.commands.application.slash.GuildSlashEvent
import io.github.freya022.botcommands.api.commands.application.slash.builder.SlashSubcommandBuilder
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.annotations.LocalizationBundle
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.freya022.botcommands.api.localization.context.replyLocalizedEphemeral
import io.github.freya022.botcommands.api.modals.Modal
import io.github.freya022.botcommands.api.modals.ModalEvent
import io.github.freya022.botcommands.api.modals.Modals
import io.github.freya022.botcommands.api.modals.annotations.ModalData
import io.github.freya022.botcommands.api.modals.annotations.ModalHandler
import io.github.freya022.botcommands.api.modals.annotations.ModalInput
import io.github.freya022.botcommands.api.modals.create
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.selections.EntitySelectMenu
import net.dv8tion.jda.api.components.textinput.TextInputStyle
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

private val logger = KotlinLogging.logger {}

/**
 * Command: /catch-zone
 *
 * Changed: renamed from /honeypot. Users only see "catch zone", the code keeps the name honeypot.
 *
 * Manages honeypot channels. Channel, action, role and timeout are typed slash options;
 * message text, image URL, reason and exempt team roles are entered in a modal.
 */
@Command
@BService
class HoneypotCommand(
    private val service: HoneypotService,
    // Added: posts and changes the message in the channel.
    private val messages: HoneypotMessages,
    private val persistenceService: PersistenceService,
    private val modals: Modals
) : GuildApplicationCommandProvider {

    /** Values of the slash options, handed over to the modal handler. */
    data class PendingConfig(
        val channelId: Long,
        val action: HoneypotAction,
        val roleId: Long?,
        val timeoutMinutes: Long?,
        // Added: whether punished members get a DM.
        val notifyUser: Boolean,
        val isEdit: Boolean
    )

    override fun declareGuildApplicationCommands(manager: GuildApplicationCommandManager) {
        val guildEntity = transaction {
            Guild.find { Guilds.id eq manager.guild.idLong }.firstOrNull()
        }
        // Only register the command if the guild has the HONEYPOT feature enabled
        if (guildEntity?.guildFeatures?.contains(GuildFeature.HONEYPOT) != true) return

        // Changed: renamed from "honeypot".
        manager.ofSubcommands("catch-zone") {
            userPermissions += Permission.ADMINISTRATOR
            subcommand("create", ::create) {
                configOptions()
            }
            subcommand("disable", ::disable) {
                channelOption()
                customOption("localizationContext")
            }
            subcommand("delete", ::deleteConfig) {
                channelOption()
                customOption("localizationContext")
            }
            subcommand("list", ::listConfigs) {
                customOption("localizationContext")
            }
            subcommand("edit", ::edit) {
                configOptions()
            }
        }
    }

    private fun SlashSubcommandBuilder.channelOption() {
        // Changed: public name of the feature.
        option("channel") { description = "Catch zone channel" }
    }

    // Changed: channel, action, role and timeout moved from the modal (7 fields, Discord allows 5)
    // into typed slash options; required options have to be declared first.
    private fun SlashSubcommandBuilder.configOptions() {
        channelOption()
        option("action") {
            description = "What happens to whoever writes there"
            usePredefinedChoices = true
        }
        option("role") { description = "Role to assign (role actions only)" }
        option("timeout") {
            description = "Timeout in minutes (TIMEOUT only)"
            valueRange(1L..HoneypotService.MAX_TIMEOUT_MINUTES)
        }
        // Added: on by default, editing keeps the setting if it is left out.
        option("dm") { description = "Tell members by DM why they were banned, kicked or timed out (default: yes)" }
        customOption("localizationContext")
    }

    private fun isAdmin(member: net.dv8tion.jda.api.entities.Member?): Boolean =
        member?.hasPermission(Permission.ADMINISTRATOR) == true

    // Changed: only the free-text fields are left in the modal. When editing, they are pre-filled
    // with the stored values, and the pending options travel along as modal data.
    private fun configModal(
        localizationContext: AppLocalizationContext,
        // Added: needed to drop stored team roles which were deleted in the meantime.
        guild: net.dv8tion.jda.api.entities.Guild,
        pending: PendingConfig,
        current: HoneypotService.ConfigDto?
    ): Modal {
        val titleKey = if (pending.isEdit) "honeypot.edit_modal_title" else "honeypot.create_modal_title"
        return modals.create(localizationContext.localizeUser(titleKey)) {
            label(localizationContext.localizeUser("honeypot.label_content")) {
                child = TextInput("content", TextInputStyle.PARAGRAPH, isRequired = true) {
                    maxLength = HoneypotService.MAX_MESSAGE_LENGTH
                    current?.content?.takeIf { it.isNotBlank() }?.let { value = it }
                }
            }
            label(localizationContext.localizeUser("honeypot.label_image")) {
                child = TextInput("image_url", TextInputStyle.SHORT, isRequired = false, placeholder = "https://...") {
                    current?.imageUrl?.takeIf { it.isNotBlank() }?.let { value = it }
                }
            }
            label(localizationContext.localizeUser("honeypot.label_reason")) {
                child = TextInput("reason", TextInputStyle.SHORT, isRequired = false) {
                    maxLength = HoneypotService.MAX_REASON_LENGTH
                    current?.reason?.takeIf { it.isNotBlank() }?.let { value = it }
                }
            }
            // Added: optional team roles which may write in the channel without being punished.
            label(
                localizationContext.localizeUser("honeypot.label_exempt_roles"), -1, null,
                EntitySelectMenu.create("exempt_roles", EntitySelectMenu.SelectTarget.ROLE)
                    .setRequiredRange(1, EntitySelectMenu.OPTIONS_MAX_AMOUNT)
                    .setRequired(false)
                    .setDefaultValues(
                        current?.exemptRoleIds.orEmpty()
                            .filter { guild.getRoleById(it) != null }
                            .map { EntitySelectMenu.DefaultValue.role(it) }
                    )
                    .build()
            )
            // Added: for the DM, the fifth and last field Discord allows.
            label(localizationContext.localizeUser("honeypot.label_invite")) {
                child = TextInput("invite", TextInputStyle.SHORT, isRequired = false, placeholder = "https://discord.gg/...") {
                    current?.inviteLink?.let { value = it }
                }
            }
            bindTo("Honeypot: config", pending)
        }
    }

    suspend fun create(
        event: GuildSlashEvent,
        channel: GuildMessageChannel,
        action: HoneypotAction,
        role: Role? = null,
        timeout: Long? = null,
        dm: Boolean? = null,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) = openModal(event, localizationContext, channel, action, role, timeout, dm, isEdit = false)

    /**
     * Opens the configuration modal for the honeypot of an existing channel.
     * The stored configuration stays bound to that channel. Changed: the posted message is updated.
     */
    suspend fun edit(
        event: GuildSlashEvent,
        channel: GuildMessageChannel,
        action: HoneypotAction,
        role: Role? = null,
        timeout: Long? = null,
        dm: Boolean? = null,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) = openModal(event, localizationContext, channel, action, role, timeout, dm, isEdit = true)

    private suspend fun openModal(
        event: GuildSlashEvent,
        localizationContext: AppLocalizationContext,
        channel: GuildMessageChannel,
        action: HoneypotAction,
        role: Role?,
        timeout: Long?,
        dm: Boolean?,
        isEdit: Boolean
    ) {
        if (!isAdmin(event.member)) {
            event.replyLocalizedEphemeral(localizationContext, "honeypot.permission_denied").queue()
            return
        }

        // Added: reject invalid combinations before the admin types the whole message.
        HoneypotService.validateOptions(action, role?.idLong, timeout)?.let {
            event.replyLocalizedEphemeral(localizationContext, it.key).queue()
            return
        }
        // Added: a role the bot cannot assign would make every trigger fail.
        if (role != null && (role.isPublicRole || role.isManaged || !event.guild.selfMember.canInteract(role))) {
            event.replyLocalizedEphemeral(localizationContext, "honeypot.role_not_assignable").queue()
            return
        }

        val current = if (isEdit) service.getConfig(event.guild.idLong, channel.idLong) else null
        if (isEdit && current == null) {
            event.replyLocalizedEphemeral(localizationContext, "honeypot.not_configured").queue()
            return
        }

        val pending = PendingConfig(channel.idLong, action, role?.idLong, timeout, dm ?: current?.notifyUser ?: true, isEdit)
        event.replyModal(configModal(localizationContext, event.guild, pending, current)).queue()
    }

    /**
     * Handles submission of the honeypot creation/edit modal.
     *
     * Persists the configuration and, only when creating, sends the configured message to the
     * target channel. Afterwards the [de.sparkarmy.jda.listener.HoneypotListener] monitors it.
     */
    @ModalHandler("Honeypot: config")
    suspend fun onSubmit(
        event: ModalEvent,
        @ModalData pending: PendingConfig,
        @ModalInput("content") content: String,
        @ModalInput("image_url") imageUrl: String?,
        @ModalInput("reason") reason: String?,
        // Added: team roles, empty if nothing was selected.
        @ModalInput("exempt_roles") exemptRoles: List<Role>?,
        // Added: invite for the DM.
        @ModalInput("invite") invite: String?,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val guild = event.guild ?: return

        // Added: permissions may have changed while the modal was open.
        if (!isAdmin(event.member)) {
            event.replyLocalizedEphemeral(localizationContext, "honeypot.permission_denied").queue()
            return
        }

        val dto = HoneypotService.ConfigDto(
            guildId = guild.idLong,
            channelId = pending.channelId,
            content = content,
            imageUrl = imageUrl?.trim()?.takeIf { it.isNotEmpty() },
            action = pending.action,
            roleId = pending.roleId,
            timeoutMinutes = pending.timeoutMinutes,
            reason = reason?.takeIf { it.isNotBlank() },
            // Added: @everyone is dropped, it would make the honeypot pointless.
            exemptRoleIds = exemptRoles.orEmpty().filterNot { it.isPublicRole }.mapTo(linkedSetOf()) { it.idLong },
            notifyUser = pending.notifyUser,
            inviteLink = HoneypotService.normalizeInvite(invite)
        )
        // Added: validate role, timeout, message length and reason length before saving.
        HoneypotService.validate(dto)?.let {
            event.replyLocalizedEphemeral(localizationContext, it.key).queue()
            return
        }

        if (pending.isEdit) {
            // Changed: editing also updates the posted message, which may take longer than 3 seconds.
            val hook = event.deferReply(true).await()
            val key = when {
                !service.updateConfig(dto) -> "honeypot.not_configured"
                !messages.refresh(guild, pending.channelId) -> "honeypot.updated_no_message"
                else -> "honeypot.updated"
            }
            val disabled = service.getConfig(guild.idLong, pending.channelId)?.enabled == false
            val text = listOfNotNull(key, "honeypot.still_disabled".takeIf { disabled })
                .joinToString(" ") { localizationContext.localizeUser(it) }
            hook.sendMessage(text).setEphemeral(true).queue()
            return
        }

        // Added: check the channel before saving, so no invisible honeypot gets active.
        val channel = guild.getChannelById(GuildMessageChannel::class.java, pending.channelId)
        if (channel == null || !channel.canTalk()) {
            event.replyLocalizedEphemeral(localizationContext, "honeypot.cannot_send").queue()
            return
        }

        // Added: saving and sending may take longer than Discord's 3 second reply window.
        val hook = event.deferReply(true).await()

        persistenceService.ensureGuild(guild.idLong)
        // Changed: the result is checked, a row of another guild is not taken over.
        if (!service.upsertConfig(dto)) {
            hook.sendMessage(localizationContext.localizeUser("honeypot.not_configured")).setEphemeral(true).queue()
            return
        }

        // Changed: the send is awaited so a failure is reported.
        val key = try {
            // Changed: sent as a Components v2 container with a counter, and replaces the former message.
            messages.post(channel)
            "honeypot.created"
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to post honeypot message in channel ${channel.id} of guild ${guild.id}: $e" }
            "honeypot.send_failed"
        }
        hook.sendMessage(localizationContext.localizeUser(key)).setEphemeral(true).queue()
    }

    /**
     * Disables honeypot monitoring for the given channel.
     */
    suspend fun disable(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        // Changed: typed channel option instead of a free-text channel id.
        channel: GuildMessageChannel
    ) {
        val ok = service.setEnabled(guildId = event.guild.idLong, channelId = channel.idLong, enabled = false)
        if (ok) event.replyLocalizedEphemeral(localizationContext, "honeypot.disabled").queue()
        else event.replyLocalizedEphemeral(localizationContext, "honeypot.not_configured").queue()
    }

    /**
     * Deletes the honeypot config for the given channel.
     */
    suspend fun deleteConfig(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        // Changed: typed channel option instead of a free-text channel id.
        channel: GuildMessageChannel
    ) {
        // Changed: reports "not configured" instead of success if this guild has no such honeypot.
        val ok = service.deleteConfig(guildId = event.guild.idLong, channelId = channel.idLong)
        val key = if (ok) "honeypot.deleted" else "honeypot.not_configured"
        event.replyLocalizedEphemeral(localizationContext, key).queue()
    }

    /**
     * Lists all honeypot configs for the current guild.
     */
    suspend fun listConfigs(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val configs = service.listByGuild(event.guild.idLong)
        if (configs.isEmpty()) {
            event.replyLocalizedEphemeral(localizationContext, "honeypot.list_empty").queue()
            return
        }
        val lines = configs.map { cfg ->
            // Changed: action and enabled state come typed from the DTO.
            val enabled = if (cfg.enabled) "on" else "off"
            val timeout = cfg.timeoutMinutes?.let { "timeout=${it}m" } ?: ""
            // Added: shows the team roles; the reply is ephemeral, so the mentions do not ping.
            val exempt = if (cfg.exemptRoleIds.isEmpty()) "" else
                cfg.exemptRoleIds.joinToString(",", prefix = "exempt=") { "<@&$it>" }
            // Added: counter and DM.
            val dm = if (cfg.notifyUser) "on" else "off"
            "channel=<#${cfg.channelId}> action=${cfg.action} enabled=$enabled hits=${cfg.hits} dm=$dm $timeout $exempt".trimEnd()
        }
        // Changed: long lists did not fit into one message, and the command failed.
        event.replyLines(listOf(localizationContext.localizeUser("honeypot.list_header")) + lines)
    }
}
