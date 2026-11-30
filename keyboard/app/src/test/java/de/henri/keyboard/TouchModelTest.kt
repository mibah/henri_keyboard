package de.henri.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.hypot

class TouchModelTest {

    /** 28 Tipps, verteilt wie in der Kalibrierung, mit bekanntem Versatz und Zittern. */
    private fun samples(truth: TouchModel, jitter: Float, seed: Long, count: Int = 28): List<TapSample> {
        val random = Random(seed)
        return (0 until count).map {
            val u = 0.05f + 0.9f * ((it % 14) % 5) / 4f
            val v = 0.1f + 0.6f * ((it % 14) / 5) / 2f
            TapSample(
                u, v,
                truth.errorX(u, v) + jitter * random.nextGaussian().toFloat(),
                truth.errorY(u, v) + jitter * random.nextGaussian().toFloat()
            )
        }
    }

    /** Mittlerer Restfehler in dp über die ganze Tastatur. */
    private fun remaining(truth: TouchModel, found: TouchModel): Double {
        val points = (0..10).flatMap { a -> (0..8).map { b -> a / 10f to b / 10f } }
        return points.map { (u, v) ->
            hypot((truth.errorX(u, v) - found.errorX(u, v)).toDouble(), (truth.errorY(u, v) - found.errorY(u, v)).toDouble())
        }.average()
    }

    @Test
    fun findetGleichmaessigenVersatz() {
        val truth = TouchModel.constant(25f, 12f)
        val found = TouchModel.fit(samples(truth, 0f, 1))!!
        assertTrue(remaining(truth, found) < 0.5)
    }

    @Test
    fun findetVersatzDerSichUeberDieTastaturAendert() {
        val truth = TouchModel(AxisModel(20f, 18f, 0f), AxisModel(10f, 0f, 8f))
        for (seed in 1L..50L) {
            val found = TouchModel.fit(samples(truth, 5f, seed))!!
            assertTrue("Lauf $seed: ${remaining(truth, found)}", remaining(truth, found) < 5.0)
        }
    }

    @Test
    fun ausreisserVerfaelschenDasErgebnisKaum() {
        val truth = TouchModel.constant(18f, 9f)
        for (seed in 1L..50L) {
            val dirty = samples(truth, 4f, seed).mapIndexed { i, s -> if (i % 8 == 3) s.copy(dx = -90f, dy = 70f) else s }
            val found = TouchModel.fit(dirty)!!
            assertTrue("Lauf $seed: ${remaining(truth, found)}", remaining(truth, found) < 6.0)
        }
    }

    @Test
    fun zuWenigeTippsErgebenNichts() {
        assertNull(TouchModel.fit(samples(TouchModel.constant(5f, 5f), 0f, 1, TouchModel.MIN_SAMPLES - 1)))
    }

    @Test
    fun alleTippsAnEinerStelleStuerzenNichtAb() {
        val same = List(20) { TapSample(0.5f, 0.5f, 10f, 5f) }
        val found = TouchModel.fit(same)
        assertNotNull(found)
        assertEquals(10f, found!!.errorX(0.9f, 0.1f), 0.5f)
    }

    @Test
    fun korrekturIstBegrenzt() {
        val wild = TouchModel(AxisModel(500f), AxisModel(-500f))
        assertEquals(TouchModel.MAX_DP, wild.errorX(0.5f, 0.5f), 0f)
        assertEquals(-TouchModel.MAX_DP, wild.errorY(0.5f, 0.5f), 0f)
    }

    @Test
    fun randNurAufDerSeiteZuDerGetipptWird() {
        assertEquals(Insets(0f, 0f, 20f, 10f), TouchModel.constant(20f, 10f).insets())
        assertEquals(Insets(20f, 10f, 0f, 0f), TouchModel.constant(-20f, -10f).insets())
        assertEquals(Insets(0f, 0f, 0f, 0f), TouchModel.constant(0f, 0f).insets())
    }

    @Test
    fun speichernUndLaden() {
        val model = TouchModel(AxisModel(12.5f, -3f, 4f), AxisModel(-6f, 1.5f, 0.25f))
        assertEquals(model, TouchModel.decode(model.encode()))
        assertNull(TouchModel.decode(""))
        assertNull(TouchModel.decode("1;2;3"))
        assertNull(TouchModel.decode("1;2;3;4;5;x"))
        assertNull(TouchModel.decode("1;2;3;4;5;NaN"))
    }
}
