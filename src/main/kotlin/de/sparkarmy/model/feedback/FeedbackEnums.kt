package de.sparkarmy.model.feedback

/** Added: what feedback is about. The ordinals are stored, so new ones go last. */
enum class FeedbackCategory(val displayName: String) {
    DISCORD("Discord"),
    COMMUNITY_SERVER("Community-Server")
}

/** Added: what the team decided, named by the texts under "feedback_status". Votes only count while it is [undecided]. The ordinals are stored. */
enum class FeedbackStatus(val undecided: Boolean) {
    OPEN(true),
    IN_REVIEW(true),
    ACCEPTED(false),
    REJECTED(false),
    DONE(false)
}
