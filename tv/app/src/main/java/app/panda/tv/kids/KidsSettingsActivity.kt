package app.panda.tv.kids

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import app.panda.tv.ui.Theme
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

class KidsSettingsActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("kids", MODE_PRIVATE) }
    private val scope = MainScope()
    private lateinit var status: TextView
    private lateinit var address: EditText
    private lateinit var pair: LinearLayout

    private fun dp(value: Int) = Theme.dp(this, value)
    private fun pending() = !prefs.getString("eventId", null).isNullOrBlank()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(105), dp(32), dp(105), dp(32))
        }
        setContentView(ScrollView(this).apply { addView(page) })
        fun row(view: View, gap: Int = 10) {
            page.addView(view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(gap) })
        }
        row(Theme.label(this, "儿童答题", 24f, bold = true))
        if (pending()) {
            row(Theme.label(this, "请先完成当前题目，再修改设置。", 16f))
            row(Theme.pillButton(this, "返回").apply { setOnClickListener { finish() } })
            return
        }
        val seconds = input("出题间隔（秒）", InputType.TYPE_CLASS_NUMBER).apply {
            setText(prefs.getInt("intervalSeconds", 60).toString())
            setSelectAllOnFocus(true)
        }
        row(Theme.label(this, "累计观看多少秒后出题（最少 10 秒）", 16f), 20)
        row(seconds)
        val save = Theme.pillButton(this, "保存间隔", sp = 16f).apply {
            setOnClickListener {
                val value = seconds.text.toString().toIntOrNull()
                if (value == null || value < 10) {
                    seconds.requestFocus()
                    seconds.error = "请输入至少 10 秒的整数"
                } else if (!pending()) {
                    prefs.edit().putInt("intervalSeconds", value).apply()
                    Toast.makeText(context, "已保存，每观看 ${value} 秒出题", Toast.LENGTH_SHORT).show()
                }
            }
        }
        row(save)
        val paired = !prefs.getString("token", null).isNullOrBlank()
        row(Theme.label(this, "题库服务地址", 16f), 20)
        address = input("题库服务地址", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        address.hint = "https://…"
        address.setText(prefs.getString("baseUrl", ""))
        row(address)
        pair = Theme.pillButton(this, if (paired) "重新配对" else "获取配对码", sp = 16f)
        pair.setOnClickListener { startPairing() }
        row(pair)
        status = Theme.label(this, if (paired) "已配对，使用在线题库" else "未配对，使用本地加法题", 16f,
            Theme.BAMBOO_400, maxLines = 3)
        status.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        row(status)
        save.requestFocus()
    }

    private fun input(label: String, type: Int) = EditText(this).apply {
        hint = label
        contentDescription = label
        inputType = type
        isSingleLine = true
        setTextColor(Theme.PAPER_100)
        setHintTextColor(Theme.PAPER_70)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, Theme.textPx(context, 16f))
        Theme.applyTypeface(this)
        background = Theme.focusBox(context, Theme.INK_900, Theme.INK_850, Theme.LINE_2)
        setPadding(dp(14), dp(10), dp(14), dp(10))
    }

    private fun startPairing() {
        if (pair.visibility != View.VISIBLE || pending()) return
        val url = address.text.toString().trim()
        val api = try {
            KidsApi(url, "")
        } catch (e: IllegalArgumentException) {
            address.requestFocus()
            address.error = "请输入完整的 HTTP 或 HTTPS 题库地址"
            return
        }
        val cancel = Theme.pillButton(this, "取消配对", sp = 16f)
        val parent = pair.parent as LinearLayout
        parent.addView(cancel, parent.indexOfChild(pair), pair.layoutParams)
        cancel.requestFocus()
        pair.visibility = View.GONE
        address.isEnabled = false
        status.text = "正在获取配对码…"
        val job = scope.launch {
            try {
                val pairing = withContext(Dispatchers.IO) {
                    api.request("POST", "/device/pairings", JSONObject().put("name", Build.MODEL))
                }
                val path = "/device/pairings/${pairing.getString("id")}/poll"
                val body = JSONObject().put("poll_token", pairing.getString("poll_token"))
                status.text = "配对码  ${pairing.getString("code")}\n请在题库后台的「设备」页面输入配对码，10 分钟内有效。"
                while (isActive) {
                    delay(3000)
                    val result = withContext(Dispatchers.IO) { api.request("POST", path, body) }
                    if (result.getString("status") == "pending") continue
                    val token = result.getString("token")
                    if (result.getString("status") != "paired" || token.isBlank()) throw JSONException("Invalid pairing")
                    if (pending()) {
                        status.text = "请先完成当前题目，再重新配对。"
                        return@launch
                    }
                    prefs.edit().putString("baseUrl", url).putString("token", token).apply()
                    status.text = "配对成功，已连接在线题库。按返回键退出设置。"
                    return@launch
                }
            } catch (e: IOException) {
                status.text = "配对失败，请检查题库地址和网络后重试。\n${e.message.orEmpty()}"
            } catch (e: JSONException) {
                status.text = "配对信息不完整，请确认题库服务地址。"
            } finally {
                parent.removeView(cancel)
                pair.visibility = View.VISIBLE
                address.isEnabled = true
                if (!isDestroyed && !isFinishing) pair.requestFocus()
            }
        }
        cancel.setOnClickListener {
            job.cancel()
            status.text = "已停止配对，原设置保持不变。"
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
