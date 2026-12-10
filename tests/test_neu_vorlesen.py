"""Neu: WhatsApp-Nachrichten durch langes Drücken vorlesen (Bedienungshilfe-Dienst).

Hier werden die Schutzregeln im Quelltext abgesichert. Die Textaufbereitung prüfen die Kotlin-Tests
(cd keyboard && ./gradlew testDebugUnitTest). Ob WhatsApp das lange Drücken meldet, zeigt nur das Handy.
"""
import unittest

import helpers


def main_file(*parts):
    return helpers.read("keyboard", "app", "src", "main", *parts)


class TestVorlesen(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.service = main_file("java", "de", "henri", "keyboard", "ReadAloudService.kt")
        cls.config = main_file("res", "xml", "read_aloud_service.xml")

    def test_nur_whatsapp(self):
        self.assertIn('android:packageNames="com.whatsapp,com.whatsapp.w4b"', self.config)
        self.assertIn('android:accessibilityEventTypes="typeViewLongClicked|typeViewClicked"', self.config)

    def test_text_verlaesst_das_handy_nicht_und_wird_nicht_gespeichert(self):
        self.assertNotIn("Api.", self.service)
        self.assertNotIn("Log.", self.service)
        self.assertEqual(self.service.count("putString("), 1)
        saved = self.service[self.service.index("private fun remember("):self.service.index("fun lastResult(")]
        self.assertNotRegex(saved, r"\btext\b", "gespeichert werden nur Uhrzeit und Anzahl")

    def test_nur_das_system_darf_den_dienst_binden(self):
        manifest = main_file("AndroidManifest.xml")
        self.assertIn('android:name=".ReadAloudService"', manifest)
        self.assertIn("android.permission.BIND_ACCESSIBILITY_SERVICE", manifest)


if __name__ == "__main__":
    unittest.main()
