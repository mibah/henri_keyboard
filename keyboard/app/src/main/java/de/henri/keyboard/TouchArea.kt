package de.henri.keyboard

import android.content.Context
import android.graphics.PointF
import android.view.MotionEvent
import android.widget.LinearLayout

/**
 * Behälter um Knopfleiste und Tasten. Mit Korrektur wird jede Berührung verschoben, bevor Android
 * entscheidet, welche Taste getroffen ist. Die sichtbaren Tasten bleiben, wo sie sind.
 * Ohne Korrektur ([model] = null) verhält er sich wie ein normaler Behälter.
 */
class TouchArea(context: Context) : LinearLayout(context) {

    var model: TouchModel? = null
        set(value) {
            field = value
            val d = resources.displayMetrics.density
            val free = value?.insets()
            if (free == null) {
                setPadding(0, 0, 0, 0)
            } else {
                setPadding((free.left * d).toInt(), (free.top * d).toInt(), (free.right * d).toInt(), (free.bottom * d).toInt())
            }
        }

    private var shiftX = 0f
    private var shiftY = 0f

    init {
        orientation = VERTICAL
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val m = model ?: return super.dispatchTouchEvent(ev)
        val action = ev.actionMasked
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            // Die Verschiebung richtet sich nach dem Finger, der gerade aufsetzt.
            val x = ev.getX(ev.actionIndex)
            val y = ev.getY(ev.actionIndex)
            val hit = corrected(m, x, y)
            shiftX = hit.x - x
            shiftY = hit.y - y
        }
        val moved = MotionEvent.obtain(ev)
        moved.offsetLocation(shiftX, shiftY)
        val handled = super.dispatchTouchEvent(moved)
        moved.recycle()
        return handled
    }

    /** Wo ein Tipp bei ([x], [y]) mit der Korrektur [m] ankommt. Nutzt auch die Probe der Kalibrierung. */
    fun corrected(m: TouchModel, x: Float, y: Float): PointF {
        val d = resources.displayMetrics.density
        val u = x / width.coerceAtLeast(1)
        val v = (height - y) / d / TouchModel.V_UNIT_DP
        // Auch korrigiert bleibt der Punkt auf den Tasten, sonst ginge ein Tipp am Rand verloren.
        return PointF(
            inside(x - m.errorX(u, v) * d, paddingLeft, width - paddingRight),
            inside(y - m.errorY(u, v) * d, paddingTop, height - paddingBottom)
        )
    }

    /** Randabstand: Die Tasten haben 3 dp Außenabstand; so landet ein Randtipp auf der Taste statt daneben. */
    private fun inside(value: Float, start: Int, end: Int): Float {
        val edge = 4 * resources.displayMetrics.density
        return value.coerceIn(start + edge, maxOf(start + edge, end - edge))
    }
}
