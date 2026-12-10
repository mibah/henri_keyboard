package de.henri.keyboard

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.speech.tts.TextToSpeech
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Liest in WhatsApp die Nachricht vor, die lange gedrückt wird. Nochmal lange drücken oder etwas antippen stoppt.
 *
 * Datenschutz: Der Dienst bekommt nur Ereignisse von WhatsApp (siehe res/xml/read_aloud_service.xml),
 * der Text geht nur an die Sprachausgabe des Handys. Er wird weder gespeichert noch an den Server geschickt.
 */
class ReadAloudService : AccessibilityService() {

    private var tts: TextToSpeech? = null
    private var ready = false
    private var waiting: String? = null // Text, der kam, bevor die Sprachausgabe bereit war
    private var current: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        connectSpeech()
    }

    private fun connectSpeech() {
        ready = false
        tts?.shutdown()
        tts = TextToSpeech(this) { status ->
            if (status != TextToSpeech.SUCCESS) return@TextToSpeech
            tts?.language = Locale.GERMAN
            ready = true
            waiting?.let { say(it) }
            waiting = null
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> read(event)
            AccessibilityEvent.TYPE_VIEW_CLICKED -> stop()
        }
    }

    private fun read(event: AccessibilityEvent) {
        val parts = mutableListOf<TextPart>()
        event.source?.let { collect(it, parts, 0) }
        if (parts.isEmpty()) event.text.forEach { parts.add(TextPart(it.toString())) }
        val text = MessageText.spoken(parts)
        remember(this, parts.size, text != null)
        if (text == null) return
        if (text == current && tts?.isSpeaking == true) stop() else say(text)
    }

    private fun collect(node: AccessibilityNodeInfo, into: MutableList<TextPart>, depth: Int) {
        if (depth > MAX_DEPTH || into.size >= MAX_PARTS) return
        val text = node.text?.toString()
        val description = node.contentDescription?.toString()
        if (!text.isNullOrBlank()) into.add(TextPart(text))
        else if (!description.isNullOrBlank()) into.add(TextPart(description, fromDescription = true))
        for (i in 0 until node.childCount) node.getChild(i)?.let { collect(it, into, depth + 1) }
    }

    private fun say(text: String) {
        current = text
        if (!ready) {
            waiting = text
            return
        }
        tts?.setSpeechRate(Look.load(this).speechRate)
        if (tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "henri-vorlesen") != TextToSpeech.SUCCESS) {
            waiting = text // Sprachausgabe wurde beendet: neu verbinden, dann vorlesen
            connectSpeech()
        }
    }

    private fun stop() {
        waiting = null
        current = null
        tts?.stop()
    }

    override fun onInterrupt() = stop()

    override fun onDestroy() {
        tts?.shutdown()
        tts = null
        super.onDestroy()
    }

    companion object {
        private const val MAX_DEPTH = 8
        private const val MAX_PARTS = 40

        private fun prefs(c: Context) = c.getSharedPreferences("henri_read_aloud", Context.MODE_PRIVATE)

        /** Zur Fehlersuche: nur Uhrzeit und Anzahl der Textstücke, nie der Text selbst. */
        private fun remember(c: Context, parts: Int, spoken: Boolean) {
            val now = SimpleDateFormat("HH:mm:ss", Locale.GERMANY).format(Date())
            prefs(c).edit().putString(
                "last",
                "Letztes langes Drücken in WhatsApp: $now, $parts Textstücke" + if (spoken) ", vorgelesen" else ", nichts zum Vorlesen"
            ).apply()
        }

        fun lastResult(c: Context): String = prefs(c).getString("last", null)
            ?: "Noch kein langes Drücken aus WhatsApp angekommen."

        /** Ist der Dienst in den Android-Einstellungen eingeschaltet? */
        fun isOn(c: Context): Boolean {
            val manager = c.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
            return manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .any { it.resolveInfo.serviceInfo.packageName == c.packageName }
        }
    }
}
