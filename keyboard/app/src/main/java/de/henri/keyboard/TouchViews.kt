package de.henri.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Verkleinerte, maßstabsgetreue Tastatur: Volle Flächen sind die sichtbaren Tasten. Gestrichelte Kästchen,
 * Linien und Punkte zeigen für jede Taste, wohin getippt werden darf.
 * An einer Beispieltaste ist die Trefferfläche zusätzlich kräftiger und mit Pfeil gezeichnet.
 */
class OffsetPreview(context: Context, private val look: Look) : View(context) {

    var model: TouchModel = TouchModel.constant(0f, 0f)
        set(value) {
            field = value
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dash = DashPathEffect(floatArrayOf(dp(6f), dp(4f)), 0f)
    private val screenWidthDp get() = resources.configuration.screenWidthDp.coerceAtLeast(320).toFloat()
    private val keyboardHeightDp get() = KeyLayout.AI_BAR_DP + 4f * look.keyHeightDp

    private fun dp(v: Float) = v * resources.displayMetrics.density

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        // Oben Luft für Ränder, unten für verschobene Flächen, damit nichts abgeschnitten wird.
        val h = w * (AIR_DP + keyboardHeightDp + BELOW_DP) / screenWidthDp
        setMeasuredDimension(w, h.roundToInt())
    }

    override fun onDraw(canvas: Canvas) {
        val s = width / screenWidthDp // Pixel der Vorschau je dp der echten Tastatur
        val free = model.insets()
        val top = AIR_DP * s
        val bottom = top + keyboardHeightDp * s
        paint.pathEffect = null
        paint.style = Paint.Style.FILL
        paint.color = look.bg
        canvas.drawRoundRect(RectF(0f, top - (free.top + free.bottom) * s, width.toFloat(), bottom), dp(8f), dp(8f), paint)

        val left = free.left * s
        val inner = width - (free.left + free.right) * s
        val keys = mutableListOf<Pair<String, RectF>>()
        // Wie auf der echten Tastatur: Ein Rand unten schiebt die Tasten nach oben, sie behalten ihre Höhe.
        var y = top - free.bottom * s
        val rows = listOf(KeyLayout.aiBar to KeyLayout.AI_BAR_DP.toFloat()) +
            KeyLayout.weighted.map { it to look.keyHeightDp.toFloat() }
        rows.forEach { (row, heightDp) ->
            val total = row.sumOf { it.second.toDouble() }.toFloat()
            var x = left
            row.forEach { (label, weight) ->
                val w = inner * weight / total
                keys.add(label to RectF(x + 2 * s, y + 3 * s, x + w - 2 * s, y + heightDp * s - 3 * s))
                x += w
            }
            y += heightDp * s
        }

        paint.textAlign = Paint.Align.CENTER
        keys.forEach { (label, r) ->
            paint.color = look.keyBg
            canvas.drawRoundRect(r, dp(3f), dp(3f), paint)
            paint.color = look.keyText
            paint.textSize = r.height() * if (label.length > 3) 0.32f else 0.46f
            canvas.drawText(if (label == "Leerzeichen") "␣" else label, r.centerX(), r.centerY() + paint.textSize / 3, paint)
        }

        // Verschiebung jeder Taste: gestrichelte Trefferfläche, dazu eine Linie von der Mitte zum Tipp-Punkt.
        keys.forEach { (label, r) ->
            val dx = errorX(r, bottom, s)
            val dy = errorY(r, bottom, s)
            if (hypot(dx, dy) < 1f) return@forEach
            if (label != EXAMPLE) drawZone(canvas, r, dx, dy, dp(1f))
            paint.color = look.select
            paint.strokeWidth = dp(1.5f)
            canvas.drawLine(r.centerX(), r.centerY(), r.centerX() + dx, r.centerY() + dy, paint)
            canvas.drawCircle(r.centerX() + dx, r.centerY() + dy, dp(2.5f), paint)
        }
        // Das Beispiel zuletzt, damit die Kästchen der Nachbarn es nicht überdecken.
        keys.firstOrNull { it.first == EXAMPLE }?.let { (_, r) ->
            val dx = errorX(r, bottom, s)
            val dy = errorY(r, bottom, s)
            if (hypot(dx, dy) >= 1f) drawExample(canvas, r, dx, dy)
        }
    }

    private fun errorX(r: RectF, bottom: Float, s: Float) = model.errorX(u(r), v(r, bottom, s)) * s

    private fun errorY(r: RectF, bottom: Float, s: Float) = model.errorY(u(r), v(r, bottom, s)) * s

    private fun u(r: RectF) = r.centerX() / width

    private fun v(r: RectF, bottom: Float, s: Float) = (bottom - r.centerY()) / s / TouchModel.V_UNIT_DP

    /** Gestricheltes Kästchen: die verschobene Trefferfläche einer Taste. */
    private fun drawZone(canvas: Canvas, r: RectF, dx: Float, dy: Float, thick: Float) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = thick
        paint.color = look.select
        paint.pathEffect = dash
        canvas.drawRoundRect(RectF(r).apply { offset(dx, dy) }, dp(3f), dp(3f), paint)
        paint.pathEffect = null
        paint.style = Paint.Style.FILL
    }

    private fun drawExample(canvas: Canvas, r: RectF, dx: Float, dy: Float) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(2.5f)
        paint.color = Color.WHITE
        canvas.drawRoundRect(r, dp(3f), dp(3f), paint)
        drawZone(canvas, r, dx, dy, dp(2.5f))
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(2.5f)
        paint.color = look.select
        // Pfeil von der sichtbaren Taste zur Trefferfläche
        val tipX = r.centerX() + dx
        val tipY = r.centerY() + dy
        val angle = atan2(dy, dx)
        canvas.drawLine(r.centerX(), r.centerY(), tipX, tipY, paint)
        for (side in listOf(-0.5f, 0.5f)) {
            canvas.drawLine(tipX, tipY, tipX - dp(7f) * cos(angle + side), tipY - dp(7f) * sin(angle + side), paint)
        }
        paint.style = Paint.Style.FILL
    }

    private companion object {
        const val EXAMPLE = "g"
        const val BELOW_DP = 56f // auch die unterste Reihe darf um 8 mm nach unten ragen
        const val AIR_DP = 60f // Platz für den größten Rand, den die Regler erzeugen (8 mm)
    }
}

/** Ein Regler mit Nullpunkt in der Mitte, waagerecht (links/rechts) oder senkrecht (höher/tiefer). */
class AxisSlider(
    context: Context,
    private val vertical: Boolean,
    private val max: Int,
    private val accent: Int,
    private val onChange: (Int) -> Unit,
) : View(context) {

    var value = 0
        set(v) {
            field = v.coerceIn(-max, max)
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun dp(v: Float) = v * resources.displayMetrics.density

    private val margin get() = dp(KNOB_DP)
    private val length get() = (if (vertical) height else width) - 2 * margin

    private fun position(v: Int) = margin + length * (v + max) / (2f * max)

    override fun onDraw(canvas: Canvas) {
        val mid = (if (vertical) width else height) / 2f
        fun line(from: Float, to: Float, color: Int, thick: Float) {
            paint.color = color
            paint.strokeWidth = thick
            if (vertical) canvas.drawLine(mid, from, mid, to, paint) else canvas.drawLine(from, mid, to, mid, paint)
        }
        line(position(-max), position(max), Color.rgb(70, 80, 98), dp(6f))
        line(position(0), position(value), accent, dp(6f))
        paint.color = Color.rgb(169, 180, 198)
        paint.strokeWidth = dp(2f)
        for (tick in -max..max step 4) { // alle 2 mm ein Strich, in der Mitte ein langer
            val p = position(tick)
            val half = dp(if (tick == 0) 15f else 7f)
            if (vertical) canvas.drawLine(mid - half, p, mid + half, p, paint)
            else canvas.drawLine(p, mid - half, p, mid + half, paint)
        }
        paint.color = accent
        val p = position(value)
        canvas.drawCircle(if (vertical) mid else p, if (vertical) p else mid, dp(KNOB_DP), paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_MOVE) {
            parent.requestDisallowInterceptTouchEvent(true) // die Seite soll beim Ziehen nicht mitscrollen
            val along = if (vertical) event.y else event.x
            val next = (((along - margin) / length.coerceAtLeast(1f)) * 2 * max - max).roundToInt().coerceIn(-max, max)
            if (next != value) {
                value = next
                onChange(next)
            }
        }
        return true
    }

    private companion object {
        const val KNOB_DP = 14f
    }
}
