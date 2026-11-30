"""Neu: „erst markieren“ für alle Tasten und Tipphilfe bei Sehversatz.

Hier wird der Quelltext abgesichert (standardmäßig aus, Verdrahtung). Die Rechnung selbst prüfen die
Kotlin-Tests: cd keyboard && ./gradlew testDebugUnitTest. Das Verhalten auf dem Handy prüft man per Hand.
"""
import unittest

import helpers


def kotlin(name):
    return helpers.read("keyboard", "app", "src", "main", "java", "de", "henri", "keyboard", name)


class TestAlleTastenMarkieren(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.ks = kotlin("KeyboardService.kt")

    def test_standardmaessig_aus_und_eigener_schalter(self):
        look = kotlin("Look.kt")
        self.assertIn("fun confirmKeys(c: Context) = prefs(c).getBoolean(K_CONFIRM_KEYS, false)", look)
        self.assertIn("confirmKeys = confirmKeys(c)", look)
        self.assertIn("Look.setConfirmKeys", kotlin("MainActivity.kt"))

    def test_ausgeschaltet_wird_sofort_ausgefuehrt(self):
        self.assertIn("if (!look.confirmKeys || armedButton === key) return false", self.ks)

    def test_alle_drei_tastenarten_fragen_nach(self):
        # Zeichen, Sondertasten, Löschen
        self.assertEqual(self.ks.count("if (onlyMarks(v as TextView)) return@setOnTouchListener true"), 3)

    def test_markieren_loescht_nichts_und_behaelt_die_markierung(self):
        repeat = self.ks[self.ks.index("private fun repeatKey("):self.ks.index("private fun keyView(")]
        down = repeat[repeat.index("MotionEvent.ACTION_DOWN ->"):repeat.index("MotionEvent.ACTION_UP,")]
        self.assertLess(down.index("onlyMarks("), down.index("sendDownUpKeyEvents("))
        self.assertLess(down.index("onlyMarks("), down.index("main.postDelayed(repeater"))
        self.assertRegex(repeat, r"if \(v !== armedButton\) \{[^\n]*\n\s*hidePress\(v as TextView\)\s*updateShiftFromCaps\(\)")
        self.assertEqual(self.ks.count("if (v !== armedButton) hidePress(v as TextView)"), 2)


class TestTipphilfe(unittest.TestCase):
    def test_standardmaessig_aus(self):
        s = kotlin("TouchSettings.kt")
        self.assertIn("getInt(K_MODE, OFF)", s)
        self.assertIn("else -> null", s)

    def test_ohne_korrektur_bleibt_alles_wie_vorher(self):
        area = kotlin("TouchArea.kt")
        self.assertIn("val m = model ?: return super.dispatchTouchEvent(ev)", area)
        self.assertIn("setPadding(0, 0, 0, 0)", area)

    def test_tastatur_nutzt_die_korrektur_und_baut_bei_aenderung_neu(self):
        ks = kotlin("KeyboardService.kt")
        self.assertIn("touchArea = TouchArea(this).apply { model = touchModel }", ks)
        self.assertIn("if (fresh != look || freshTouch != touchModel)", ks)

    def test_zuruecksetzen_des_aussehens_loescht_keine_kalibrierung(self):
        self.assertIn('getSharedPreferences("henri_touch"', kotlin("TouchSettings.kt"))

    def test_kalibrierung_speichert_erst_auf_wunsch_und_bleibt_lokal(self):
        a = kotlin("CalibrationActivity.kt")
        self.assertEqual(a.count("TouchSettings.saveCalibration("), 1)
        self.assertIn('button("Speichern und einschalten")', a)
        for name in ("CalibrationActivity.kt", "TouchModel.kt", "TouchSettings.kt", "TouchArea.kt", "TouchViews.kt"):
            with self.subTest(datei=name):
                self.assertNotIn("Api.", kotlin(name), "Messwerte verlassen das Handy nicht")

    def test_probe_nutzt_andere_tasten_als_die_messung(self):
        import re
        a = kotlin("CalibrationActivity.kt")

        def keys(name):
            return set(re.findall(r'"([^"]+)"', re.search(name + r" = listOf\(([^\n]*)\)\n", a).group(1)))
        self.assertFalse(keys("MEASURE") & keys("PROBE"))

    def test_im_manifest(self):
        m = helpers.read("keyboard", "app", "src", "main", "AndroidManifest.xml")
        self.assertIn('android:name=".CalibrationActivity"', m)


if __name__ == "__main__":
    unittest.main()
