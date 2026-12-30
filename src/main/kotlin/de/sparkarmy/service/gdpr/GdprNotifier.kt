package de.sparkarmy.service.gdpr

import de.sparkarmy.database.entity.DataDeletionRequestEntity
import de.sparkarmy.model.LogChannelType
import de.sparkarmy.model.honeypot.DeletionStatus
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LogMessages
import de.sparkarmy.service.logging.LoggingService
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.actionrow.ActionRowChildComponent
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import java.time.Instant

private val logger = KotlinLogging.logger {}

/**
 * Added: everything the bot posts about deletion requests, in the GDPR log channel and by DM.
 * Moved out of the /gdpr command, as its buttons need the same steps.
 *
 * All functions are best effort: the request and the decision are already stored when they run.
 */
@BService
class GdprNotifier(
    private val service: GdprService,
    private val loggingService: LoggingService,
    private val logMessageSender: LogMessageSender
) {

    /** Posts a new request with [buttons] and remembers the message, so they can be removed later. */
    suspend fun announceRequest(
        guild: Guild,
        request: DataDeletionRequestEntity,
        buttons: List<ActionRowChildComponent>
    ) = bestEffort("announce", request, guild) {
        val sent = postToGdprChannel(guild, request.id.value) { channel ->
            LogMessages.gdprRequest(
                shownUser(request, channel), request.id.value, Instant.ofEpochMilli(request.requestedAt), buttons
            )
        } ?: return@bestEffort
        service.setLogMessage(request.id.value, sent.channel.idLong, sent.message.idLong)
    }

    /**
     * Posts that [request] is closed, without naming the requester.
     *
     * @param requesterInformed result of [notifyRequester]; if false, the admins are told that the
     * requester does not know the outcome yet
     */
    suspend fun announceOutcome(
        guild: Guild,
        request: DataDeletionRequestEntity,
        adminId: Long,
        requesterInformed: Boolean
    ) = bestEffort("announce the outcome of", request, guild) {
        val message = LogMessages.gdprOutcome(
            requestId = request.id.value,
            approved = isApproved(request),
            // An admin who decided their own request is the requester and must not be named.
            adminId = adminId.takeIf { it != request.userId },
            requesterInformed = requesterInformed
        )
        postToGdprChannel(guild, request.id.value) { message }
    }

    /** Removes the buttons from the stored log message of a closed [request]. */
    suspend fun closeRequestMessage(
        guild: Guild,
        request: DataDeletionRequestEntity
    ) = bestEffort("remove the buttons of", request, guild) {
        val channelId = request.logChannelId ?: return@bestEffort
        val messageId = request.logMessageId ?: return@bestEffort
        val channel = guild.getChannelById(GuildMessageChannel::class.java, channelId) ?: return@bestEffort
        logMessageSender.edit(channel, messageId, closedMessage(request, channel))
    }

    /** The log message of a closed [request], which no longer has buttons. */
    fun closedMessage(
        request: DataDeletionRequestEntity, channel: GuildMessageChannel
    ): MessageCreateData = LogMessages.gdprRequestClosed(
        shownUser(request, channel), request.id.value, Instant.ofEpochMilli(request.requestedAt), isApproved(request)
    )

    /**
     * Added: null in channels everyone can see. That somebody wants their data erased is personal data
     * itself, and the fallback channels are usually public.
     */
    private fun shownUser(request: DataDeletionRequestEntity, channel: GuildMessageChannel): Long? =
        request.userId.takeUnless { channel.guild.publicRole.hasPermission(channel, Permission.VIEW_CHANNEL) }

    /**
     * Tells the requester by DM how [request] was decided. Changed: returns whether that worked, so
     * the admins can be told otherwise.
     */
    suspend fun notifyRequester(jda: JDA, guild: Guild, request: DataDeletionRequestEntity): Boolean = try {
        // Retrieved instead of read from cache, the requester may have left the server.
        val user = jda.retrieveUserById(request.userId).await()
        user.openPrivateChannel().await().sendMessage(dmText(request)).await()
        true
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        val id = request.id.value
        // Changed: users who left the server or closed their DMs are to be expected, no warning.
        if (e is ErrorResponseException && e.errorCode in UNREACHABLE_CODES) {
            logger.info { "Requester of GDPR request $id in guild ${guild.idLong} cannot be reached by DM (${e.errorCode})" }
        } else {
            logger.warn { "Failed to send the outcome DM of GDPR request $id in guild ${guild.idLong}: $e" }
        }
        false
    }

    // APPROVED only exists in rows from before approval completed a request.
    private fun isApproved(request: DataDeletionRequestEntity): Boolean =
        request.deletionStatus == DeletionStatus.COMPLETED.ordinal ||
            request.deletionStatus == DeletionStatus.APPROVED.ordinal

    private fun dmText(request: DataDeletionRequestEntity): String {
        val approved = isApproved(request)
        return """
            **DSGVO / GDPR Löschanfrage - Update**
            Anfrage-ID: #${request.id.value}
            Status: ${if (approved) "abgeschlossen" else "abgelehnt"}
            Erstellt: ${Instant.ofEpochMilli(request.requestedAt)}

            Ihre personenbezogenen Daten wurden ${if (approved) "gelöscht/anonymisiert" else "nicht gelöscht"}.
        """.trimIndent()
    }

    private suspend fun bestEffort(
        what: String,
        request: DataDeletionRequestEntity,
        guild: Guild,
        block: suspend () -> Unit
    ) {
        try {
            block()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to $what GDPR request ${request.id.value} in guild ${guild.idLong}: $e" }
        }
    }

    /**
     * Posts a message about a GDPR deletion request into the guild's GDPR-typed log channel,
     * falling back to the system channel and then the first text channel the
     * bot can send in.
     *
     * Changed: the fallback is only persisted if no GDPR channel is configured. It used to replace
     * a configured one, so a short permission problem redirected all later requests for good.
     * Changed: takes the guild instead of the event and is internal, so it can be tested.
     * Changed: takes the message, as the outcome of a request is posted here as well. It is created
     * per channel, as it contains less in public ones.
     */
    internal suspend fun postToGdprChannel(
        guild: Guild,
        requestId: Long,
        message: (GuildMessageChannel) -> MessageCreateData
    ) : LogMessageSender.Sent? {
        val guildId = guild.idLong

        // Changed: every channel type /logging accepts can be used, others than text channels
        // were skipped silently.
        val gdprChannelId = loggingService.getLogChannel(guildId, LogChannelType.GDPR)
        val configured = gdprChannelId?.let { guild.getChannelById(GuildMessageChannel::class.java, it) }
        val candidates = listOfNotNull(
            configured,
            guild.systemChannel,
            guild.textChannels.firstOrNull { it.canTalk() }
        ).filter { it.canTalk() }.distinctBy { it.idLong }

        if (candidates.isEmpty()) {
            logger.warn { "No notification channel available for GDPR request $requestId in guild $guildId" }
            return null
        }

        // Changed: posted as a container through the channel's webhook. Awaited instead of queued,
        // because the channel actually used is persisted below.
        val sent = candidates.firstNotNullOfOrNull { logMessageSender.send(listOf(it), message(it)) }
        if (sent == null) {
            logger.warn { "Could not deliver GDPR notification for request $requestId in guild $guildId" }
            return null
        }

        val usedChannelId = sent.channel.idLong

        // Changed: a configured channel is never replaced, only an admin may do that via /logging.
        if (gdprChannelId != null) {
            if (gdprChannelId != usedChannelId) {
                logger.warn { "GDPR channel $gdprChannelId of guild $guildId is not usable, request $requestId was posted to $usedChannelId" }
            }
        } else {
            // Persist the fallback channel as the GDPR-typed channel for future requests.
            try {
                loggingService.setLogChannel(guildId, usedChannelId, LogChannelType.GDPR)
            } catch (e: Exception) {
                logger.warn { "Failed to persist GDPR fallback channel $usedChannelId for guild $guildId: $e" }
            }
        }
        return sent
    }

    internal companion object {
        /** Errors which only mean that a user cannot get DMs from the bot. */
        val UNREACHABLE_CODES = setOf(
            // The user left the server.
            ErrorResponse.NO_MUTUAL_GUILDS.code,
            // DMs are closed or the bot is blocked.
            ErrorResponse.CANNOT_SEND_TO_USER.code,
            // The account was deleted.
            ErrorResponse.UNKNOWN_USER.code
        )
    }
}
