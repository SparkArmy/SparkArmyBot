package de.sparkarmy.jda.interaction.slash.admin

import de.sparkarmy.data.cache.UserCacheView
import de.sparkarmy.jda.interaction.replyLines
import de.sparkarmy.model.honeypot.DeletionStatus
import de.sparkarmy.service.feedback.FeedbackManager
import de.sparkarmy.service.gdpr.GdprNotifier
import de.sparkarmy.service.gdpr.GdprService
import de.sparkarmy.service.language.Texts
import dev.freya02.botcommands.jda.ktx.components.into
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.commands.annotations.Command
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandManager
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandProvider
import io.github.freya022.botcommands.api.commands.application.slash.GuildSlashEvent
import io.github.freya022.botcommands.api.components.Button
import io.github.freya022.botcommands.api.components.Buttons
import io.github.freya022.botcommands.api.components.annotations.ComponentData
import io.github.freya022.botcommands.api.components.annotations.JDAButtonListener
import io.github.freya022.botcommands.api.components.event.ButtonEvent
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.annotations.LocalizationBundle
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.freya022.botcommands.api.localization.context.localizeUser
import io.github.freya022.botcommands.api.localization.context.replyLocalizedEphemeral
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.MessageTopLevelComponent
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.utils.messages.MessageEditData
import java.time.Instant
import kotlin.time.Duration.Companion.minutes

private val logger = KotlinLogging.logger {}

/**
 * Command: /gdpr
 *
 * GDPR compliance: Allows users to request deletion of their logged data and
 * administrators to approve or reject those requests.
 *
 * Changed: both decisions finish the request. The former "complete" step is gone, it only erased
 * the data a second time after "approve" had done so already.
 */
@Command
@BService
class GdprCommand(
    private val service: GdprService,
    private val userCacheView: UserCacheView,
    // Changed: posting moved to the notifier, which the buttons use as well.
    private val notifier: GdprNotifier,
    // Added: approve and reject buttons of the log message.
    private val buttons: Buttons,
    // Added: removes erased feedback from its messages.
    private val feedbackManager: FeedbackManager,
) : GuildApplicationCommandProvider {

    override fun declareGuildApplicationCommands(manager: GuildApplicationCommandManager) {
        // GDPR is available regardless of feature flags
        manager.ofSubcommands("gdpr") {
            subcommand("delete-my-data", ::deleteMyData) {
                customOption("localizationContext")
            }
            subcommand("list", ::list) {
                userPermissions += Permission.ADMINISTRATOR
                customOption("localizationContext")
            }
            subcommand("approve", ::approve) {
                userPermissions += Permission.ADMINISTRATOR
                option("requestId") { }
                customOption("localizationContext")
            }
            subcommand("reject", ::reject) {
                userPermissions += Permission.ADMINISTRATOR
                option("requestId") { }
                customOption("localizationContext")
            }
            subcommand("status", ::status) {
                customOption("localizationContext")
            }
        }
    }

    private fun requireAdmin(
        event: GuildSlashEvent,
        ctx: AppLocalizationContext
    ): Boolean {
        val member = event.member
        if (!member.hasPermission(Permission.ADMINISTRATOR)) {
            event.replyLocalizedEphemeral(ctx, "gdpr.permission_denied").queue()
            return false
        }
        return true
    }

    /**
     * Creates a data deletion request for the invoking user and posts a
     * notification into the guild's GDPR log channel.
     */
    suspend fun deleteMyData(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val userId = event.user.idLong
        val guildId = event.guild.idLong

        userCacheView.save(event.user)
        // Changed: only one open request per user, the GDPR channel could be flooded otherwise.
        val [requestId, isNew] = service.submitRequest(userId, guildId, "User-initierte Löschanfrage via /gdpr delete-my-data")

        // Changed: reply before notifying, creating the webhook may take longer than Discord's
        // 3 second reply window.
        val key = if (isNew) "gdpr.request_received" else "gdpr.request_pending"
        event.replyLocalizedEphemeral(localizationContext, key, "id" to requestId).queue()

        // Changed: the message has buttons to decide the request. Failures are only logged.
        val request = service.getRequest(requestId, guildId) ?: return
        // Added: an open request is only posted again if that did not work the first time.
        if (request.logMessageId != null) return
        notifier.announceRequest(event.guild, request, requestButtons(requestId, Texts.of(guildId)))
    }

    /**
     * Lists pending deletion requests for the current guild (admin review queue).
     */
    suspend fun list(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        if (!requireAdmin(event, localizationContext)) return

        val requests = service.listPending(event.guild.idLong)
        if (requests.isEmpty()) {
            event.replyLocalizedEphemeral(localizationContext, "gdpr.list_empty").queue()
            return
        }
        val lines = requests.map { req ->
            val requested = java.time.Instant.ofEpochMilli(req.requestedAt).toString()
            "#${req.id.value} user=${req.userId} $requested"
        }
        // Changed: long lists did not fit into one message, and the command failed.
        event.replyLines(listOf(localizationContext.localizeUser("gdpr.list_header")) + lines)
    }

    suspend fun approve(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        requestId: String? = null
    ) = process(event, localizationContext, requestId, approved = true, "gdpr.approved")

    suspend fun reject(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        requestId: String? = null
    ) = process(event, localizationContext, requestId, approved = false, "gdpr.rejected")

    /**
     * Returns the invoking user's latest deletion request status (ephemeral, no admin required).
     */
    suspend fun status(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val userId = event.user.idLong
        val guildId = event.guild.idLong

        val request = service.getLatestRequest(userId, guildId)
        if (request == null) {
            event.replyLocalizedEphemeral(localizationContext, "gdpr.status_none").queue()
            return
        }

        val deletionStatus = DeletionStatus.values().firstOrNull { it.ordinal == request.deletionStatus }
            ?: DeletionStatus.PENDING

        val requestedAt = Instant.ofEpochMilli(request.requestedAt).toString()
        val processedAt = request.processedAt?.let { Instant.ofEpochMilli(it).toString() }
        val processedBy = request.processedBy?.let { "<@$it>" }

        val statusLabel = when (deletionStatus) {
            DeletionStatus.PENDING -> localizationContext.localizeUser("gdpr.status_pending")
            // Changed: requests approved before the simplification have their data erased as well.
            DeletionStatus.APPROVED,
            DeletionStatus.COMPLETED -> localizationContext.localizeUser("gdpr.status_completed")
            DeletionStatus.REJECTED -> localizationContext.localizeUser("gdpr.status_rejected")
        }

        val lines = mutableListOf<String>()
        lines.add("**${localizationContext.localizeUser("gdpr.status_title")}**")
        lines.add("#${request.id.value}")
        lines.add("${localizationContext.localizeUser("gdpr.status_requested_at")} $requestedAt")
        if (processedAt != null) {
            lines.add("${localizationContext.localizeUser("gdpr.status_processed_at")} $processedAt")
        }
        if (processedBy != null) {
            lines.add("${localizationContext.localizeUser("gdpr.status_processed_by")} $processedBy")
        }
        lines.add("")
        lines.add(statusLabel)

        val fullText = lines.joinToString("\n")
        // Changed: the status is personal data and was visible to the whole channel.
        event.reply(fullText).setEphemeral(true).queue()
    }

    private suspend fun process(
        event: GuildSlashEvent,
        ctx: AppLocalizationContext,
        requestId: String?,
        approved: Boolean,
        successKey: String
    ) {
        if (!requireAdmin(event, ctx)) return
        val id = requestId?.toLongOrNull() ?: run {
            event.replyLocalizedEphemeral(ctx, "gdpr.invalid_id").queue()
            return
        }
        // Changed: scoped to this guild, and "not found"/"invalid state" no longer report success.
        val result = service.processRequest(id, event.guild.idLong, approved, event.user.idLong)
        replyOutcome(event, ctx, id, result, successKey)
    }

    /**
     * Answers the admin according to [result]. After a successful decision, the outcome is posted to
     * the GDPR log channel and the requester is informed.
     */
    private suspend fun replyOutcome(
        event: GuildSlashEvent,
        ctx: AppLocalizationContext,
        requestId: Long,
        result: GdprService.ProcessResult,
        successKey: String
    ) {
        event.replyLocalizedEphemeral(ctx, outcomeKey(result, successKey)).queue()
        if (result != GdprService.ProcessResult.SUCCESS) return

        val request = service.getRequest(requestId, event.guild.idLong) ?: return
        // Added: the buttons below the log message are of no use anymore.
        notifier.closeRequestMessage(event.guild, request)
        // Changed: DM first, the closing message tells the admins if it could not be delivered.
        val informed = notifier.notifyRequester(event.jda, event.guild, request)
        notifier.announceOutcome(event.guild, request, event.user.idLong, informed)
        // Added: last, as it can take a while. Does nothing after a rejection.
        feedbackManager.cleanErased(event.guild)
    }

    private fun outcomeKey(result: GdprService.ProcessResult, successKey: String): String = when (result) {
        GdprService.ProcessResult.SUCCESS -> successKey
        GdprService.ProcessResult.NOT_FOUND -> "gdpr.not_found"
        GdprService.ProcessResult.INVALID_STATE -> "gdpr.invalid_state"
        // Added: the request stays open.
        GdprService.ProcessResult.PUNISHMENT_IN_FORCE -> "gdpr.punishment_in_force"
    }

    // Added: everything below handles the buttons of the log message.

    /** The buttons work after a restart and until the request is closed. */
    private suspend fun requestButtons(requestId: Long, texts: Texts): List<Button> = listOf(
        buttons.success(texts["button.approve"]).persistent {
            bindTo(APPROVE_BUTTON, requestId)
            noTimeout()
        },
        buttons.danger(texts["button.reject"]).persistent {
            bindTo(REJECT_BUTTON, requestId)
            noTimeout()
        }
    )

    /** Asks for confirmation first, the erased data cannot be restored. */
    @JDAButtonListener(APPROVE_BUTTON)
    suspend fun onApproveButton(
        event: ButtonEvent,
        @ComponentData requestId: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val guild = event.guild ?: return
        if (!checkButtonAdmin(event, localizationContext)) return
        event.deferEdit().await()

        val request = service.getRequest(requestId, guild.idLong)
        if (request?.deletionStatus != DeletionStatus.PENDING.ordinal) {
            // Already closed, but its message could not be updated then.
            decideByButton(event, event, requestId, approved = true, localizationContext)
            return
        }

        val confirm = buttons.danger(localizationContext.localizeUser("gdpr.confirm_button")).ephemeral {
            singleUse = true
            // Well below the 15 minutes in which the log message can be edited through its event.
            timeout(CONFIRM_TIMEOUT)
            bindTo { confirmEvent ->
                // The permission may be gone since the first click.
                if (checkButtonAdmin(confirmEvent, localizationContext)) {
                    confirmEvent.deferEdit().await()
                    decideByButton(event, confirmEvent, requestId, approved = true, localizationContext)
                }
            }
        }
        event.hook.sendMessage(localizationContext.localizeUser("gdpr.confirm_approve", "id" to requestId))
            .setComponents(confirm.into())
            .setEphemeral(true)
            .await()
    }

    /** Needs no confirmation, the user can simply ask again. */
    @JDAButtonListener(REJECT_BUTTON)
    suspend fun onRejectButton(
        event: ButtonEvent,
        @ComponentData requestId: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        if (!checkButtonAdmin(event, localizationContext)) return
        event.deferEdit().await()
        decideByButton(event, event, requestId, approved = false, localizationContext)
    }

    // The log channel can be readable for everyone, so the buttons have to check it themselves.
    private suspend fun checkButtonAdmin(event: ButtonEvent, ctx: AppLocalizationContext): Boolean {
        if (event.member?.hasPermission(Permission.ADMINISTRATOR) == true) return true
        event.reply(ctx.localizeUser("gdpr.permission_denied")).setEphemeral(true).await()
        return false
    }

    /**
     * Decides a request, answers the admin and removes the buttons.
     *
     * @param logEvent click on the log message, through which that message is edited
     * @param answerEvent click to answer; the same event, or the one of the confirmation
     */
    private suspend fun decideByButton(
        logEvent: ButtonEvent,
        answerEvent: ButtonEvent,
        requestId: Long,
        approved: Boolean,
        ctx: AppLocalizationContext
    ) {
        val guild = logEvent.guild ?: return
        val result = service.processRequest(requestId, guild.idLong, approved, answerEvent.user.idLong)
        val text = ctx.localizeUser(outcomeKey(result, if (approved) "gdpr.approved" else "gdpr.rejected"))
        try {
            if (answerEvent === logEvent) {
                answerEvent.hook.sendMessage(text).setEphemeral(true).await()
            } else {
                // Replaces the question together with its button.
                answerEvent.hook.editOriginal(text).setComponents(emptyList<MessageTopLevelComponent>()).await()
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to answer the decision of GDPR request $requestId: $e" }
        }
        // Added: the request is still open, so its buttons have to stay.
        if (result == GdprService.ProcessResult.PUNISHMENT_IN_FORCE) return

        val request = service.getRequest(requestId, guild.idLong) ?: return
        try {
            // Also if the request was closed before, its message still had buttons in that case.
            // Works for messages of a deleted webhook too, unlike editing by the stored id.
            logEvent.hook.editOriginal(MessageEditData.fromCreateData(notifier.closedMessage(request, logEvent.guildChannel)))
                .setAllowedMentions(emptyList<Message.MentionType>())
                .await()
            // The buttons are gone, so their data is not needed anymore.
            buttons.deleteRows(logEvent.message.components)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to remove the buttons of GDPR request $requestId: $e" }
        }

        if (result == GdprService.ProcessResult.SUCCESS) {
            // Changed: DM first, the closing message tells the admins if it could not be delivered.
            val informed = notifier.notifyRequester(logEvent.jda, guild, request)
            notifier.announceOutcome(guild, request, answerEvent.user.idLong, informed)
            // Added: last, as it can take a while. Does nothing after a rejection.
            feedbackManager.cleanErased(guild)
        }
    }

    private companion object {
        const val APPROVE_BUTTON = "Gdpr: approve"
        const val REJECT_BUTTON = "Gdpr: reject"
        val CONFIRM_TIMEOUT = 5.minutes
    }
}
