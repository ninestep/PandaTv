package app.panda.tv.kids

import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 仅在题库分配合成任务后直连 Edge。连接不携带题库凭证，不接受服务器指定的目标地址。 */
internal object EdgeSpeech {
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(8, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
    private const val LIMIT = 8 * 1024 * 1024
    private const val CONFIG = """{"context":{"synthesis":{"audio":{"metadataoptions":{"sentenceBoundaryEnabled":"false","wordBoundaryEnabled":"false"},"outputFormat":"audio-24khz-48kbitrate-mono-mp3"}}}}"""

    private fun id() = UUID.randomUUID().toString().replace("-", "")
    private fun signed(value: Int) = if (value >= 0) "+$value" else value.toString()

    internal fun ssml(text: String, voice: String, rate: Int, pitch: Int): String {
        val match = Regex("([a-z]{2}-[A-Z]{2})-([a-zA-Z]+Neural)").matchEntire(voice)
            ?: throw IOException("音色无效")
        if (rate !in -50..50 || pitch !in -50..50) throw IOException("语速或音调无效")
        val (locale, name) = match.destructured
        val content = text.replace(Regex("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]"), " ")
            .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        return "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>" +
            "<voice name='Microsoft Server Speech Text to Speech Voice ($locale, $name)'>" +
            "<prosody pitch='${signed(pitch)}Hz' rate='${signed(rate)}%' volume='+0%'>" +
            "$content</prosody></voice></speak>"
    }

    @JvmStatic
    @Throws(IOException::class)
    fun synthesize(text: String, voice: String, rate: Int, pitch: Int, edge: JSONObject): ByteArray {
        val url = HttpUrl.Builder().scheme("https").host("speech.platform.bing.com")
            .addPathSegments("consumer/speech/synthesize/readaloud/edge/v1")
            .addQueryParameter("TrustedClientToken", edge.getString("client"))
            .addQueryParameter("ConnectionId", id())
            .addQueryParameter("Sec-MS-GEC", edge.getString("gec"))
            .addQueryParameter("Sec-MS-GEC-Version", edge.getString("version")).build()
        val request = try {
            Request.Builder().url(url)
                .header("Origin", edge.getString("origin")).header("User-Agent", edge.getString("agent"))
                .header("Cache-Control", "no-cache").header("Pragma", "no-cache")
                .header("Accept-Language", "en-US,en;q=0.9").build()
        } catch (error: IllegalArgumentException) {
            throw IOException("题库返回的朗读连接参数无效")
        }
        val timestamp = edge.getString("timestamp")
        val payload = ssml(text, voice, rate, pitch)
        val audio = ByteArrayOutputStream()
        val done = CountDownLatch(1)
        var failure: IOException? = null
        val socket = client.newWebSocket(request, object : WebSocketListener() {
            private fun finish(error: IOException?) {
                if (done.count > 0) {
                    failure = error
                    done.countDown()
                }
            }

            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send("X-Timestamp:$timestamp\r\nContent-Type:application/json; charset=utf-8\r\n" +
                    "Path:speech.config\r\n\r\n$CONFIG\r\n")
                webSocket.send("X-RequestId:${id()}\r\nContent-Type:application/ssml+xml\r\n" +
                    "X-Timestamp:${timestamp}Z\r\nPath:ssml\r\n\r\n$payload")
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (done.count == 0L) return
                try {
                    appendAudio(audio, bytes)
                } catch (error: IOException) {
                    finish(error)
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.substringBefore("\r\n\r\n").lines().contains("Path:turn.end")) {
                    finish(if (audio.size() == 0) IOException("合成未返回音频") else null)
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) =
                finish(IOException("合成连接提前关闭"))

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                finish(IOException("语音连接失败（${response?.code ?: "网络异常"}）"))
        })
        try {
            if (!done.await(25, TimeUnit.SECONDS)) throw IOException("语音合成超时")
            failure?.let { throw it }
            return audio.toByteArray()
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("语音合成已取消", error)
        } finally {
            socket.cancel()
        }
    }

    internal fun appendAudio(out: ByteArrayOutputStream, frame: ByteString) {
        if (frame.size < 2) throw IOException("缺少音频头")
        val offset = 2 + (frame[0].toInt() and 255) * 256 + (frame[1].toInt() and 255)
        if (offset > frame.size || frame.size - offset > LIMIT - out.size()) throw IOException("音频长度无效")
        val headers = frame.substring(2, offset).utf8().lines()
        if ("Path:audio" !in headers) throw IOException("无效的朗读数据")
        if (offset == frame.size) return
        if ("Content-Type:audio/mpeg" !in headers) throw IOException("朗读格式无效")
        frame.substring(offset).write(out)
    }
}
