package de.sparkarmy.service.feedback

import de.sparkarmy.model.LogChannelType
import de.sparkarmy.model.feedback.FeedbackCategory
import de.sparkarmy.service.feedback.FeedbackService.Feedback
import de.sparkarmy.service.feedback.FeedbackService.Target
import de.sparkarmy.service.language.Texts
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LogMessages
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.persistence.PersistenceService
import dev.freya02.botcommands.jda.ktx.coroutines.await
import dev.freya02.botcommands.jda.ktx.retrieve.retrieveThreadChannelById
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.actionrow.ActionRowChildComponent
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.channel.concrete.ForumChannel
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import net.dv8tion.jda.api.utils.messages.MessageCreateData

private val logger = KotlinLogging.logger {}

/** Added: posts feedback and cleans it up in Discord. */
@BService
class FeedbackManager(
    private val service: FeedbackService,
    private val persistenceService: PersistenceService,
    private val loggingService: LoggingService,
    private val sender: LogMessageSender
) {

    /** Why something was not possible, with its localization key. */
    enum class Problem(val key: String) {
        NO_CHANNEL("feedback.no_channel"),
        COOLDOWN("feedback.cooldown"),
        CANNOT_SEND("feedback.cannot_send"),
        TAG_REQUIRED("feedback.tag_required"),
        FAILED("feedback.failed")
    }

    /** [url] is only set if it was posted. */
    data class Result(val problem: Problem?, val url: String? = null)

    /** Null if feedback can be posted to [channel]. */
    fun checkChannel(channel: GuildChannel): Problem? {
        val works = when (channel) {
            is ForumChannel -> channel.guild.selfMember.hasPermission(channel, Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND)
            is GuildMessageChannel -> channel.canTalk()
            else -> false
        }
        return when {
            !works -> Problem.CANNOT_SEND
            channel is ForumChannel && channel.isTagRequired -> Problem.TAG_REQUIRED
            else -> null
        }
    }

    /** [buttons] gets the id of the feedback; they only work with the framework. */
    suspend fun submit(
        guild: Guild,
        category: FeedbackCategory,
        member: Member,
        title: String,
        text: String,
        buttons: suspend (Long) -> List<ActionRowChildComponent>
    ): Result {
        val target = service.findTarget(guild.idLong, category) ?: return Result(Problem.NO_CHANNEL)
        val channel = guild.getGuildChannelById(target.channelId) ?: return Result(Problem.NO_CHANNEL)
        checkChannel(channel)?.let { return Result(it) }
        // Checked here again, as several modals can be open at once.
        if (service.isOnCooldown(guild.idLong, member.idLong)) return Result(Problem.COOLDOWN)

        persistenceService.ensureUser(member.idLong, member.user.name)
        val feedback = service.create(guild.idLong, category, member.idLong, title, text)
        val message = try {
            post(channel, title, FeedbackMessages.feedback(feedback, buttons(feedback.id), Texts.of(guild.idLong)))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to post feedback ${feedback.id} in guild ${guild.idLong}: $e" }
            null
        }
        if (message == null) {
            service.delete(feedback.id)
            return Result(Problem.FAILED)
        }
        val [channelId, messageId] = message
        service.setMessage(feedback.id, channelId, messageId)
        val url = "https://discord.com/channels/${guild.idLong}/$channelId/$messageId"
        postLog(guild, LogMessages.of(guild.idLong).feedbackCreated(feedback.id, category.displayName, member.idLong, url))
        return Result(null, url)
    }

    /** Returns the ids of channel and message. */
    private suspend fun post(channel: GuildChannel, title: String, message: MessageCreateData): Pair<Long, Long>? {
        if (channel is ForumChannel) {
            // Webhooks can post to forums too, but only the bot itself can change the post later.
            val post = channel.createForumPost(title, message)
                .setAllowedMentions(emptyList<Message.MentionType>())
                .setAutoArchiveDuration(ThreadChannel.AutoArchiveDuration.TIME_1_WEEK)
                .await()
            return post.threadChannel.idLong to post.message.idLong
        }
        return sender.send(listOf(channel as GuildMessageChannel), message, LogMessageSender.Appearance("Feedback", null))
            ?.let { it.channel.idLong to it.message.idLong }
    }

    /** After data was erased: removes the text from the messages. Whatever fails is tried again next time. */
    suspend fun cleanErased(guild: Guild) {
        for (feedback in service.findErased(guild.idLong)) {
            try {
                if (clean(guild, feedback)) service.clearMessage(feedback.id)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                logger.warn { "Failed to clean the message of erased feedback ${feedback.id} in guild ${guild.idLong}: $e" }
            }
        }
    }

    private suspend fun clean(guild: Guild, feedback: Feedback): Boolean {
        val messageId = feedback.messageId ?: return true
        val channel = channelOf(guild, feedback.channelId ?: return true) ?: return true
        // Archived threads accept no changes.
        if (channel is ThreadChannel && channel.isArchived) channel.manager.setArchived(false).await()
        // The first message of a forum post has the id of its thread, whose name is the title.
        if (channel is ThreadChannel && channel.idLong == messageId) {
            channel.manager.setName(FeedbackMessages.erasedTitle(Texts.of(guild.idLong))).await()
        }
        return sender.edit(channel, messageId, FeedbackMessages.erased(Texts.of(guild.idLong)))
    }

    /** Null if the channel does not exist any more. Archived threads are not cached. */
    private suspend fun channelOf(guild: Guild, id: Long): GuildMessageChannel? =
        guild.getChannelById(GuildMessageChannel::class.java, id) ?: try {
            guild.retrieveThreadChannelById(id).await()
        } catch (e: ErrorResponseException) {
            if (e.errorResponse != ErrorResponse.UNKNOWN_CHANNEL) throw e
            null
        }

    suspend fun postLog(guild: Guild, message: MessageCreateData) {
        val channel = loggingService.getActiveChannels(guild.idLong)[LogChannelType.GENERAL]
            ?.let { guild.getChannelById(GuildMessageChannel::class.java, it) }
            ?.takeIf { it.canTalk() }
            ?: return
        sender.enqueue(listOf(channel), message)
    }

    companion object {
        /** Admins and the role set for the category. */
        fun isTeam(member: Member, target: Target?): Boolean = member.hasPermission(Permission.ADMINISTRATOR) ||
            (target?.teamRoleId != null && member.roles.any { it.idLong == target.teamRoleId })
    }
}
