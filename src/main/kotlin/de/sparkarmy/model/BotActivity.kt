package de.sparkarmy.model

// The position is stored in the database, so new entries may only be added at the end.
@Suppress("unused")
// Added: displayName for the choices of `/bot-status`.
enum class BotActivity(val offset: Int, val displayName: String) {
    UNKNOWN(0, "Unbekannt"),
    PLAYING(1, "Spielt"),
    STREAMING(2, "Streamt"),
    LISTENING(3, "Hört"),
    WATCHING(4, "Schaut"),
    CUSTOM(5, "Eigener Text"),
    COMPETING(6, "Tritt an in"),
}
