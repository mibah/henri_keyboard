package de.henri.keyboard

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Bundle
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Kalibrierung der Tipphilfe: Eine Nachbildung der Tastatur sitzt dort, wo auch die echte erscheint.
 * Nacheinander ist eine Taste markiert, die Person tippt darauf, so wie sie sie sieht.
 * Danach folgt eine Probe mit anderen Tasten; erst dann wird auf Wunsch gespeichert.
 *
 * Beim Messen wird absichtlich nicht gezeigt, wo der Tipp gelandet ist: Sonst würde die Person
 * nachsteuern und die Messung wäre verfälscht.
 */
class CalibrationActivity : Activity() {

    private lateinit var look: Look
    private lateinit var title: TextView
    private lateinit var sub: TextView
    private lateinit var buttons: LinearLayout
    private lateinit var area: TouchArea
    private lateinit var keyboard: ViewGroup
    private val keys = mutableMapOf<String, TextView>()

    private var sounds: SoundPool? = null
    private var clickId = 0

    private var targets: List<String> = emptyList()
    private var index = 0
    private val samples = mutableListOf<TapSample>()
    private var model: TouchModel? = null // gesetzt = Probe läuft
    private var hitsWith = 0
    private var hitsWithout = 0
    private var lastTap = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        look = Look.load(this)
        initSound()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(14, 17, 22))
            @Suppress("DEPRECATION")
            setOnApplyWindowInsetsListener { v, insets ->
                v.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
                insets
            }
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), 0)
        }
        title = text("", 30f, Color.WHITE).apply { setTypeface(typeface, Typeface.BOLD) }
        sub = text("", 17f, Color.rgb(169, 180, 198))
        buttons = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        head.addView(title)
        head.addView(sub)
        head.addView(buttons)
        root.addView(head, LinearLayout.LayoutParams(-1, 0, 1f))
        keyboard = buildKeyboard()
        root.addView(keyboard, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        start()
    }

    override fun onDestroy() {
        sounds?.release()
        super.onDestroy()
    }

    private fun initSound() {
        if (!look.keySound) return
        sounds = try {
            val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            SoundPool.Builder().setAudioAttributes(attrs).build().also { clickId = it.load(this, R.raw.key_click, 1) }
        } catch (e: Exception) {
            null
        }
    }

    /** Gleiche Maße wie die echte Tastatur. Der äußere Behälter fängt alle Berührungen selbst ab. */
    private fun buildKeyboard(): ViewGroup {
        val frame = object : LinearLayout(this) {
            override fun onInterceptTouchEvent(ev: MotionEvent) = true

            override fun onTouchEvent(ev: MotionEvent): Boolean {
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                    val location = IntArray(2)
                    area.getLocationOnScreen(location)
                    onTap(ev.rawX - location[0], ev.rawY - location[1])
                }
                return true
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(look.bg)
            // Unten Platz: Wer in der untersten Reihe zu tief tippt, soll nicht die Home-Leiste treffen.
            setPadding(dp(4), dp(4), dp(4), dp(6 + SPARE_BOTTOM_DP))
        }
        area = TouchArea(this)
        val aiBar = LinearLayout(this)
        val aiColors = listOf(look.btnImprove, look.btnSpeak, look.btnApply)
        KeyLayout.aiBar.forEachIndexed { i, (label, weight) ->
            aiBar.addView(key(label, aiColors[i], 26f), LinearLayout.LayoutParams(0, -1, weight).apply {
                setMargins(dp(2), dp(2), dp(2), dp(2))
            })
        }
        area.addView(aiBar, LinearLayout.LayoutParams(-1, dp(KeyLayout.AI_BAR_DP)))
        KeyLayout.weighted.forEach { row ->
            val line = LinearLayout(this)
            row.forEach { (label, weight) ->
                val view = key(label, look.keyBg, if (label == "Leerzeichen") 18f else look.keyTextSp)
                keys[label] = view
                line.addView(view, LinearLayout.LayoutParams(0, -1, weight).apply { setMargins(dp(2), dp(3), dp(2), dp(3)) })
            }
            area.addView(line, LinearLayout.LayoutParams(-1, dp(look.keyHeightDp)))
        }
        frame.addView(area, LinearLayout.LayoutParams(-1, -2))
        return frame
    }

    private fun key(label: String, fill: Int, sp: Float) = text(label, sp, look.textOnKey(fill)).apply {
        gravity = Gravity.CENTER
        maxLines = 1
        setTypeface(typeface, Typeface.BOLD)
        tag = fill
        background = shape(fill)
    }

    private fun shape(fill: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(8).toFloat()
        if (look.keyStroke != 0) setStroke(dp(2), look.keyStroke)
    }

    // ---------- Ablauf ----------

    private fun start() {
        samples.clear()
        model = null
        area.model = null
        keyboard.visibility = View.VISIBLE
        targets = MEASURE.shuffled() + MEASURE.shuffled()
        index = 0
        showTarget()
    }

    private fun startProbe(fitted: TouchModel) {
        model = fitted
        area.model = fitted // die Tasten rücken wie später auf der echten Tastatur
        targets = PROBE.shuffled()
        index = 0
        hitsWith = 0
        hitsWithout = 0
        showTarget()
    }

    private fun showTarget(note: String? = null) {
        keys.values.forEach { view ->
            val fill = view.tag as Int
            view.background = shape(fill)
            view.setTextColor(look.textOnKey(fill))
        }
        val target = targets[index]
        keys[target]?.let { view ->
            view.background = shape(look.selectFill).apply { setStroke(dp(6), look.select) }
            view.setTextColor(Look.onColor(look.selectFill))
        }
        val probe = model != null
        title.text = "Tippe auf  " + when (target) {
            "," -> "Komma"
            "." -> "Punkt"
            "ß" -> "ß"
            else -> target.uppercase()
        }
        val step = "${index + 1} von ${targets.size}"
        sub.text = note ?: if (probe) "Probe mit Tipphilfe, $step" else
            "Handy halten wie immer und auf die umrandete Taste tippen, so wie du sie siehst. $step"
        buttons.removeAllViews()
        if (!probe && index > 0) buttons.addView(button("Letzten Tipp zurücknehmen") {
            samples.removeAt(samples.lastIndex)
            index--
            showTarget()
        })
        buttons.addView(button("Abbrechen") { finish() })
    }

    /** Ein Tipp auf die Nachbildung, in Pixeln relativ zum Tastenbereich. */
    private fun onTap(x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        if (now - lastTap < PAUSE_MS) return // Zittern darf nicht zwei Tasten auf einmal verbrauchen
        val view = keys[targets.getOrNull(index) ?: return] ?: return
        val rect = Rect(0, 0, view.width, view.height)
        area.offsetDescendantRectToMyCoords(view, rect)
        val d = resources.displayMetrics.density
        val dx = (x - rect.exactCenterX()) / d
        val dy = (y - rect.exactCenterY()) / d
        if (hypot(dx, dy) > FAR_DP) {
            showTarget("Das war weit weg von der Taste. Bitte noch einmal.")
            return
        }
        lastTap = now
        sounds?.play(clickId, 1f, 1f, 1, 0, 1f)

        val fitted = model
        if (fitted == null) {
            samples.add(TapSample(x / area.width, (area.height - y) / d / TouchModel.V_UNIT_DP, dx, dy))
        } else {
            val hit = area.corrected(fitted, x, y)
            if (rect.contains(hit.x.toInt(), hit.y.toInt())) hitsWith++
            if (rect.contains(x.toInt(), y.toInt())) hitsWithout++
        }
        index++
        when {
            index < targets.size -> showTarget()
            fitted != null -> showResult(fitted)
            else -> TouchModel.fit(samples)?.let { startProbe(it) } ?: start()
        }
    }

    private fun showResult(fitted: TouchModel) {
        keyboard.visibility = View.GONE
        title.text = "Fertig"
        val better = hitsWith > hitsWithout
        sub.text = "Probe mit ${PROBE.size} Tasten:\n" +
            "ohne Tipphilfe $hitsWithout getroffen\n" +
            "mit Tipphilfe $hitsWith getroffen\n\n" +
            describe(fitted) + "\n\n" +
            if (better) "Die Tipphilfe hat geholfen." else
                "In dieser Probe hat die Tipphilfe nicht geholfen. Am besten noch einmal kalibrieren."
        buttons.removeAllViews()
        val save = button("Speichern und einschalten") {
            TouchSettings.saveCalibration(this, fitted, look.keyHeightDp)
            finish()
        }
        val again = button("Noch einmal von vorn") { start() }
        listOf(if (better) save else again, if (better) again else save, button("Verwerfen") { finish() })
            .forEach { buttons.addView(it) }
    }

    private fun text(s: String, sp: Float, color: Int) = TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
    }

    private fun button(label: String, onClick: () -> Unit) = text(label, 18f, Color.WHITE).apply {
        gravity = Gravity.CENTER
        setTypeface(typeface, Typeface.BOLD)
        setPadding(dp(8), dp(14), dp(8), dp(14))
        background = GradientDrawable().apply {
            setColor(Color.rgb(38, 48, 63))
            cornerRadius = dp(14).toFloat()
        }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        /** Messtasten, über die ganze Tastatur verteilt; jede kommt zweimal dran. */
        private val MEASURE = listOf("q", "r", "i", "ü", "a", "f", "j", "ä", "y", "c", "n", "ß", ",", ".")

        /** Andere Tasten für die Probe, damit sie nicht nur das Gemessene wiederholt. */
        private val PROBE = listOf("w", "e", "u", "p", "s", "g", "l", "x", "b", "m")

        private const val PAUSE_MS = 600L
        private const val SPARE_BOTTOM_DP = 40
        private const val FAR_DP = 20f * TouchModel.DP_PER_MM

        /** Gemessener Versatz links, in der Mitte und rechts in verständlichen Worten. */
        fun describe(m: TouchModel): String = listOf("links" to 0.1f, "Mitte" to 0.5f, "rechts" to 0.9f)
            .joinToString("\n") { (name, u) -> "Tastatur $name: " + words(m.errorX(u, MID_V), m.errorY(u, MID_V)) }

        private const val MID_V = 0.5f

        fun words(dx: Float, dy: Float): String {
            fun mm(v: Float) = (v / TouchModel.DP_PER_MM * 2).roundToInt() / 2f
            fun part(v: Float, positive: String, negative: String) =
                if (mm(v) == 0f) null else "${kotlin.math.abs(mm(v)).toString().replace('.', ',')} mm ${if (v > 0) positive else negative}"
            val parts = listOfNotNull(part(dx, "rechts", "links"), part(dy, "tiefer", "höher"))
            return if (parts.isEmpty()) "kein Versatz" else parts.joinToString(" und ")
        }
    }
}
