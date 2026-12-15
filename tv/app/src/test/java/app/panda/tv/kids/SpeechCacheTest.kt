package app.panda.tv.kids

import java.io.File
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpeechCacheTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun changedAssetNeverReplaysOlderVersionAndEvictionPreservesRecentlyReadFiles() {
        val cache = SpeechCache(files.root, limit = 4)
        val first = "a".repeat(64)
        val second = "b".repeat(64)
        val replacement = "c".repeat(64)
        val audio = byteArrayOf(1, 2)
        cache.put(first, audio)
        cache.put(second, audio)
        File(files.root, "$first.mp3").setLastModified(1000)
        File(files.root, "$second.mp3").setLastModified(2000)
        assertNull(cache.read(replacement))
        assertArrayEquals(audio, cache.read(first))
        cache.put(replacement, byteArrayOf(3, 4))
        assertNull(cache.read(second))
        assertArrayEquals(audio, cache.read(first))
        assertArrayEquals(byteArrayOf(3, 4), cache.read(replacement))
        cache.remove(replacement)
        assertNull(cache.read(replacement))
    }

    @Test fun rejectsUnsafePathsAndEmptyAudio() {
        val cache = SpeechCache(files.root)
        assertThrows(IOException::class.java) { cache.put("../bad", byteArrayOf(1)) }
        assertThrows(IOException::class.java) { cache.read("/outside") }
        assertThrows(IOException::class.java) { cache.put("e".repeat(64), byteArrayOf()) }
    }
}
