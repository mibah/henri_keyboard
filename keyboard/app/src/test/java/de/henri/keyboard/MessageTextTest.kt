package de.henri.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MessageTextTest {
    private fun t(s: String) = TextPart(s)
    private fun d(s: String) = TextPart(s, fromDescription = true)

    @Test
    fun uhrzeitUndHaekchenWerdenNichtVorgelesen() {
        assertEquals("Kommst du morgen?", MessageText.spoken(listOf(t("Kommst du morgen?"), t("14:32"), d("Gelesen"))))
        assertEquals("Hallo", MessageText.spoken(listOf(t("Hallo"), t("9:05 PM"))))
    }

    @Test
    fun absenderInGruppenBleibt() {
        assertEquals("Anna. Bis gleich", MessageText.spoken(listOf(t("Anna"), t("Bis gleich"), t("18:00"))))
    }

    @Test
    fun eineNachrichtAusNurEinerUhrzeitGehtNichtVerloren() {
        assertEquals("14:30", MessageText.spoken(listOf(t("14:30"))))
    }

    @Test
    fun statuswortAlsNachrichtWirdVorgelesen() {
        assertEquals("Gelesen", MessageText.spoken(listOf(t("Gelesen"), t("10:00"), d("Zugestellt"))))
    }

    @Test
    fun ohneTextGibtEsNichts() {
        assertNull(MessageText.spoken(emptyList()))
        assertNull(MessageText.spoken(listOf(t("  "), d("Gelesen"))))
    }

    @Test
    fun sehrLangeTexteWerdenBegrenzt() {
        assertEquals(MessageText.MAX_CHARS, MessageText.spoken(listOf(t("a".repeat(5000))))!!.length)
    }
}
