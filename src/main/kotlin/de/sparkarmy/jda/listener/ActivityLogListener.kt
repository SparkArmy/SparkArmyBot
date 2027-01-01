package de.sparkarmy.jda.listener

import de.sparkarmy.config.Discord
import de.sparkarmy.coroutines.newCoroutineScope
import de.sparkarmy.model.LogChannelType
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LogMessages
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.logging.MessageCache
import io.github.freya022.botcommands.api.core.annotations.BEventListener
import io.github.freya022.botcommands.api.core.annotations.BEventListener.RunMode
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.events.GenericEvent
import net.dv8tion.jda.api.events.guild.GuildLeaveEvent
import net.dv8tion.jda.api.events.guild.member.update.GuildMemberUpdateNicknameEvent
import net.dv8tion.jda.api.events.message.MessageBulkDeleteEvent
import net.dv8tion.jda.api.events.message.MessageDeleteEvent
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import net.dv8tion.jda.api.events.message.MessageUpdateEvent
import net.dv8tion.jda.api.events.message.react.GenericMessageReactionEvent
import net.dv8tion.jda.api.events.message.react.MessageReactionAddEvent
import net.dv8tion.jda.api.events.message.react.MessageReactionRemoveAllEvent
import net.dv8tion.jda.api.events.message.react.MessageReactionRemoveEmojiEvent
import net.dv8tion.jda.api.events.message.react.MessageReactionRemoveEvent
import net.dv8tion.jda.api.events.user.update.UserUpdateGlobalNameEvent
import net.dv8tion.jda.api.events.user.update.UserUpdateNameEvent
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import java.time.Duration
import java.time.OffsetDateTime

private val logger = KotlinLogging.logger {}

/**
 * Added: posts edited and deleted messages and reactions to the MESSAGE log channel, and name
 * changes to the USER one. New messages are only remembered, to know their author and text later.
 *
 * Only active for guilds with the LOGGING feature and the respective channel. Bots, webhooks and
 * everything inside log channels are left out, otherwise the logs would log themselves.
 */
@BService
class ActivityLogListener(
    private val loggingService: LoggingService,
    private val logMessageSender: LogMessageSender,
    private val messages: MessageCache,
    private val config: Discord
) {

    // Listeners run concurrently, but e.g. a message has to be stored before its deletion is
    // handled. So the events are only taken in here, and processed one after another.
    private val events = Channel<GenericEvent>(Channel.UNLIMITED)

    init {
        newCoroutineScope<ActivityLogListener>().launch {
            for (event in events) {
                try {
                    process(event)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    logger.error(e) { "Failed to log ${event.javaClass.simpleName}" }
                }
            }
        }
    }

    // BLOCKING keeps the order of the events; adding them to the channel does not wait.
    @BEventListener(mode = RunMode.BLOCKING)
    fun onMessage(event: MessageReceivedEvent) = enqueue(event)

    @BEventListener(mode = RunMode.BLOCKING)
    fun onEdit(event: MessageUpdateEvent) = enqueue(event)

    @BEventListener(mode = RunMode.BLOCKING)
    fun onDelete(event: MessageDeleteEvent) = enqueue(event)

    @BEventListener(mode = RunMode.BLOCKING)
    fun onBulkDelete(event: MessageBulkDeleteEvent) = enqueue(event)

    @BEventListener(mode = RunMode.BLOCKING)
    fun onReactionAdd(event: MessageReactionAddEvent) = enqueue(event)

    @BEventListener(mode = RunMode.BLOCKING)
    fun onReactionRemove(event: MessageReactionRemoveEvent) = enqueue(event)

    @BEventListener(mode = RunMode.BLOCKING)
    fun onReactionRemoveAll(event: MessageReactionRemoveAllEvent) = enqueue(event)

    @BEventListener(mode = RunMode.BLOCKING)
    fun onReactionRemoveEmoji(event: MessageReactionRemoveEmojiEvent) = enqueue(event)

    @BEventListener(mode = RunMode.BLOCKING)
    fun onNickname(event: GuildMemberUpdateNicknameEvent) = enqueue(event)

    @BEventListener(mode = RunMode.BLOCKING)
    fun onUserName(event: UserUpdateNameEvent) = enqueue(event)

    @BEventListener(mode = RunMode.BLOCKING)
    fun onGlobalName(event: UserUpdateGlobalNameEvent) = enqueue(event)

    // Added: the messages of a server the bot left are of no use any more.
    @BEventListener(mode = RunMode.BLOCKING)
    fun onGuildLeave(event: GuildLeaveEvent) = enqueue(event)

    private fun enqueue(event: GenericEvent) {
        events.trySend(event)
    }

    internal suspend fun process(event: GenericEvent) {
        when (event) {
            is MessageReceivedEvent -> if (event.isFromGuild) remember(event)
            is MessageUpdateEvent -> if (event.isFromGuild) edited(event)
            is MessageDeleteEvent -> if (event.isFromGuild) deleted(event)
            is MessageBulkDeleteEvent -> bulkDeleted(event)
            is GenericMessageReactionEvent -> if (event.isFromGuild) reaction(event)
            is MessageReactionRemoveAllEvent -> if (event.isFromGuild) {
                val target = messageTarget(event.guild, event.channel.idLong) ?: return
                post(target, LogMessages.of(event.guild.idLong).reactionsCleared(event.channel.idLong, event.jumpUrl, null))
            }
            is MessageReactionRemoveEmojiEvent -> if (event.isFromGuild) {
                val target = messageTarget(event.guild, event.channel.idLong) ?: return
                post(target, LogMessages.of(event.guild.idLong).reactionsCleared(event.channel.idLong, event.jumpUrl, event.emoji.formatted))
            }
            is GuildLeaveEvent -> messages.removeGuild(event.guild.idLong)
            is GuildMemberUpdateNicknameEvent -> {
                val target = target(event.guild, LogChannelType.USER) ?: return
                post(target, LogMessages.of(event.guild.idLong).nameChanged("nickname", event.user.idLong, event.oldNickname, event.newNickname))
            }
            // These belong to no guild, so they are posted in all the user shares with the bot.
            is UserUpdateNameEvent ->
                userNameChanged(event.jda.getMutualGuilds(event.user), "username", event.user.idLong, event.oldName, event.newName)
            is UserUpdateGlobalNameEvent ->
                userNameChanged(event.jda.getMutualGuilds(event.user), "display_name", event.user.idLong, event.oldGlobalName, event.newGlobalName)
        }
    }

    /** Only while the log is in use. Also messages of bots, to recognise them when they are deleted. */
    private suspend fun remember(event: MessageReceivedEvent) {
        if (messageTarget(event.guild, event.channel.idLong) == null) return
        messages.put(event.message.idLong, entryOf(event.guild, event.message))
    }

    private suspend fun edited(event: MessageUpdateEvent) {
        val target = messageTarget(event.guild, event.channel.idLong) ?: return
        val message = event.message
        val entry = entryOf(event.guild, message)
        val old = messages.get(message.idLong)
        messages.put(message.idLong, entry)

        val authorId = entry.authorId ?: return
        // Discord also sends this event for link previews, pins and the like.
        // The time also tells if the bot may not read the text.
        val edited = if (old != null) old.editedAt != entry.editedAt else wasJustEdited(message)
        if (edited) {
            post(target, LogMessages.of(event.guild.idLong).messageEdited(authorId, event.channel.idLong, message.jumpUrl, old?.text, entry.text))
        }
    }

    private fun wasJustEdited(message: Message): Boolean =
        message.timeEdited?.isAfter(OffsetDateTime.now().minus(EDIT_WINDOW)) == true

    private suspend fun deleted(event: MessageDeleteEvent) {
        // Added: old messages deleted by /clean, which are logged together.
        if (messages.isDeletionIgnored(event.messageIdLong)) {
            messages.remove(event.messageIdLong)
            return
        }
        val target = messageTarget(event.guild, event.channel.idLong) ?: return
        val entry = messages.remove(event.messageIdLong)
        if (entry != null && entry.authorId == null) return
        post(target, LogMessages.of(event.guild.idLong).messageDeleted(entry, event.channel.idLong))
    }

    private suspend fun bulkDeleted(event: MessageBulkDeleteEvent) {
        val target = messageTarget(event.guild, event.channel.idLong) ?: return
        val entries = event.messageIds.map { messages.remove(it.toLong()) }
            .filterNot { it != null && it.authorId == null }
        if (entries.isEmpty()) return
        post(target, LogMessages.of(event.guild.idLong).messagesDeleted(entries.size, entries.filterNotNull(), event.channel.idLong))
    }

    private suspend fun reaction(event: GenericMessageReactionEvent) {
        if (event.user?.isBot == true) return
        val target = messageTarget(event.guild, event.channel.idLong) ?: return
        val added = event is MessageReactionAddEvent
        post(target, LogMessages.of(event.guild.idLong).reaction(added, event.userIdLong, event.channel.idLong, event.jumpUrl, event.emoji.formatted))
    }

    private suspend fun userNameChanged(guilds: List<Guild>, kind: String, userId: Long, old: String?, new: String?) {
        for (guild in guilds) {
            val target = target(guild, LogChannelType.USER) ?: continue
            post(target, LogMessages.of(guild.idLong).nameChanged(kind, userId, old, new))
        }
    }

    private fun entryOf(guild: Guild, message: Message): MessageCache.Entry {
        val ignored = message.author.isBot || message.isWebhookMessage
        // The contents of bots are never shown, so they are not kept either.
        if (ignored) return MessageCache.Entry(guild.idLong, null, null)
        val authorId = message.author.idLong
        // Without the intent the text is always empty, which would look like a message without text.
        if (!config.messageContent) return MessageCache.Entry(guild.idLong, authorId, null, editedAt = message.timeEdited)
        return MessageCache.Entry(
            guild.idLong, authorId, message.contentRaw, message.attachments.map { it.fileName }, message.timeEdited
        )
    }

    /** The MESSAGE log channel, or null if it is not set or [sourceId] is itself a log channel. */
    private suspend fun messageTarget(guild: Guild, sourceId: Long): GuildMessageChannel? {
        if (sourceId in loggingService.getActiveChannels(guild.idLong).values) return null
        return target(guild, LogChannelType.MESSAGE)
    }

    private suspend fun target(guild: Guild, type: LogChannelType): GuildMessageChannel? =
        loggingService.getActiveChannels(guild.idLong)[type]
            ?.let { guild.getChannelById(GuildMessageChannel::class.java, it) }
            ?.takeIf { it.canTalk() }

    private fun post(target: GuildMessageChannel, message: MessageCreateData) =
        logMessageSender.enqueue(listOf(target), message)

    private companion object {
        /** An unknown message counts as edited if that happened this recently. */
        val EDIT_WINDOW: Duration = Duration.ofMinutes(1)
    }
}
