package de.henri.keyboard

/** Ein Textstück aus einer Chat-Nachricht. [fromDescription]: stammt aus der Beschreibung für Vorlesehilfen. */
data class TextPart(val text: String, val fromDescription: Boolean = false)

/**
 * Macht aus den Textstücken einer lange gedrückten Nachricht den Satz zum Vorlesen. Ohne Android-Klassen,
 * damit es sich am Rechner testen lässt.
 */
object MessageText {
    private val time = Regex("""\d{1,2}:\d{2}(\s?[ap]\.?\s?m\.?)?""", RegexOption.IGNORE_CASE)

    // Häkchen-Status stehen als Beschreibung an der Nachricht und sollen nicht mitgelesen werden.
    private val status = setOf("gelesen", "zugestellt", "gesendet", "ausstehend", "read", "delivered", "sent", "pending")

    const val MAX_CHARS = 2000

    /** null = nichts zum Vorlesen. */
    fun spoken(parts: List<TextPart>): String? {
        val all = parts.map { it.copy(text = it.text.trim()) }.filter { it.text.isNotEmpty() }
        val useful = all.filterNot { it.fromDescription && it.text.lowercase() in status }
        // Uhrzeiten weglassen, außer die Nachricht besteht nur daraus („14:30“ als Antwort).
        val content = useful.filterNot { time.matches(it.text) }.ifEmpty { useful }
        val joined = content.map { it.text }.distinct().joinToString(". ")
        return joined.take(MAX_CHARS).ifEmpty { null }
    }
}
