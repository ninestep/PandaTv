package app.panda.tv.kids

import android.util.Log
import app.panda.tv.PandaTvApp
import app.panda.tv.storage.writeAtomic
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

private const val MAX_ASSET = 8 * 1024 * 1024
private const val TAG = "PandaSpeech"
private val assetKey = Regex("[0-9a-f]{64}")

internal class SpeechCache(private val directory: File, private val limit: Long = 64L * 1024 * 1024) {
    private fun file(key: String): File {
        if (!assetKey.matches(key)) throw IOException("朗读素材编号无效")
        return File(directory, "$key.mp3")
    }

    fun read(key: String): ByteArray? {
        val file = file(key)
        if (file.length() !in 1L..MAX_ASSET.toLong()) return null
        val audio = file.readBytes()
        file.setLastModified(System.currentTimeMillis())
        return audio
    }

    fun put(key: String, audio: ByteArray) {
        val target = file(key)
        if (audio.isEmpty() || audio.size > MAX_ASSET) throw IOException("音频大小无效")
        writeAtomic(target, audio)
        var remaining = limit - audio.size
        directory.listFiles()?.filter { it != target && it.extension == "mp3" }
            ?.sortedByDescending { it.lastModified() }?.forEach { entry ->
                remaining -= entry.length()
                if (remaining < 0) entry.delete()
            }
    }

    fun remove(key: String) {
        val file = file(key)
        if (file.exists() && !file.delete()) Log.w(TAG, "无法移除损坏的朗读缓存")
    }
}

/** 只在服务端确认当前素材版本后读取缓存。离开题目后解除界面回调，已领取的合成仍可完成上传。 */
internal class SpeechAssets(
    private val app: PandaTvApp,
    private val api: KidsApi,
    private val task: String,
    private val issue: String,
    private val text: String,
) {
    fun interface Receiver { fun receive(audio: ByteArray?) }

    private val cache = SpeechCache(File(app.cacheDir, "kids-speech"))
    private var receiver: Receiver? = null
    private var loading = false
    private var playbackKey: String? = null

    fun detach() { receiver = null }

    fun discard() {
        val key = playbackKey ?: return
        app.appScope.launch(Dispatchers.IO) { cache.remove(key) }
    }

    fun load(target: Receiver) {
        receiver = target
        if (loading) return
        loading = true
        app.appScope.launch {
            try {
                val claim = claim()
                val status = claim.getString("status")
                if (status == "failed" || status == "waiting") {
                    receiver?.receive(null)
                    return@launch
                }
                val key = claim.getString("key")
                if (!assetKey.matches(key)) throw IOException("朗读素材编号无效")
                when (status) {
                    "ready" -> {
                        if (receiver == null) return@launch
                        playbackKey = key
                        val audio = withContext(Dispatchers.IO) { download(key) }
                        receiver?.receive(audio)
                    }
                    "generate" -> generate(key, claim)
                    else -> receiver?.receive(null)
                }
            } catch (error: IOException) {
                Log.w(TAG, "朗读素材不可用，改用系统语音：${error.javaClass.simpleName}")
                receiver?.receive(null)
            } catch (error: JSONException) {
                Log.w(TAG, "朗读素材响应格式无效")
                receiver?.receive(null)
            } finally {
                loading = false
                receiver = null
            }
        }
    }

    private suspend fun claim(): JSONObject {
        val body = JSONObject().put("issue_id", issue)
        var result = withContext(Dispatchers.IO) { api.claimSpeech(task, body) }
        for (wait in listOf(600L, 1200L, 2400L, 4000L)) {
            if (result.optString("status") != "waiting") break
            delay(wait)
            if (receiver == null) break
            result = withContext(Dispatchers.IO) { api.claimSpeech(task, body) }
        }
        return result
    }

    private fun download(key: String): ByteArray {
        try {
            cache.read(key)?.let { return it }
        } catch (error: IOException) {
            Log.w(TAG, "无法读取朗读缓存，将重新下载")
        }
        val audio = api.speech(task, issue, key).execute().use { response ->
            if (!response.isSuccessful || response.header("Content-Type")?.startsWith("audio/mpeg") != true)
                throw IOException("未取得朗读素材")
            response.peekBody(MAX_ASSET + 1L).bytes()
        }
        if (audio.size !in 1..MAX_ASSET) throw IOException("音频大小无效")
        save(key, audio)
        return audio
    }

    private fun save(key: String, audio: ByteArray) {
        try {
            cache.put(key, audio)
        } catch (error: IOException) {
            Log.w(TAG, "朗读缓存写入失败")
        }
    }

    private suspend fun generate(key: String, claim: JSONObject) {
        val lease = claim.getString("lease")
        val audio = try {
            withContext(Dispatchers.IO) {
                EdgeSpeech.synthesize(text, claim.getString("voice"), claim.getInt("rate"),
                    claim.getInt("pitch"), claim.getJSONObject("edge"))
            }.also { if (it.size !in 1..MAX_ASSET) throw IOException("合成音频大小无效") }
        } catch (error: IOException) {
            reportFailure(lease)
            throw error
        } catch (error: JSONException) {
            reportFailure(lease)
            throw error
        }
        playbackKey = key
        receiver?.receive(audio)
        app.appScope.launch(Dispatchers.IO) {
            try {
                api.uploadSpeech(task, issue, lease, audio)
                save(key, audio)
            } catch (error: IOException) {
                Log.w(TAG, "朗读素材上传失败：${error.javaClass.simpleName}")
                reportFailure(lease)
            }
        }
    }

    private fun reportFailure(lease: String) {
        app.appScope.launch(Dispatchers.IO) {
            try {
                api.failSpeech(task, JSONObject().put("issue_id", issue).put("lease", lease))
            } catch (error: IOException) {
                Log.w(TAG, "无法通知题库释放合成任务，等待租约到期")
            }
        }
    }
}
