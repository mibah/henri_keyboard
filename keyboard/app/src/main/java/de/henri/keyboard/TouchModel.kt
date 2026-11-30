package de.henri.keyboard

import kotlin.math.abs
import kotlin.math.hypot

/*
 * Rechenkern der Tipphilfe, bewusst ohne Android-Klassen, damit er sich ohne Handy testen lässt.
 *
 * "Abweichung" = Tipp-Punkt minus Mitte der gemeinten Taste, in dp. x positiv = rechts, y positiv = tiefer.
 * Korrigiert wird, indem die Abweichung vom Tipp-Punkt abgezogen wird.
 *
 * Orte werden als (u, v) angegeben: u = 0 linker bis 1 rechter Rand der Tastatur,
 * v = Abstand von der Unterkante der Tastatur geteilt durch [TouchModel.V_UNIT_DP].
 * So bedeutet derselbe Wert in der Kalibrierung und beim Tippen dieselbe Stelle auf dem Bildschirm.
 */

/** Ein Messpunkt der Kalibrierung: Ort des Tipps und seine Abweichung. */
data class TapSample(val u: Float, val v: Float, val dx: Float, val dy: Float)

/** Verlauf einer Achse: Wert in der Mitte plus gleichmäßige Änderung nach rechts und nach oben. */
data class AxisModel(val base: Float, val perU: Float = 0f, val perV: Float = 0f) {
    fun at(u: Float, v: Float) =
        (base + perU * (u - MID) + perV * (v - MID)).coerceIn(-TouchModel.MAX_DP, TouchModel.MAX_DP)

    companion object {
        const val MID = 0.5f
    }
}

/** Freier Rand in dp, damit auch die Tasten am Rand trotz Versatz erreichbar bleiben. */
data class Insets(val left: Float, val top: Float, val right: Float, val bottom: Float)

data class TouchModel(val x: AxisModel, val y: AxisModel) {
    fun errorX(u: Float, v: Float) = x.at(u, v)

    fun errorY(u: Float, v: Float) = y.at(u, v)

    /** Wer z. B. rechts daneben tippt, braucht rechts Platz: Die Tasten rücken um diesen Betrag nach links. */
    fun insets(): Insets {
        val along = listOf(0f, 0.5f, 1f)
        return Insets(
            left = along.maxOf { -errorX(0f, it) }.coerceAtLeast(0f) + 0f,
            top = along.maxOf { -errorY(it, 1f) }.coerceAtLeast(0f) + 0f,
            right = along.maxOf { errorX(1f, it) }.coerceAtLeast(0f) + 0f,
            bottom = along.maxOf { errorY(it, 0f) }.coerceAtLeast(0f) + 0f,
        )
    }

    fun encode() = listOf(x.base, x.perU, x.perV, y.base, y.perU, y.perV).joinToString(";")

    companion object {
        const val V_UNIT_DP = 300f
        const val MAX_DP = 63f // rund 10 mm; mehr wird nie korrigiert
        const val DP_PER_MM = 160f / 25.4f
        const val MIN_SAMPLES = 10

        private const val RIDGE = 0.4 // dämpft die Steigungen, damit wenige zittrige Tipps keinen wilden Verlauf erzeugen
        private const val MIN_SCALE_DP = 6.0 // Streuung bis etwa 1 mm gilt immer als normal
        private const val ROUNDS = 12

        /** Überall derselbe Versatz (Modus „Fest“). */
        fun constant(dx: Float, dy: Float) = TouchModel(AxisModel(dx), AxisModel(dy))

        fun decode(s: String): TouchModel? {
            val n = s.split(";").map { it.toFloatOrNull() ?: return null }
            if (n.size != 6 || n.any { it.isNaN() || it.isInfinite() }) return null
            return TouchModel(AxisModel(n[0], n[1], n[2]), AxisModel(n[3], n[4], n[5]))
        }

        /**
         * Schätzt den Verlauf aus den Messpunkten. Ausreißer (verrutschter Finger, falsche Taste) zählen
         * kaum: Gestartet wird beim Median, danach verliert jeder Punkt an Gewicht, je weiter er abliegt.
         */
        fun fit(samples: List<TapSample>): TouchModel? {
            if (samples.size < MIN_SAMPLES) return null
            var model = constant(median(samples.map { it.dx }), median(samples.map { it.dy }))
            repeat(ROUNDS) {
                val residuals = samples.map {
                    hypot((it.dx - model.errorX(it.u, it.v)).toDouble(), (it.dy - model.errorY(it.u, it.v)).toDouble())
                }
                val limit = 1.5 * maxOf(MIN_SCALE_DP, 1.48 * residuals.sorted()[residuals.size / 2])
                val weights = residuals.map { r -> if (r <= limit) 1.0 else (limit / r) * (limit / r) * (limit / r) }
                val ax = solve(samples, weights) { it.dx } ?: return null
                val ay = solve(samples, weights) { it.dy } ?: return null
                model = TouchModel(ax, ay)
            }
            return model
        }

        private fun median(values: List<Float>): Float {
            val s = values.sorted()
            return (s[(s.size - 1) / 2] + s[s.size / 2]) / 2f
        }

        /** Gewichtete kleinste Quadrate für Wert + Steigung in u + Steigung in v (3x3-Gleichungssystem). */
        private fun solve(samples: List<TapSample>, weights: List<Double>, value: (TapSample) -> Float): AxisModel? {
            val m = Array(3) { DoubleArray(4) }
            samples.forEachIndexed { i, s ->
                val row = doubleArrayOf(1.0, (s.u - AxisModel.MID).toDouble(), (s.v - AxisModel.MID).toDouble())
                for (a in 0..2) {
                    for (b in 0..2) m[a][b] += weights[i] * row[a] * row[b]
                    m[a][3] += weights[i] * row[a] * value(s)
                }
            }
            m[1][1] += RIDGE
            m[2][2] += RIDGE
            for (col in 0..2) { // Gauß-Jordan mit Zeilentausch
                val pivot = (col..2).maxByOrNull { abs(m[it][col]) }!!
                if (abs(m[pivot][col]) < 1e-9) return null
                m[col] = m[pivot].also { m[pivot] = m[col] }
                for (r in 0..2) {
                    if (r == col) continue
                    val f = m[r][col] / m[col][col]
                    for (c in col..3) m[r][c] -= f * m[col][c]
                }
            }
            return AxisModel((m[0][3] / m[0][0]).toFloat(), (m[1][3] / m[1][1]).toFloat(), (m[2][3] / m[2][2]).toFloat())
        }
    }
}
