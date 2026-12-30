package de.sparkarmy.jda.interaction

import dev.freya02.botcommands.jda.ktx.coroutines.await
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback

/** More would only flood the channel, nobody reads that far. */
internal const val MAX_LIST_MESSAGES = 5

/**
 * Added: answers with a list only the user can see. Long lists are split into several messages, as
 * Discord rejects any above 2000 characters and the command failed.
 */
suspend fun IReplyCallback.replyLines(lines: List<String>) {
    val messages = splitLines(lines)
    val hook = reply(messages.first()).setAllowedMentions(emptyList<Message.MentionType>()).setEphemeral(true).await()
    messages.drop(1).forEach {
        hook.sendMessage(it).setAllowedMentions(emptyList<Message.MentionType>()).setEphemeral(true).await()
    }
}

/** Whole lines only; the last message ends with "…" if something had to be left out. */
internal fun splitLines(lines: List<String>, maxLength: Int = Message.MAX_CONTENT_LENGTH): List<String> {
    // Two characters are reserved for the "…" in its own line.
    val limit = maxLength - 2
    val messages = mutableListOf<StringBuilder>()
    for (line in lines) {
        val text = line.take(limit)
        val current = messages.lastOrNull()
        if (current != null && current.length + 1 + text.length <= limit) current.append('\n').append(text)
        else messages += StringBuilder(text)
    }
    if (messages.size <= MAX_LIST_MESSAGES) return messages.map { it.toString() }
    return messages.take(MAX_LIST_MESSAGES).mapIndexed { index, text ->
        if (index == MAX_LIST_MESSAGES - 1) "$text\n…" else text.toString()
    }
}
