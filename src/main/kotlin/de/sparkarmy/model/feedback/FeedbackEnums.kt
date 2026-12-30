package de.sparkarmy.model.feedback

/** Added: what feedback is about. The ordinals are stored, so new ones go last. */
enum class FeedbackCategory(val displayName: String) {
    DISCORD("Discord"),
    COMMUNITY_SERVER("Community-Server")
}

/** Added: what the team decided. Votes only count while it is [undecided]. The ordinals are stored. */
enum class FeedbackStatus(val displayName: String, val undecided: Boolean) {
    OPEN("Offen", true),
    IN_REVIEW("In Prüfung", true),
    ACCEPTED("Angenommen", false),
    REJECTED("Abgelehnt", false),
    DONE("Umgesetzt", false)
}
