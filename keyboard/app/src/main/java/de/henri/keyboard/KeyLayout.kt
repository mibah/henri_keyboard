package de.henri.keyboard

/** Aufbau der Tastatur. Tastatur, Vorschau und Kalibrierung nutzen dieselben Angaben, damit sie deckungsgleich sind. */
object KeyLayout {
    val letters = listOf(
        listOf("q", "w", "e", "r", "t", "z", "u", "i", "o", "p", "ü"),
        listOf("a", "s", "d", "f", "g", "h", "j", "k", "l", "ö", "ä"),
        listOf("y", "x", "c", "v", "b", "n", "m", "ß")
    )

    const val SIDE_WEIGHT = 1.4f // ⇧ ⌫ 123 ↵
    const val SPACE_WEIGHT = 4.5f

    /** Alle vier Reihen als (Beschriftung, Breitenanteil), wie sie bei den Buchstaben zu sehen sind. */
    val weighted: List<List<Pair<String, Float>>> = listOf(
        letters[0].map { it to 1f },
        letters[1].map { it to 1f },
        listOf("⇧" to SIDE_WEIGHT) + letters[2].map { it to 1f } + listOf("⌫" to SIDE_WEIGHT),
        listOf("123" to SIDE_WEIGHT, "," to 1f, "Leerzeichen" to SPACE_WEIGHT, "." to 1f, "↵" to SIDE_WEIGHT)
    )

    const val AI_BAR_DP = 56
    val aiBar = listOf("✏️" to 1.2f, "🔊" to 1f, "✅" to 1.2f)
}
