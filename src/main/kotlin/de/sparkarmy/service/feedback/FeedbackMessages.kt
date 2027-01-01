package de.sparkarmy.service.feedback

import de.sparkarmy.model.feedback.FeedbackStatus
import de.sparkarmy.service.feedback.FeedbackService.Feedback
import de.sparkarmy.service.language.Texts
import de.sparkarmy.service.logging.LogMessages
import dev.freya02.botcommands.jda.ktx.messages.MessageCreate
import net.dv8tion.jda.api.components.actionrow.ActionRowChildComponent
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import java.awt.Color

/** Added: the public message of feedback, in the language of the server. */
object FeedbackMessages {

    /** All limits together stay below the 4000 characters of a message. */
    fun feedback(feedback: Feedback, buttons: List<ActionRowChildComponent>, texts: Texts): MessageCreateData =
        MessageCreate(useComponentsV2 = true) {
            container {
                accentColor = color(feedback.status)
                text("### ${LogMessages.userText(feedback.title, FeedbackService.MAX_TITLE_LENGTH) ?: "Feedback"}")
                text(feedback.text)
                separator()
                text(
                    listOfNotNull(
                        "**${texts["field.category"]}:** ${feedback.category.displayName}",
                        feedback.authorId?.let { "**${texts["feedback.from"]}:** <@$it>" },
                        "**${texts["field.status"]}:** ${texts["feedback_status.${feedback.status.name.lowercase()}"]}",
                        feedback.comment?.let { "**${texts["feedback.answer"]}:** $it" },
                        "**${texts["feedback.votes"]}:** 👍 ${feedback.votesFor} · 👎 ${feedback.votesAgainst}"
                    ).joinToString("\n")
                )
                if (buttons.isNotEmpty()) actionRow(buttons)
            }
        }

    /** Replaces feedback whose author asked for the erasure of their data. */
    fun erased(texts: Texts): MessageCreateData = MessageCreate(useComponentsV2 = true) {
        container {
            accentColor = Color(0x95, 0xA5, 0xA6)
            text(erasedTitle(texts))
        }
    }

    fun erasedTitle(texts: Texts): String = texts["feedback.erased"]

    private fun color(status: FeedbackStatus) = when (status) {
        FeedbackStatus.OPEN -> Color(0x34, 0x98, 0xDB)
        FeedbackStatus.IN_REVIEW -> Color(0xF1, 0xC4, 0x0F)
        FeedbackStatus.ACCEPTED, FeedbackStatus.DONE -> Color(0x2E, 0xCC, 0x71)
        FeedbackStatus.REJECTED -> Color(0xE7, 0x4C, 0x3C)
    }
}
