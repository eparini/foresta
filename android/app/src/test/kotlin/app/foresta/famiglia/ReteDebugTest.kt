package app.foresta.famiglia

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
class ReteDebugTest {
    @Test
    fun `in chiaro solo verso l'emulatore e questo computer`() {
        val domini = mutableListOf<String>()
        RuntimeEnvironment.getApplication().resources.getXml(R.xml.rete).use { xml ->
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (xml.eventType == XmlPullParser.START_TAG && xml.name == "domain") domini += xml.nextText().trim()
            }
        }
        assertEquals(listOf("10.0.2.2", "localhost"), domini)
    }
}
