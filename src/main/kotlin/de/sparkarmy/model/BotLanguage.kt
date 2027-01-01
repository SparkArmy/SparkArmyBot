package de.sparkarmy.model

/** Added: languages for the public texts of a server. The ordinals are stored, so new ones go last. */
enum class BotLanguage(val displayName: String, internal val file: String) {
    GERMAN("Deutsch", "EventMessages_de.json"),
    ENGLISH("English", "EventMessages_en_US.json")
}

/** Added: choices of `/language`. [language] is null if the one of the server is used. */
enum class LanguageChoice(val displayName: String, val language: BotLanguage?) {
    AUTOMATIC("Auto", null),
    GERMAN(BotLanguage.GERMAN.displayName, BotLanguage.GERMAN),
    ENGLISH(BotLanguage.ENGLISH.displayName, BotLanguage.ENGLISH)
}
