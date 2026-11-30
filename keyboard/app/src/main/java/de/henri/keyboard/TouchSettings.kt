package de.henri.keyboard

import android.content.Context
import android.content.res.Configuration

/**
 * Einstellungen der Tipphilfe. Eigener Speicher: „Auf Standard zurücksetzen“ beim Aussehen
 * darf eine mühsam gemachte Kalibrierung nicht löschen.
 */
object TouchSettings {
    const val OFF = 0
    const val FIXED = 1
    const val CALIBRATED = 2

    /** Die Regler gehen in halben Millimetern von -8 mm bis +8 mm. */
    const val MAX_STEPS = 16
    const val MM_PER_STEP = 0.5f

    private const val K_MODE = "mode"
    private const val K_STEP_X = "stepX"
    private const val K_STEP_Y = "stepY"
    private const val K_MODEL = "model"
    private const val K_KEY_HEIGHT = "calibratedKeyHeight"

    private fun prefs(c: Context) = c.getSharedPreferences("henri_touch", Context.MODE_PRIVATE)

    fun mode(c: Context) = prefs(c).getInt(K_MODE, OFF).coerceIn(OFF, CALIBRATED)

    fun setMode(c: Context, mode: Int) = prefs(c).edit().putInt(K_MODE, mode).apply()

    fun stepX(c: Context) = prefs(c).getInt(K_STEP_X, 0).coerceIn(-MAX_STEPS, MAX_STEPS)

    fun stepY(c: Context) = prefs(c).getInt(K_STEP_Y, 0).coerceIn(-MAX_STEPS, MAX_STEPS)

    fun setSteps(c: Context, x: Int, y: Int) = prefs(c).edit().putInt(K_STEP_X, x).putInt(K_STEP_Y, y).apply()

    fun fixedModel(c: Context) = TouchModel.constant(stepToDp(stepX(c)), stepToDp(stepY(c)))

    private fun stepToDp(step: Int) = step * MM_PER_STEP * TouchModel.DP_PER_MM

    fun calibration(c: Context): TouchModel? = prefs(c).getString(K_MODEL, null)?.let { TouchModel.decode(it) }

    /** Tastenhöhe, bei der kalibriert wurde (in dp); 0 = unbekannt. */
    fun calibratedKeyHeight(c: Context) = prefs(c).getInt(K_KEY_HEIGHT, 0)

    fun saveCalibration(c: Context, model: TouchModel, keyHeightDp: Int) = prefs(c).edit()
        .putString(K_MODEL, model.encode()).putInt(K_KEY_HEIGHT, keyHeightDp).putInt(K_MODE, CALIBRATED).apply()

    fun deleteCalibration(c: Context) = prefs(c).edit().remove(K_MODEL).remove(K_KEY_HEIGHT).apply()

    /** Die Korrektur, die beim Tippen gilt; null = keine, die Tastatur verhält sich wie ohne Tipphilfe. */
    fun active(c: Context): TouchModel? {
        val model = when (mode(c)) {
            FIXED -> fixedModel(c)
            // Kalibriert wird im Hochformat; im Querformat sitzen die Tasten ganz woanders.
            CALIBRATED -> calibration(c).takeIf {
                c.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
            }
            else -> null
        }
        return model?.takeIf { it != TouchModel.constant(0f, 0f) }
    }
}
