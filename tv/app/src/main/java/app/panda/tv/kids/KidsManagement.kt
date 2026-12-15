package app.panda.tv.kids

import android.content.Context
import android.os.Build
import android.os.SystemClock
import app.panda.tv.model.Json
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/** 仅接受已通过家长验证的管理请求。网络请求由网页服务的工作线程执行。 */
class KidsManagement(context: Context) {
    private val prefs = context.getSharedPreferences("kids", Context.MODE_PRIVATE)
    private val pairings = mutableMapOf<String, Pairing>()

    private class Pairing(val url: String, val api: KidsApi) {
        val expires = SystemClock.elapsedRealtime() + 600_000L
        var id = ""
        var pollToken = ""
    }

    fun closeSession(session: String) {
        synchronized(pairings) { pairings.remove(session) }
    }

    fun handle(action: String, body: Map<String, Any?>, session: String): Map<String, Any?> {
        synchronized(pairings) {
            val now = SystemClock.elapsedRealtime()
            pairings.values.removeAll { it.expires <= now }
        }
        return when (action) {
            "config" -> config()
            "save" -> {
                val seconds = Json.positiveInt(body["intervalSeconds"])
                require(seconds != null && seconds >= 10) { "请输入不小于 10 的整数。" }
                // 与电视端 WatchGate 创建待答任务的操作在同一线程执行。
                runBlocking(Dispatchers.Main.immediate) {
                    requireEditable()
                    prefs.edit().putInt("intervalSeconds", seconds).apply()
                    config()
                }
            }
            "pair" -> startPairing(session, Json.text(body["baseUrl"]).orEmpty())
            "poll" -> poll(session)
            "cancel" -> {
                closeSession(session)
                emptyMap()
            }
            else -> throw IllegalArgumentException("未知的儿童管理操作。")
        }
    }

    private fun config(): Map<String, Any?> = mapOf(
        "intervalSeconds" to prefs.getInt("intervalSeconds", 60),
        "baseUrl" to prefs.getString("baseUrl", ""),
        "paired" to !prefs.getString("token", null).isNullOrBlank(),
        "pending" to prefs.contains("eventId"),
    )

    private fun requireEditable() {
        require(!prefs.contains("eventId")) { "请先在电视上完成当前题目，再修改设置。" }
    }

    private fun startPairing(session: String, url: String): Map<String, Any?> {
        requireEditable()
        val pairing = Pairing(url, KidsApi(url, ""))
        synchronized(pairings) { pairings[session] = pairing }
        var started = false
        try {
            val response = pairing.post("/device/pairings", JSONObject().put("name", Build.MODEL))
            val id = response.opt("id") as? String
            val code = response.opt("code") as? String
            val secret = response.opt("poll_token") as? String
            require(id != null && id.matches(Regex("[A-Za-z0-9_-]{1,128}")) &&
                code != null && code.matches(Regex("[A-Za-z0-9]{6,12}")) && !secret.isNullOrBlank()) {
                "题库未返回有效的配对信息，请检查服务地址。"
            }
            synchronized(pairings) {
                requireCurrent(session, pairing)
                requireEditable()
                pairing.id = id
                pairing.pollToken = secret
                started = true
            }
            return mapOf("code" to code)
        } finally {
            if (!started) synchronized(pairings) {
                if (pairings[session] === pairing) pairings.remove(session)
            }
        }
    }

    private fun poll(session: String): Map<String, Any?> {
        val pairing = synchronized(pairings) { pairings[session]?.takeIf { it.id.isNotBlank() } }
            ?: throw IllegalArgumentException("配对已失效，请重新获取配对码。")
        val result = pairing.post("/device/pairings/${pairing.id}/poll", JSONObject().put("poll_token", pairing.pollToken))
        return runBlocking(Dispatchers.Main.immediate) {
            synchronized(pairings) {
                // 轮询过程中可能已取消、退出或开始另一轮配对。
                requireCurrent(session, pairing)
                requireEditable()
                if (result.opt("status") == "pending") return@synchronized mapOf("waiting" to true)
                val token = result.opt("token") as? String
                require(result.opt("status") == "paired" && !token.isNullOrBlank() &&
                    token.all { it in '!'..'~' }) { "题库未返回有效的设备凭证，请重新配对。" }
                prefs.edit().putString("baseUrl", pairing.url).putString("token", token).apply()
                pairings.clear()
                config()
            }
        }
    }

    private fun requireCurrent(session: String, pairing: Pairing) {
        require(pairings[session] === pairing && pairing.expires > SystemClock.elapsedRealtime()) {
            "配对已失效，请重新获取配对码。"
        }
    }

    private fun Pairing.post(path: String, body: JSONObject): JSONObject = try {
        api.request("POST", path, body)
    } catch (e: IOException) {
        // 不将第三方服务返回的任意错误内容转发给网页。
        val message = when (e) {
            is java.io.InterruptedIOException, is javax.net.ssl.SSLException -> KidsApi.userMessage(e)
            else -> when (e.message) {
                "配对已失效，请重新获取配对码", "设备已解绑" -> "配对已失效，请重新获取配对码。"
                else -> "题库请求失败，请检查服务地址和网络后重试。"
            }
        }
        throw IllegalArgumentException(message, e)
    }
}
