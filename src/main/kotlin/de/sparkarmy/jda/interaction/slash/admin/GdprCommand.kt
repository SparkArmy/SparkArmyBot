package de.sparkarmy.jda.interaction.slash.admin

import de.sparkarmy.data.cache.UserCacheView
import de.sparkarmy.database.entity.DataDeletionRequestEntity
import de.sparkarmy.model.LogChannelType
import de.sparkarmy.model.honeypot.DeletionStatus
import de.sparkarmy.service.gdpr.GdprService
import de.sparkarmy.service.logging.LoggingService
import io.github.freya022.botcommands.api.commands.annotations.Command
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandManager
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandProvider
import io.github.freya022.botcommands.api.commands.application.slash.GuildSlashEvent
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.annotations.LocalizationBundle
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.freya022.botcommands.api.localization.context.replyLocalizedEphemeral
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.requests.RestAction
import java.time.Instant

private val logger = KotlinLogging.logger {}

/**
 * Command: /gdpr
 *
 * GDPR compliance: Allows users to request deletion of their logged data and
 * administrators to approve/reject/complete those requests.
 */
@Command
@BService
class GdprCommand(
    private val service: GdprService,
    private val userCacheView: UserCacheView,
    private val loggingService: LoggingService,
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
            subcommand("complete", ::complete) {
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
        val requestId = service.createRequest(userId, guildId, "User-initierte Löschanfrage via /gdpr delete-my-data")

        // Notification must never fail the request creation.
        try {
            notifyGdprChannel(event, userId, requestId)
        } catch (e: Exception) {
            logger.warn { "GDPR notification failed for request $requestId in guild $guildId: $e" }
        }

        event.replyLocalizedEphemeral(localizationContext, "gdpr.request_received").queue()
    }

    /**
     * Posts the GDPR deletion request into the guild's GDPR-typed log channel,
     * falling back to the system channel and then the first text channel the
     * bot can send in. A usable fallback is persisted as the GDPR channel.
     */
    private suspend fun notifyGdprChannel(
        event: GuildSlashEvent,
        userId: Long,
        requestId: Long
    ) {
        val guild = event.guild
        val guildId = guild.idLong

        val candidates = mutableListOf<Long>()
        loggingService.getLogChannel(guildId, LogChannelType.GDPR)?.let { candidates.add(it) }
        guild.systemChannel?.idLong?.let { if (it !in candidates) candidates.add(it) }
        val firstText = guild.textChannels.firstOrNull {
            guild.getSelfMember().getPermissions(it).contains(Permission.MESSAGE_SEND)
        }?.idLong
        firstText?.let { if (it !in candidates) candidates.add(it) }

        if (candidates.isEmpty()) {
            logger.warn { "No notification channel available for GDPR request $requestId in guild $guildId" }
            return
        }

        val text = buildGdprNotificationText(userId, requestId)
        var usedChannelId: Long? = null

        for (channelId in candidates) {
            val channel = guild.getTextChannelById(channelId) ?: continue
            try {
                channel.sendMessage(text).await()
                usedChannelId = channelId
                break
            } catch (e: Exception) {
                logger.warn { "Failed to send GDPR notification to channel $channelId in guild $guildId: $e" }
            }
        }

        if (usedChannelId == null) {
            logger.warn { "Could not deliver GDPR notification for request $requestId in guild $guildId" }
            return
        }

        // Persist the fallback channel as the GDPR-typed channel for future requests.
        val gdprChannelId = loggingService.getLogChannel(guildId, LogChannelType.GDPR)
        if (gdprChannelId != usedChannelId) {
            try {
                loggingService.setLogChannel(guildId, usedChannelId, LogChannelType.GDPR)
            } catch (e: Exception) {
                logger.warn { "Failed to persist GDPR fallback channel $usedChannelId for guild $guildId: $e" }
            }
        }
    }

    // Changed: a raw string has no escapes, so the former "\u00fc" and "\`" showed up literally in chat.
    private fun buildGdprNotificationText(userId: Long, requestId: Long): String {
        return """
            **Neue DSGVO / GDPR Löschanfrage**
            Benutzer: <@$userId> ($userId)
            Anfrage-ID: #$requestId
            Zeitstempel: ${Instant.now()}

            Admin-Aktionen:
            - `/gdpr list` — Übersicht ausstehender Anfragen
            - `/gdpr approve $requestId` — annehmen
            - `/gdpr reject $requestId` — ablehnen
            - `/gdpr complete $requestId` — abgeschlossen
        """.trimIndent()
    }

    private suspend fun <T> RestAction<T>.await(): T = coroutineScope {
        val result = CompletableDeferred<T>()
        queue({ result.complete(it) }, { result.completeExceptionally(it) })
        result.await()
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
        val body = lines.joinToString("\n", prefix = "${localizationContext.localizeUser("gdpr.list_header")}\n")
        event.replyLocalizedEphemeral(localizationContext, "gdpr.list_result", "list" to body).queue()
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

    suspend fun complete(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        requestId: String? = null
    ) {
        if (!requireAdmin(event, localizationContext)) return
        val id = requestId?.toLongOrNull() ?: run {
            event.replyLocalizedEphemeral(localizationContext, "gdpr.invalid_id").queue()
            return
        }
        // Changed: scoped to this guild, and "not found"/"invalid state" no longer report success.
        val result = service.completeRequest(id, event.guild.idLong, event.user.idLong)
        replyOutcome(event, localizationContext, id, result, "gdpr.completed")
    }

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
            DeletionStatus.APPROVED -> localizationContext.localizeUser("gdpr.status_approved")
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

    /** Answers the admin according to [result] and informs the requester after a successful decision. */
    private suspend fun replyOutcome(
        event: GuildSlashEvent,
        ctx: AppLocalizationContext,
        requestId: Long,
        result: GdprService.ProcessResult,
        successKey: String
    ) {
        val key = when (result) {
            GdprService.ProcessResult.SUCCESS -> successKey
            GdprService.ProcessResult.NOT_FOUND -> "gdpr.not_found"
            GdprService.ProcessResult.INVALID_STATE -> "gdpr.invalid_state"
        }
        event.replyLocalizedEphemeral(ctx, key).queue()
        if (result == GdprService.ProcessResult.SUCCESS) notifyRequesterOfOutcome(requestId, event)
    }

    /**
     * Best-effort DM to the requester when a request reaches a terminal state (COMPLETED/REJECTED).
     */
    private suspend fun notifyRequesterOfOutcome(requestId: Long, event: GuildSlashEvent) {
        // Changed: loaded through the service; the direct query ran without a transaction and failed.
        val request = service.getRequest(requestId, event.guild.idLong) ?: return
        val status = DeletionStatus.values().firstOrNull { it.ordinal == request.deletionStatus } ?: return
        if (status != DeletionStatus.COMPLETED && status != DeletionStatus.REJECTED) return

        try {
            // Changed: retrieved instead of read from cache, the requester may have left the server.
            val user = event.jda.retrieveUserById(request.userId).await()
            val channel = user.openPrivateChannel().await()
            channel.sendMessage(buildDmText(status, request)).queue()
        } catch (e: Exception) {
            logger.warn { "Failed to send GDPR outcome DM to user ${request.userId} for request $requestId: $e" }
        }
    }

    private fun buildDmText(status: DeletionStatus, request: DataDeletionRequestEntity): String {
        val statusText = when (status) {
            DeletionStatus.COMPLETED -> "abgeschlossen"
            DeletionStatus.REJECTED -> "abgelehnt"
            else -> return ""
        }
        val requested = Instant.ofEpochMilli(request.requestedAt).toString()
        return """
            **DSGVO / GDPR Löschanfrage - Update**
            Anfrage-ID: #${request.id.value}
            Status: $statusText
            Erstellt: $requested

            Ihre personenbezogenen Daten wurden ${if (status == DeletionStatus.COMPLETED) "gelöscht/anonymisiert" else "nicht gelöscht"}.
        """.trimIndent()
    }
}
