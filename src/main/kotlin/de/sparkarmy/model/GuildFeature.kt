package de.sparkarmy.model

import de.sparkarmy.data.BitField

@Suppress("unused")
enum class GuildFeature(override val offset: Int, val identifier: String) : BitField {
    LEVELING(0, "Leveling"),
    MOD_TICKET(1, "Ticket-Function"),
    FEEDBACK(2, "Feedback-Function"),
    MODERATION(3, "Moderation-Feature"),
    PUNISHMENT(4, "Punishment-Function"),
    REACTIONROLE(5, "Reaction-Role"),
    HONEYPOT(6, "Honeypot"),
    LOGGING(7, "Logging-Feature"),
    MODERATION_LOG(8, "Moderation-Log"),
    // Added: YouTube and Twitch
    NOTIFICATIONS(9, "Notifications"),
    // Added: moving channels to an archive category
    ARCHIVE(10, "Archive"),
    // Added: words and patterns blocked by the AutoMod of Discord
    WORDFILTER(11, "Word-Filter"),
    // Added: deleting many messages, also regularly
    CLEAN(12, "Clean");

    companion object {
        /** Added: what admins can turn on with /features. The two others do nothing yet. */
        val CONFIGURABLE: List<GuildFeature> = entries - LEVELING - MODERATION
    }
}