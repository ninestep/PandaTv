package app.panda.tv.kids

import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

class EdgeSpeechTest {
    @Test fun escapesTextAndPreservesVoiceSettings() {
        val xml = EdgeSpeech.ssml("A&B <hi>", "en-GB-SoniaNeural", -20, 3)
        assertTrue(xml.contains("(en-GB, SoniaNeural)"))
        assertTrue(xml.contains("pitch='+3Hz' rate='-20%'"))
        assertTrue(xml.contains("A&amp;B &lt;hi&gt;"))
        assertThrows(IOException::class.java) { EdgeSpeech.ssml("a", "bad'voice", 0, 0) }
    }

    @Test fun stripsBinaryHeadersAndRejectsTruncation() {
        val output = ByteArrayOutputStream()
        val header = "Path:audio\r\nContent-Type:audio/mpeg\r\n"
        for (part in listOf("abc", "def")) {
            val data = Buffer().writeShort(header.length).writeUtf8(header).writeUtf8(part)
            EdgeSpeech.appendAudio(output, data.readByteString())
        }
        assertEquals("abcdef", output.toString("UTF-8"))
        assertThrows(IOException::class.java) {
            EdgeSpeech.appendAudio(output, Buffer().writeShort(250).readByteString())
        }
    }
}
