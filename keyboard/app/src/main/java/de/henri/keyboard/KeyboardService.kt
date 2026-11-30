package de.henri.keyboard

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.InputType
import android.text.SpannableString
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.method.ScrollingMovementMethod
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Große, kontrastreiche QWERTZ-Tastatur mit KI-Korrektur:
 * Verbessern -> Vorschlag erscheint groß und wird vorgelesen -> Übernehmen ersetzt den Feldtext.
 * Gesendet wird nie automatisch.
 */
class KeyboardService : InputMethodService() {

    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var speaking = false
    private var utteranceCounter = 0
    private var currentUtterance = ""

    // Ansage beim Drücken von Verbessern: erst ganz sagen, dann das Ergebnis zeigen
    private var announcing = false
    private var announceUtterance = ""
    private var afterAnnouncement: (() -> Unit)? = null
    private val announceTimeout = Runnable { finishAnnouncement() }

    // Die drei KI-Knöpfe und (wenn eingeschaltet) alle Tasten: erst antippen markiert (Rand), nochmal antippen führt aus
    private var armedButton: TextView? = null
    private val disarmTimeout = Runnable { disarm() }

    // Rückmeldung beim Tippen: Klickton und Vibration
    private var sounds: SoundPool? = null
    private var clickId = 0
    private var clickLoaded = false
    private var vibrator: Vibrator? = null

    private lateinit var suggestionView: TextView
    private lateinit var scrollHint: TextView
    private lateinit var hintRow: LinearLayout
    private lateinit var spinner: Spinner
    private lateinit var speakButton: TextView
    private lateinit var aiBar: LinearLayout
    private lateinit var applyButton: TextView
    private lateinit var keysContainer: LinearLayout
    private lateinit var touchArea: TouchArea
    private var touchModel: TouchModel? = null // Tipphilfe bei Sehversatz; null = aus

    private var shift = false
    private var symbols = false
    private var suggestion: String? = null
    private var sourceText: String? = null
    private var requestId = 0

    // "Falsches Wort? Antippen, nochmal antippen": Kandidaten für die zuletzt angetippte Stelle
    private var candidates: List<String> = emptyList()
    private var candidateIndex = 0
    private var candidateKey: String? = null // Text vor dem Wort; erkennt dieselbe Stelle wieder
    private val rejected = mutableListOf<String>()
    private var rewordBusy = false

    // Markierte Stelle aus mehreren Wörtern (grün): eigener Zustand, unabhängig vom Einzelwort (gelb)
    private var passage: IntRange? = null
    private var passageOptions: List<String> = emptyList()
    private var passageIndex = 0
    private val passageRejected = mutableListOf<String>()
    private var passageBusy = false
    private var multiSelecting = false // Finger liegt nach langem Druck und zieht gerade
    private var multiAnchor: IntRange? = null // Wort, an dem das Ziehen begonnen hat
    private var selection: IntRange? = null // markiertes (gelbes) Wort im Vorschlag
    private val letterKeys = mutableListOf<Pair<TextView, String>>()

    // Aussehen und Bedienung aus den Einstellungen der Henri-App (Standard = bisheriges Aussehen)
    private lateinit var look: Look
    private val bg get() = look.bg
    private val keyBg get() = look.keyBg
    private val specialBg get() = look.specialBg
    private val stopBg get() = look.btnStop

    override fun onCreate() {
        super.onCreate()
        look = Look.load(this)
        touchModel = TouchSettings.active(this)
        initTts()
        initFeedback()
    }

    private fun initFeedback() {
        vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            sounds = SoundPool.Builder().setMaxStreams(4).setAudioAttributes(attrs).build().also { pool ->
                pool.setOnLoadCompleteListener { _, id, status -> if (status == 0 && id == clickId) clickLoaded = true }
                clickId = pool.load(this, R.raw.key_click, 1)
            }
        } catch (e: Exception) {
            sounds = null // ohne Ton weiterarbeiten, Tippen geht trotzdem
        }
    }

    /**
     * Verbindet mit der Sprachengine. Wird auch gebraucht, wenn Android die Engine zwischendurch beendet
     * ("not bound to TTS engine"): Dann muss neu verbunden werden, sonst bleibt die Tastatur stumm.
     */
    private fun initTts(onReady: (() -> Unit)? = null) {
        ttsReady = false
        tts?.shutdown()
        tts = TextToSpeech(this) { status ->
            main.post {
                if (status != TextToSpeech.SUCCESS) {
                    ttsReady = false
                    return@post
                }
                tts?.language = Locale.GERMAN
                tts?.setSpeechRate(look.speechRate)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) = utteranceEnded(utteranceId)
                    override fun onStop(utteranceId: String?, interrupted: Boolean) = utteranceEnded(utteranceId)

                    @Deprecated("Pflicht-Override der Basisklasse")
                    override fun onError(utteranceId: String?) = utteranceEnded(utteranceId)
                })
                ttsReady = true
                onReady?.invoke()
            }
        }
    }

    override fun onDestroy() {
        main.removeCallbacks(announceTimeout)
        main.removeCallbacks(disarmTimeout)
        sounds?.release()
        tts?.shutdown()
        executor.shutdownNow()
        super.onDestroy()
    }

    override fun onCreateInputView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(4), dp(4), dp(4), dp(6))
        }

        suggestionView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, look.suggestionSp)
            setTextColor(look.panelText)
            setBackgroundColor(look.panelBg)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            maxLines = 6
            // Lange Vorschläge: im Feld wischen. Kein Scrollbalken: der per Code eingeschaltete
            // Balken hat die Tastatur beim Zeichnen zum Absturz gebracht.
            movementMethod = ScrollingMovementMethod.getInstance()
            visibility = View.GONE
            val gestures = GestureDetector(this@KeyboardService, object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    onWordTap(e.x, e.y)
                    return true
                }

                override fun onLongPress(e: MotionEvent) {
                    startMultiSelect(e)
                }
            })
            // Normal behandelt das Feld Wischen selbst (Scrollen). Nur nach einem langen Druck
            // (Mehrfach-Auswahl) übernehmen wir die Berührung, bis der Finger losgelassen wird.
            setOnTouchListener { _, ev ->
                gestures.onTouchEvent(ev)
                if (multiSelecting) {
                    dragSelect(ev)
                    true
                } else {
                    false
                }
            }
        }
        root.addView(suggestionView, LinearLayout.LayoutParams(-1, -2))

        hintRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(look.panelBg)
            setPadding(dp(12), 0, dp(12), dp(6))
            visibility = View.GONE
        }
        spinner = Spinner(this, look.hlSingle).apply { visibility = View.GONE }
        hintRow.addView(spinner, LinearLayout.LayoutParams(dp(22), dp(22)).apply { rightMargin = dp(10) })
        scrollHint = TextView(this).apply {
            text = HINT_SELECT
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(look.hintText)
        }
        hintRow.addView(scrollHint, LinearLayout.LayoutParams(-2, -2))
        root.addView(hintRow, LinearLayout.LayoutParams(-1, -2))

        touchArea = TouchArea(this).apply { model = touchModel }
        root.addView(touchArea, LinearLayout.LayoutParams(-1, -2))

        aiBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        aiBar.addView(bigButton(ICON_IMPROVE, "Verbessern", look.btnImprove) { improve() }, weighted(1.2f))
        // Läuft gerade das Vorlesen, hält ein einziges Tippen es sofort an (kein zweites Tippen nötig).
        speakButton = bigButton(ICON_SPEAK, "Vorlesen", look.btnSpeak, needsConfirm = { !speaking }) { speakCurrent() }
        aiBar.addView(speakButton, weighted(1f))
        applyButton = bigButton(ICON_APPLY, "Übernehmen", look.btnApply) { applySuggestion() }
        aiBar.addView(applyButton, weighted(1.2f))
        touchArea.addView(aiBar, LinearLayout.LayoutParams(-1, dp(KeyLayout.AI_BAR_DP)))

        keysContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        touchArea.addView(keysContainer, LinearLayout.LayoutParams(-1, -2))
        buildKeys()
        refreshApplyButton()
        return root
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        // Wurde in der App etwas am Aussehen geändert, die Tastatur damit neu aufbauen.
        val fresh = Look.load(this)
        val freshTouch = TouchSettings.active(this)
        if (fresh != look || freshTouch != touchModel) {
            look = fresh
            touchModel = freshTouch
            tts?.setSpeechRate(look.speechRate)
            setInputView(onCreateInputView())
        }
        // In Passwortfeldern keine KI: Text würde sonst an den Server gehen.
        aiBar.visibility = if (isPasswordField(info)) View.GONE else View.VISIBLE
        clearSuggestion()
        updateShiftFromCaps()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        stopSpeaking()
        clearSuggestion()
        super.onFinishInputView(finishingInput)
    }

    private fun isPasswordField(info: EditorInfo): Boolean {
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val v = info.inputType and InputType.TYPE_MASK_VARIATION
        return when (cls) {
            InputType.TYPE_CLASS_TEXT ->
                v == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    v == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    v == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> v == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    // ---------- KI-Funktionen ----------

    private fun fieldText(): String? {
        val ic = currentInputConnection ?: return null
        val before = ic.getTextBeforeCursor(MAX_CHARS, 0)?.toString().orEmpty()
        val after = ic.getTextAfterCursor(MAX_CHARS, 0)?.toString().orEmpty()
        return before + after
    }

    private fun improve() {
        if (!Api.enabled(this)) { // in der Henri-App getrennt: Server wird nicht benutzt
            showStatus("Getrennt. In der Henri-App auf „Verbinden“ tippen.")
            return
        }
        val text = fieldText()
        if (text.isNullOrBlank()) {
            showStatus("Erst etwas schreiben, dann „Verbessern“.")
            return
        }
        val id = ++requestId
        showStatus("Einen Moment …")
        showBusy("$ANNOUNCE_TEXT …")
        startAnnouncement()
        executor.execute {
            val result = try {
                Api.correct(this, text)
            } catch (e: Exception) {
                null
            }
            main.post {
                if (id != requestId) return@post // inzwischen neuere Anfrage oder Feld gewechselt
                // Auch bei sehr schneller Antwort wird erst die Ansage zu Ende gesprochen, dann das Ergebnis gezeigt.
                whenAnnouncementDone {
                    if (id == requestId) showCorrection(text, result)
                }
            }
        }
    }

    private fun showCorrection(text: String, result: String?) {
        when {
            result == null -> showStatus("Keine Verbindung zum Server.")
            result == text -> showStatus("Schon in Ordnung: $text")
                .also { speak("Schon in Ordnung.") }
            else -> {
                sourceText = text
                suggestion = result
                resetRewordState()
                showSuggestionText(result)
                suggestionView.scrollTo(0, 0)
                suggestionView.visibility = View.VISIBLE
                suggestionView.post { resetHint() }
                refreshApplyButton()
                if (Api.autoSpeak(this)) speak(result)
            }
        }
    }

    // ---------- Ansage beim Verbessern ----------

    /** Sagt einmal den Text, der auch angezeigt wird (wenn in der App nicht abgeschaltet). Das Ergebnis erscheint erst danach. */
    private fun startAnnouncement() {
        finishAnnouncement(runPending = false) // eine noch laufende frühere Ansage verwerfen
        if (!look.announce || !ttsReady) return
        speak(ANNOUNCE_TEXT, retry = false)
        if (!ttsReady) return // die Sprachausgabe ließ sich nicht starten: nicht warten
        announceUtterance = currentUtterance
        announcing = true
        main.postDelayed(announceTimeout, ANNOUNCE_MAX_MS) // Sicherung: das Ergebnis darf nie ewig warten
    }

    private fun whenAnnouncementDone(block: () -> Unit) {
        if (announcing) afterAnnouncement = block else block()
    }

    private fun finishAnnouncement(runPending: Boolean = true) {
        announcing = false
        main.removeCallbacks(announceTimeout)
        val pending = afterAnnouncement
        afterAnnouncement = null
        if (runPending) pending?.invoke()
    }

    private fun applySuggestion() {
        val s = suggestion ?: return
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(MAX_CHARS, 0)?.toString().orEmpty()
        val after = ic.getTextAfterCursor(MAX_CHARS, 0)?.toString().orEmpty()
        if (before + after != sourceText) {
            showStatus("Der Text hat sich geändert. Bitte nochmal „Verbessern“.")
            return
        }
        ic.beginBatchEdit()
        ic.deleteSurroundingText(before.length, after.length)
        ic.commitText(s, 1)
        ic.endBatchEdit()
        stopSpeaking()
        clearSuggestion()
        updateShiftFromCaps()
    }

    /** Beim Lesen wird der Knopf zu „Stopp“. */
    private fun speakCurrent() {
        if (speaking) {
            stopSpeaking()
            return
        }
        val text = suggestion ?: fieldText()
        if (text.isNullOrBlank()) speak("Es ist noch nichts geschrieben.") else speak(text)
    }

    private fun speak(text: String, retry: Boolean = true) {
        if (!ttsReady) {
            if (retry) initTts { speak(text, retry = false) }
            return
        }
        currentUtterance = "henri-${++utteranceCounter}"
        setSpeaking(true)
        val result = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, currentUtterance)
        if (result != TextToSpeech.SUCCESS) {
            // Engine nicht mehr verbunden: einmal neu verbinden und noch einmal versuchen.
            setSpeaking(false)
            ttsReady = false
            if (retry) initTts { speak(text, retry = false) }
        }
    }

    private fun stopSpeaking() {
        tts?.stop()
        setSpeaking(false)
    }

    /** Ende einer Ansage; Meldungen einer schon abgelösten Ansage werden ignoriert. */
    private fun utteranceEnded(id: String?) {
        main.post {
            if (id == currentUtterance) setSpeaking(false)
            if (announcing && id == announceUtterance) finishAnnouncement()
        }
    }

    private fun setSpeaking(on: Boolean) {
        speaking = on
        if (!::speakButton.isInitialized) return
        speakButton.text = if (on) ICON_STOP else ICON_SPEAK
        speakButton.contentDescription = if (on) "Stopp" else "Vorlesen"
        val fill = if (on) stopBg else look.btnSpeak
        speakButton.tag = fill
        if (armedButton !== speakButton) { // ein markierter Knopf behält seine Markierungsfarbe
            (speakButton.background as? GradientDrawable)?.setColor(fill)
            speakButton.setTextColor(Look.onColor(fill))
        }
    }

    private fun showStatus(msg: String) {
        suggestion = null
        sourceText = null
        suggestionView.text = msg
        suggestionView.scrollTo(0, 0)
        suggestionView.visibility = View.VISIBLE
        hideHint()
        refreshApplyButton()
    }

    private fun clearSuggestion() {
        disarm()
        requestId++
        suggestion = null
        sourceText = null
        resetRewordState()
        if (::suggestionView.isInitialized) {
            suggestionView.text = ""
            suggestionView.scrollTo(0, 0)
            suggestionView.visibility = View.GONE
            hideHint()
            refreshApplyButton()
        }
    }

    // ---------- Falsches Wort ersetzen ----------

    private fun resetRewordState() {
        candidates = emptyList()
        candidateIndex = 0
        candidateKey = null
        rejected.clear()
        rewordBusy = false
        selection = null
        resetPassageState()
    }

    /** Zeigt den Vorschlag; ein geändertes Wort ([hlStart] bis [hlEnd]) wird gelb markiert. */
    private fun showSuggestionText(text: String, hlStart: Int = -1, hlEnd: Int = -1, color: Int = look.hlSingle) {
        val styled = SpannableString(text)
        if (hlStart in 0 until hlEnd) {
            styled.setSpan(BackgroundColorSpan(color), hlStart, hlEnd, 0)
            styled.setSpan(ForegroundColorSpan(look.hlText), hlStart, hlEnd, 0)
        }
        suggestionView.text = styled
    }

    private fun resetHint() {
        val base = if (selection != null) hintRenew() else HINT_SELECT
        scrollHint.text = if (suggestionView.canScrollVertically(1)) "$base  ·  ↕ Mehr Text: wischen" else base
        spinner.visibility = View.GONE
        hintRow.visibility = if (suggestion == null) View.GONE else View.VISIBLE
    }

    private fun showHint(msg: String) {
        scrollHint.text = msg
        spinner.visibility = View.GONE
        hintRow.visibility = View.VISIBLE
    }

    /** Hinweiszeile mit sich drehendem Kreis: zeigt, dass der Server gerade arbeitet. */
    private fun showBusy(msg: String) {
        scrollHint.text = msg
        spinner.visibility = View.VISIBLE
        hintRow.visibility = View.VISIBLE
    }

    private fun hideHint() {
        spinner.visibility = View.GONE
        hintRow.visibility = View.GONE
    }

    private fun isWordChar(c: Char) = c.isLetterOrDigit() || c == '\'' || c == '’'

    /** Das Wort an der Textposition [offset]; ein Tipp direkt hinter ein Wort zählt zu ihm. */
    private fun wordRange(text: String, offset: Int): IntRange? {
        var i = offset.coerceIn(0, text.length)
        if (i >= text.length || !isWordChar(text[i])) i--
        if (i < 0 || !isWordChar(text[i])) return null
        var start = i
        while (start > 0 && isWordChar(text[start - 1])) start--
        var end = i
        while (end < text.length - 1 && isWordChar(text[end + 1])) end++
        return start..end
    }

    /** Der Text ab dem Anfang des Satzes, in dem [start] liegt, bis zum Ende. */
    private fun fromSentenceStart(text: String, start: Int): String {
        var s = start
        while (s > 0 && text[s - 1] !in ".!?\n") s--
        return text.substring(s).trim()
    }

    /** Erster Tipp markiert ein Wort gelb, ein zweiter Tipp auf das markierte Wort ersetzt es. */
    private fun onWordTap(x: Float, y: Float) {
        val text = suggestion ?: return // nur im Vorschlag, nicht bei Statusmeldungen
        if (rewordBusy || passageBusy) return
        // Grüne Stelle (mehrere Wörter): eigener Zweig. Ein Tipp daneben hebt sie auf, danach gilt
        // die Einzelwort-Logik unverändert.
        val green = passage
        if (green != null) {
            if (suggestionView.getOffsetForPosition(x, y) in green.first..(green.last + 1)) {
                renewPassage(text, green)
                return
            }
            resetPassageState()
        }
        val range = wordRange(text, suggestionView.getOffsetForPosition(x, y))
        when {
            range == null -> selectWord(text, null)
            range != selection -> selectWord(text, range)
            else -> renewWord(text, range)
        }
    }

    private fun selectWord(text: String, range: IntRange?) {
        selection = range
        showSuggestionText(text, range?.first ?: -1, (range?.last ?: -2) + 1)
        resetHint()
        if (range != null && Api.autoSpeak(this)) speak(text.substring(range.first, range.last + 1))
    }

    private fun renewWord(text: String, range: IntRange) {
        val before = text.substring(0, range.first)
        val word = text.substring(range.first, range.last + 1)
        val after = text.substring(range.last + 1)

        // Andere Stelle: Kandidaten und abgelehnte Wörter beginnen von vorn.
        if (before != candidateKey) {
            resetRewordState()
            candidateKey = before
        }
        if (rejected.none { it.equals(word, ignoreCase = true) }) rejected.add(word)

        // Noch Kandidaten übrig: sofort das nächste einsetzen, ohne neue Anfrage.
        if (candidateIndex < candidates.size) {
            replaceWord(before, candidates[candidateIndex++], after)
            return
        }

        val source = sourceText ?: return
        val id = requestId
        val rejectedNow = rejected.toList()
        rewordBusy = true
        showBusy("Suche ein anderes Wort …")
        executor.execute {
            val result = try {
                Api.reword(this, source, before, word, after, rejectedNow)
            } catch (e: Exception) {
                null
            }
            main.post {
                if (id != requestId || suggestion != text) return@post // Vorschlag wurde inzwischen ersetzt
                rewordBusy = false
                when {
                    result == null -> showHint("Keine Verbindung zum Server.")
                    result.isEmpty() -> showHint("Kein anderes Wort gefunden.")
                    else -> {
                        candidates = result
                        candidateIndex = 0
                        replaceWord(before, candidates[candidateIndex++], after)
                    }
                }
            }
        }
    }

    private fun replaceWord(before: String, newWord: String, after: String) {
        val updated = before + newWord + after
        suggestion = updated
        selection = before.length until before.length + newWord.length
        showSuggestionText(updated, before.length, before.length + newWord.length)
        resetHint()
        suggestionView.post { // markiertes Wort in den sichtbaren Bereich holen
            val layout = suggestionView.layout ?: return@post
            val line = layout.getLineForOffset(before.length)
            val maxY = (layout.height + suggestionView.totalPaddingTop + suggestionView.totalPaddingBottom -
                suggestionView.height).coerceAtLeast(0)
            suggestionView.scrollTo(0, layout.getLineTop((line - 1).coerceAtLeast(0)).coerceAtMost(maxY))
        }
        // Ab dem Satz mit dem neuen Wort bis zum Ende weiterlesen
        if (Api.autoSpeak(this)) speak(fromSentenceStart(updated, before.length))
    }

    // ---------- Mehrere Wörter markieren und neu formulieren (grün) ----------

    private fun resetPassageState() {
        passage = null
        passageOptions = emptyList()
        passageIndex = 0
        passageRejected.clear()
        passageBusy = false
        multiSelecting = false
        multiAnchor = null
    }

    private fun wordCount(s: String) = s.split(Regex("\\s+")).count { it.isNotBlank() }

    /** Langer Druck auf ein Wort: Farbe blinkt kurz auf und wird grün, danach kann gezogen werden. */
    private fun startMultiSelect(e: MotionEvent) {
        val text = suggestion ?: return
        if (rewordBusy || passageBusy) return
        val range = wordRange(text, suggestionView.getOffsetForPosition(e.x, e.y)) ?: return
        resetRewordState() // alte Markierungen und Kandidaten (gelb und grün) gelten nicht mehr
        suggestionView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        // Das Feld soll seinen eigenen Berührungsvorgang (Scrollen, Drücken) abbrechen.
        val cancel = MotionEvent.obtain(e)
        cancel.action = MotionEvent.ACTION_CANCEL
        suggestionView.onTouchEvent(cancel)
        cancel.recycle()

        multiSelecting = true
        multiAnchor = range
        passage = range
        showSuggestionText(text, range.first, range.last + 1, Color.WHITE) // Aufblinken
        showHint(HINT_DRAG)
        main.postDelayed({
            val p = passage
            if (multiSelecting && p != null) showSuggestionText(text, p.first, p.last + 1, look.hlMulti)
        }, 140)
    }

    private fun dragSelect(ev: MotionEvent) {
        val text = suggestion
        if (text == null) {
            multiSelecting = false
            return
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                autoScrollWhileDragging(ev.y)
                val anchor = multiAnchor ?: return
                val here = wordRange(text, suggestionView.getOffsetForPosition(ev.x, ev.y)) ?: return
                val range = minOf(anchor.first, here.first)..maxOf(anchor.last, here.last)
                if (range != passage && wordCount(text.substring(range.first, range.last + 1)) <= MAX_SELECT_WORDS) {
                    passage = range
                    showSuggestionText(text, range.first, range.last + 1, look.hlMulti)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                multiSelecting = false
                multiAnchor = null
                val range = passage
                showHint(hintPassage())
                if (ev.actionMasked == MotionEvent.ACTION_UP && range != null && Api.autoSpeak(this)) {
                    speak(text.substring(range.first, range.last + 1))
                }
            }
        }
    }

    /** Am oberen oder unteren Rand des Feldes wandert der Text beim Ziehen mit. */
    private fun autoScrollWhileDragging(y: Float) {
        val layout = suggestionView.layout ?: return
        val maxY = (layout.height + suggestionView.totalPaddingTop + suggestionView.totalPaddingBottom -
            suggestionView.height).coerceAtLeast(0)
        val edge = dp(28)
        val step = dp(10)
        val target = when {
            y < edge -> suggestionView.scrollY - step
            y > suggestionView.height - edge -> suggestionView.scrollY + step
            else -> return
        }
        suggestionView.scrollTo(0, target.coerceIn(0, maxY))
    }

    /** Tipp auf die grüne Stelle: neue Formulierung; weitere Tipps zeigen die nächste Variante. */
    private fun renewPassage(text: String, range: IntRange) {
        val before = text.substring(0, range.first)
        val current = text.substring(range.first, range.last + 1)
        val after = text.substring(range.last + 1)
        if (passageRejected.none { it.equals(current, ignoreCase = true) }) passageRejected.add(current)

        if (passageIndex < passageOptions.size) {
            replacePassage(before, passageOptions[passageIndex++], after)
            return
        }

        val source = sourceText ?: return
        val id = requestId
        val rejectedNow = passageRejected.toList()
        passageBusy = true
        showBusy("Suche eine andere Formulierung …")
        executor.execute {
            val result = try {
                Api.rephrase(this, source, before, current, after, rejectedNow)
            } catch (e: Exception) {
                null
            }
            main.post {
                if (id != requestId || suggestion != text) return@post // Vorschlag wurde inzwischen ersetzt
                passageBusy = false
                when {
                    result == null -> showHint("Keine Verbindung zum Server.")
                    result.isEmpty() -> showHint("Kein anderer Vorschlag gefunden.")
                    else -> {
                        passageOptions = result
                        passageIndex = 0
                        replacePassage(before, passageOptions[passageIndex++], after)
                    }
                }
            }
        }
    }

    private fun replacePassage(before: String, newText: String, after: String) {
        val updated = before + newText + after
        suggestion = updated
        passage = before.length until before.length + newText.length
        showSuggestionText(updated, before.length, before.length + newText.length, look.hlMulti)
        showHint(hintPassage())
        suggestionView.post { // Neue Stelle in den sichtbaren Bereich holen
            val layout = suggestionView.layout ?: return@post
            val line = layout.getLineForOffset(before.length)
            val maxY = (layout.height + suggestionView.totalPaddingTop + suggestionView.totalPaddingBottom -
                suggestionView.height).coerceAtLeast(0)
            suggestionView.scrollTo(0, layout.getLineTop((line - 1).coerceAtLeast(0)).coerceAtMost(maxY))
        }
        // Ab dem Satz mit der neuen Stelle bis zum Ende weiterlesen
        if (Api.autoSpeak(this)) speak(fromSentenceStart(updated, before.length))
    }

    private fun refreshApplyButton() {
        applyButton.alpha = if (suggestion == null) 0.35f else 1f
    }

    // ---------- Tasten ----------

    private val rowsLetters = KeyLayout.letters
    private val rowsSymbols = listOf(
        listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
        listOf("@", "#", "€", "%", "&", "*", "-", "+", "(", ")"),
        listOf("!", "\"", "'", ":", ";", "/", "?", "=")
    )

    private fun buildKeys() {
        // Eine markierte Taste wird gleich ersetzt; ein markierter KI-Knopf bleibt markiert.
        if (armedButton?.let { it.parent !== aiBar } == true) disarm()
        keysContainer.removeAllViews()
        letterKeys.clear()
        val rows = if (symbols) rowsSymbols else rowsLetters
        keysContainer.addView(keyRow(rows[0]))
        keysContainer.addView(keyRow(rows[1]))

        val row3 = row()
        if (!symbols) row3.addView(actionKey("⇧", KeyLayout.SIDE_WEIGHT, if (shift) look.shiftOn else keyBg) {
            shift = !shift
            applyShiftLabels()
            buildKeys()
        })
        rows[2].forEach { row3.addView(charKey(it, 1f)) }
        row3.addView(repeatKey("⌫", KeyLayout.SIDE_WEIGHT))
        keysContainer.addView(row3)

        val row4 = row()
        row4.addView(actionKey(if (symbols) "ABC" else "123", KeyLayout.SIDE_WEIGHT, keyBg) {
            symbols = !symbols
            buildKeys()
        })
        row4.addView(charKey(",", 1f))
        row4.addView(actionKey("Leerzeichen", KeyLayout.SPACE_WEIGHT, keyBg) { typeText(" ") })
        row4.addView(charKey(".", 1f))
        row4.addView(actionKey("↵", KeyLayout.SIDE_WEIGHT, specialBg) { pressEnter() })
        keysContainer.addView(row4)
        applyShiftLabels()
    }

    private fun keyRow(keys: List<String>): LinearLayout {
        val r = row()
        keys.forEach { r.addView(charKey(it, 1f)) }
        return r
    }

    private fun row() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(-1, dp(look.keyHeightDp))
    }

    private fun charKey(label: String, weight: Float): TextView {
        val k = keyView(label, weight, keyBg)
        val isLetter = label.length == 1 && label[0].isLetter()
        if (isLetter) letterKeys.add(k to label)
        k.setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_DOWN) {
                if (onlyMarks(v as TextView)) return@setOnTouchListener true
                disarm()
                feedback(v)
                typeText(if (isLetter && shift) label.uppercase() else label)
                showPress(v as TextView)
            } else if (e.action == MotionEvent.ACTION_UP || e.action == MotionEvent.ACTION_CANCEL) {
                if (v !== armedButton) hidePress(v as TextView)
            }
            true
        }
        return k
    }

    private fun actionKey(label: String, weight: Float, color: Int, onTap: () -> Unit): TextView {
        val k = keyView(label, weight, color)
        k.setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_DOWN) {
                if (onlyMarks(v as TextView)) return@setOnTouchListener true
                disarm()
                feedback(v, PITCH_ACTION)
                showPress(v as TextView)
                onTap()
            } else if (e.action == MotionEvent.ACTION_UP || e.action == MotionEvent.ACTION_CANCEL) {
                if (v !== armedButton) hidePress(v as TextView)
            }
            true
        }
        if (label == "Leerzeichen") k.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f * scaleFor(0.5f))
        return k
    }

    /** Löschen: gedrückt halten wiederholt. */
    private fun repeatKey(label: String, weight: Float): TextView {
        val k = keyView(label, weight, look.deleteBg)
        val repeater = object : Runnable {
            override fun run() {
                sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
                main.postDelayed(this, 60)
            }
        }
        k.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    if (onlyMarks(v as TextView)) return@setOnTouchListener true
                    disarm()
                    feedback(v, PITCH_ACTION)
                    showPress(v as TextView)
                    sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
                    main.postDelayed(repeater, 400)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(repeater)
                    if (v !== armedButton) { // nur markiert: nichts wurde gelöscht, Tasten nicht neu aufbauen
                        hidePress(v as TextView)
                        updateShiftFromCaps()
                    }
                }
            }
            true
        }
        return k
    }

    private fun keyView(label: String, weight: Float, color: Int) = TextView(this).apply {
        text = label
        tag = color
        gravity = Gravity.CENTER
        setTextColor(look.textOnKey(color))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, look.keyTextSp)
        setTypeface(typeface, Typeface.BOLD)
        background = GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(8).toFloat()
            if (look.keyStroke != 0) setStroke(dp(2), look.keyStroke)
        }
        val lp = LinearLayout.LayoutParams(0, -1, weight)
        lp.setMargins(dp(2), dp(3), dp(2), dp(3))
        layoutParams = lp
    }

    /**
     * Großer Knopf mit einem Emoji statt Text: ein Zeichen bricht auch bei großer Schrift nie um.
     * [description] ist der Name für Vorlese-Hilfen (TalkBack).
     */
    private fun bigButton(
        icon: String,
        description: String,
        color: Int,
        needsConfirm: () -> Boolean = { true },
        onTap: () -> Unit,
    ) = TextView(this).apply {
        text = icon
        tag = color
        contentDescription = description
        gravity = Gravity.CENTER
        maxLines = 1
        includeFontPadding = false
        setTextColor(Look.onColor(color))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f * scaleFor(0.6f))
        setTypeface(typeface, Typeface.BOLD)
        background = GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(8).toFloat()
            if (look.keyStroke != 0) setStroke(dp(2), look.keyStroke)
        }
        setOnClickListener {
            // Mit „erst markieren, dann tippen“: das erste Tippen markiert nur, das zweite führt aus.
            val execute = !look.confirmTap || !needsConfirm() || armedButton === this
            feedback(it, if (execute) PITCH_EXECUTE else PITCH_SELECT)
            if (execute) {
                disarm()
                onTap()
            } else {
                arm(this)
            }
        }
    }

    // ---------- Erst markieren, dann ausführen ----------

    /**
     * Für alle Tasten außer den KI-Knöpfen, nur wenn in der App eingeschaltet: Das erste Tippen markiert
     * die Taste (true = noch nichts ausführen), das zweite Tippen auf dieselbe Taste führt sie aus.
     */
    private fun onlyMarks(key: TextView): Boolean {
        if (!look.confirmKeys || armedButton === key) return false
        feedback(key, PITCH_SELECT)
        arm(key)
        key.setTextColor(Look.onColor(look.selectFill)) // lesbar auf der Füllung der Markierung
        return true
    }

    /**
     * Markiert einen Knopf: dicker leuchtender Rand in der Farbe des Farbschemas und dunkle Füllung (im hellen
     * Schema weiß). So hebt sich der Rand von Hintergrund und Füllung gleichermaßen ab, bei jedem Knopf.
     * Nach [ARM_MS] ohne zweites Tippen ist die Markierung wieder weg.
     */
    private fun arm(button: TextView) {
        disarm()
        armedButton = button
        (button.background as? GradientDrawable)?.apply {
            setColor(look.selectFill)
            setStroke(dp(6), look.select)
        }
        main.postDelayed(disarmTimeout, ARM_MS)
    }

    private fun disarm() {
        main.removeCallbacks(disarmTimeout)
        val button = armedButton ?: return
        armedButton = null
        val shape = button.background as? GradientDrawable ?: return
        shape.setColor(button.tag as? Int ?: look.btnSpeak) // die eigentliche Farbe des Knopfs steht im Tag
        if (button.parent !== aiBar) button.setTextColor(look.textOnKey(button.tag as? Int ?: keyBg))
        if (look.keyStroke != 0) shape.setStroke(dp(2), look.keyStroke) else shape.setStroke(0, 0)
    }

    private fun weighted(w: Float) = LinearLayout.LayoutParams(0, -1, w).apply {
        setMargins(dp(2), dp(2), dp(2), dp(2))
    }

    // ---------- Rückmeldung beim Drücken ----------

    /** Gedrückte Taste leuchtet in der Druckfarbe des Farbschemas (Standard: gelb). */
    private fun showPress(v: TextView) {
        (v.background as? GradientDrawable)?.setColor(look.press)
        v.setTextColor(look.pressText)
    }

    private fun hidePress(v: TextView) {
        val fill = v.tag as? Int ?: keyBg
        (v.background as? GradientDrawable)?.setColor(fill)
        v.setTextColor(look.textOnKey(fill))
    }

    // Im Standard stehen die Farben in den Hinweisen („Gelbes Wort“, „Grüne Stelle“); bei anderen
    // Farbschemata sind sie neutral, weil die Markierungsfarben dort anders sind.
    private fun hintRenew() = if (look.themeId == Look.STANDARD) HINT_RENEW else HINT_RENEW_NEUTRAL

    private fun hintPassage() = if (look.themeId == Look.STANDARD) HINT_PASSAGE else HINT_PASSAGE_NEUTRAL

    /** Klickton und kurzes Vibrieren beim Tippen, sofern in der Henri-App nicht abgeschaltet (Standard: beides an). */
    private fun feedback(v: View, pitch: Float = 1f) {
        if (look.keySound) playClick(pitch)
        if (look.vibration) vibrate(v)
    }

    private fun playClick(pitch: Float) {
        if (clickLoaded) sounds?.play(clickId, 1f, 1f, 1, 0, pitch)
    }

    /**
     * Vibriert direkt, damit es auch geht, wenn Android die Tastatur-Vibration im System abgeschaltet hat.
     * Der Impuls ist voll stark und als Bedienungshilfe gekennzeichnet; so unterdrückt Android ihn weniger
     * (z. B. im Stumm-Modus oder bei schwacher „Touch-Vibration“).
     */
    private fun vibrate(v: View) {
        val vib = vibrator
        if (vib == null || !vib.hasVibrator()) {
            haptic(v)
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                val strength = if (vib.hasAmplitudeControl()) 255 else VibrationEffect.DEFAULT_AMPLITUDE
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                @Suppress("DEPRECATION")
                vib.vibrate(VibrationEffect.createOneShot(look.vibrationMs, strength), attrs)
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(look.vibrationMs)
            }
        } catch (e: Exception) {
            haptic(v)
        }
    }

    /** Rückfall: das System-Tippgefühl, ohne auf die globale Einstellung zu hören. */
    private fun haptic(v: View) {
        @Suppress("DEPRECATION")
        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING)
    }

    /** Wie stark eine Schrift mit der Tastenschrift mitwächst (1 = voll, 0 = gar nicht). */
    private fun scaleFor(share: Float) = 1f + (look.keyTextSp / 26f - 1f) * share

    private fun applyShiftLabels() {
        letterKeys.forEach { (view, base) -> view.text = if (shift) base.uppercase() else base }
    }

    // ---------- Eingabe ----------

    private fun typeText(s: String) {
        currentInputConnection?.commitText(s, 1)
        // Neuer Text macht einen alten Vorschlag ungültig.
        if (suggestion != null) clearSuggestion()
        updateShiftFromCaps()
    }

    private fun pressEnter() {
        val info = currentInputEditorInfo
        val action = info?.imeOptions?.and(EditorInfo.IME_MASK_ACTION) ?: EditorInfo.IME_ACTION_NONE
        val noEnterAction = info?.imeOptions?.and(EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        if (!noEnterAction && (action == EditorInfo.IME_ACTION_SEND || action == EditorInfo.IME_ACTION_GO ||
                action == EditorInfo.IME_ACTION_SEARCH)
        ) {
            currentInputConnection?.performEditorAction(action)
        } else {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
        clearSuggestion()
        updateShiftFromCaps()
    }

    /** Automatische Großschreibung am Satzanfang, wie es das Feld verlangt. */
    private fun updateShiftFromCaps() {
        val info = currentInputEditorInfo ?: return
        val caps = currentInputConnection?.getCursorCapsMode(info.inputType) ?: 0
        val want = caps != 0
        if (want != shift && !symbols) {
            shift = want
            if (::keysContainer.isInitialized) buildKeys()
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val MAX_CHARS = 4000
        private const val HINT_SELECT = "Falsches Wort? Antippen zum Markieren."
        private const val HINT_RENEW = "Gelbes Wort nochmal antippen: anderes Wort."
        private const val HINT_RENEW_NEUTRAL = "Markiertes Wort nochmal antippen: anderes Wort"
        private const val HINT_PASSAGE_NEUTRAL = "Markierte Stelle nochmal antippen: andere Formulierung"
        private const val HINT_DRAG = "Ziehen, dann loslassen …"
        private const val HINT_PASSAGE = "Grüne Stelle nochmal antippen: andere Formulierung."
        private const val MAX_SELECT_WORDS = 15

        // Knöpfe der KI-Leiste: Emojis statt Text (Namen für Vorlese-Hilfen stehen bei bigButton)
        private const val ICON_IMPROVE = "✏️"
        private const val ICON_SPEAK = "🔊"
        private const val ICON_APPLY = "✅"
        private const val ICON_STOP = "⏹️"

        // Wird beim Drücken von Verbessern gesagt und (mit „ …“) auch angezeigt, bevor das Ergebnis erscheint
        private const val ANNOUNCE_TEXT = "Ich überarbeite deinen Text"
        private const val ANNOUNCE_MAX_MS = 4000L

        private const val ARM_MS = 6000L // so lange bleibt ein markierter Knopf markiert
        private const val PITCH_SELECT = 0.9f // markieren klingt tiefer, ausführen höher
        private const val PITCH_EXECUTE = 1.25f
        private const val PITCH_ACTION = 0.8f // Sondertasten klingen etwas tiefer als Buchstaben
    }
}


/** Kleiner, selbst gezeichneter Drehkreis. Bewusst ohne System-Fortschrittsanzeige (Design-Abhängigkeit). */
private class Spinner(context: Context, accent: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = accent
    }
    private val box = RectF()
    private var angle = 0f
    private val animator = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 900
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            angle = it.animatedValue as Float
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (visibility == VISIBLE) animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && isAttachedToWindow) animator.start() else animator.cancel()
    }

    override fun onDraw(canvas: Canvas) {
        val stroke = width / 7f
        paint.strokeWidth = stroke
        box.set(stroke, stroke, width - stroke, height - stroke)
        canvas.drawArc(box, angle, 270f, false, paint)
    }
}
