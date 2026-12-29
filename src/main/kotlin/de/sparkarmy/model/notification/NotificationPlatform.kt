package de.sparkarmy.model.notification

/** Added: where notifications come from. The ordinals are stored, so new ones go last. */
enum class NotificationPlatform(val displayName: String) {
    YOUTUBE("YouTube"),
    TWITCH("Twitch")
}
