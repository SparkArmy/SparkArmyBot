package de.sparkarmy.service.logging

import de.sparkarmy.coroutines.newCoroutineScope
import de.sparkarmy.coroutines.timer
import io.github.freya022.botcommands.api.core.service.annotations.BService
import java.time.Duration
import java.time.OffsetDateTime
import kotlin.time.Duration.Companion.minutes

/**
 * Added: remembers recent messages, as Discord does not tell the old text of edited or deleted ones.
 *
 * Only in memory and limited in number and age, so no message contents end up in the database.
 * Messages past their age are deleted by a timer, not just once somebody asks for them (GDPR).
 */
@BService
class MessageCache {

    /**
     * [authorId] is null for bots and webhooks, whose messages are not logged. [text] is null if
     * the bot may not read message contents.
     */
    data class Entry(
        val guildId: Long,
        val authorId: Long?,
        val text: String?,
        val attachments: List<String> = emptyList(),
        val editedAt: OffsetDateTime? = null
    )

    private class Stored(val entry: Entry, val storedAt: Long)

    internal var maxAge: Duration = Duration.ofHours(24)
    internal var maxSize = 10_000

    // In insertion order, so the oldest messages come first.
    private val messages = LinkedHashMap<Long, Stored>()

    init {
        newCoroutineScope<MessageCache>().timer(CLEANUP_INTERVAL) { removeOld() }
    }

    /** Number of messages in memory, including those which are about to be deleted. */
    @get:Synchronized
    internal val size: Int get() = messages.size

    @Synchronized
    fun put(messageId: Long, entry: Entry) {
        // An edited message keeps its age.
        val storedAt = messages[messageId]?.storedAt ?: System.nanoTime()
        messages[messageId] = Stored(entry, storedAt)
        removeOld()
    }

    @Synchronized
    fun get(messageId: Long): Entry? {
        removeOld()
        return messages[messageId]?.entry
    }

    @Synchronized
    fun remove(messageId: Long): Entry? {
        removeOld()
        return messages.remove(messageId)?.entry
    }

    /** Forgets all messages of a user, in every guild if [guildId] is null. */
    @Synchronized
    fun removeUser(userId: Long, guildId: Long?) {
        messages.values.removeIf { it.entry.authorId == userId && (guildId == null || it.entry.guildId == guildId) }
    }

    /** Forgets all messages of a guild, once it does not log them any more. */
    @Synchronized
    fun removeGuild(guildId: Long) {
        messages.values.removeIf { it.entry.guildId == guildId }
    }

    @Synchronized
    internal fun removeOld() {
        val now = System.nanoTime()
        val iterator = messages.values.iterator()
        while (iterator.hasNext()) {
            val oldest = iterator.next()
            if (messages.size <= maxSize && now - oldest.storedAt <= maxAge.toNanos()) return
            iterator.remove()
        }
    }

    private companion object {
        val CLEANUP_INTERVAL = 1.minutes
    }
}
