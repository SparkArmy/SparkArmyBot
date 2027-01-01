package de.sparkarmy.model.ticket

/** Added: how a multi panel shows its panels. The ordinals are stored, so new ones go last. */
enum class MultiPanelLayout(val displayName: String) {
    /** All descriptions, then all buttons or the menu. */
    LIST("List"),

    /** The button of each panel is next to its description. */
    BESIDE("Button next to text"),

    /** The descriptions are in up to three columns, one below the other on phones. */
    COLUMNS("Texts side by side")
}
