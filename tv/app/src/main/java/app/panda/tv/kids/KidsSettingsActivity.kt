package app.panda.tv.kids

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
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
    private lateinit var code: TextView
    private lateinit var address: EditText
    private lateinit var pair: LinearLayout

    private fun dp(value: Int) = Theme.dp(this, value)
    private fun pending() = !prefs.getString("eventId", null).isNullOrBlank()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = KidsUi.page(this, "儿童答题") { finish() }
        fun row(view: View, gap: Int = 9) {
            page.addView(view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(gap) })
        }
        fun field(label: String, editor: EditText, action: LinearLayout) {
            editor.imeOptions = EditorInfo.IME_ACTION_DONE
            editor.setOnEditorActionListener { _, actionId, _ ->
                if (actionId != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
                val keyboard = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                keyboard.hideSoftInputFromWindow(editor.windowToken, 0)
                action.requestFocus()
            }
            editor.setOnKeyListener { _, key, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (key) {
                    KeyEvent.KEYCODE_DPAD_RIGHT -> action.requestFocus()
                    KeyEvent.KEYCODE_DPAD_UP -> editor.focusSearch(View.FOCUS_UP)?.requestFocus() == true
                    KeyEvent.KEYCODE_DPAD_DOWN -> editor.focusSearch(View.FOCUS_DOWN)?.requestFocus() == true
                    else -> false
                }
            }
            row(Theme.label(this, label, 13.5f, Theme.BAMBOO_400, bold = true), 15)
            row(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                clipChildren = false
                clipToPadding = false
                addView(editor, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(16) })
                addView(action, LinearLayout.LayoutParams(dp(152), -2))
            })
        }
        if (pending()) {
            row(Theme.label(this, "请先完成当前题目，再修改设置。", 15f, Theme.PAPER_70))
            return
        }
        val seconds = input("出题间隔（秒）", InputType.TYPE_CLASS_NUMBER).apply {
            setText(prefs.getInt("intervalSeconds", 60).toString())
            setSelectAllOnFocus(true)
        }
        val feedback = Theme.label(this, "按实际播放时间累计，最少 10 秒。", 13.5f, Theme.PAPER_70)
        feedback.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        val save = Theme.pillButton(this, "保存间隔", sp = 15f).apply {
            setOnClickListener {
                val value = seconds.text.toString().toIntOrNull()
                if (value == null || value < 10) {
                    seconds.requestFocus()
                    feedback.setTextColor(Theme.CINNABAR_400)
                    feedback.text = "请输入不小于 10 的整数。"
                } else if (!pending()) {
                    prefs.edit().putInt("intervalSeconds", value).apply()
                    feedback.setTextColor(Theme.BAMBOO_400)
                    feedback.text = "已保存，每观看 ${value} 秒出一道题。"
                }
            }
        }
        field("出题间隔（秒）", seconds, save)
        row(feedback)
        val paired = !prefs.getString("token", null).isNullOrBlank()
        address = input("题库服务地址", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        address.hint = "https://…"
        address.setText(prefs.getString("baseUrl", ""))
        pair = Theme.pillButton(this, if (paired) "重新配对" else "获取配对码", sp = 15f)
        pair.setOnClickListener { startPairing() }
        field("题库服务地址", address, pair)
        code = Theme.label(this, sp = 26f, color = Theme.PAPER_50, bold = true).apply {
            visibility = View.GONE
            letterSpacing = 0.08f
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        row(code, 15)
        status = Theme.label(this, if (paired) "已配对，使用在线题库" else "未配对，使用本地加法题", 13.5f,
            if (paired) Theme.BAMBOO_400 else Theme.PAPER_70, maxLines = 3)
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
        setTextSize(TypedValue.COMPLEX_UNIT_PX, Theme.textPx(context, 15f))
        Theme.applyTypeface(this)
        background = Theme.focusBox(context, Theme.INK_900, Theme.INK_850, Theme.LINE_2, radiusDp = 14)
        setPadding(dp(18), dp(12), dp(18), dp(12))
        Theme.focusScale(this, 1.012f)
    }

    private fun startPairing() {
        if (pair.visibility != View.VISIBLE || pending()) return
        val url = address.text.toString().trim()
        val api = try {
            KidsApi(url, "")
        } catch (e: IllegalArgumentException) {
            address.requestFocus()
            status.setTextColor(Theme.CINNABAR_400)
            status.text = "请输入完整的 HTTP 或 HTTPS 题库地址。"
            return
        }
        val cancel = Theme.pillButton(this, "取消配对", sp = 15f)
        val parent = pair.parent as LinearLayout
        parent.addView(cancel, parent.indexOfChild(pair), pair.layoutParams)
        cancel.requestFocus()
        pair.visibility = View.GONE
        address.isEnabled = false
        status.setTextColor(Theme.PAPER_70)
        status.text = "正在获取配对码…"
        val job = scope.launch {
            try {
                val pairing = withContext(Dispatchers.IO) {
                    api.request("POST", "/device/pairings", JSONObject().put("name", Build.MODEL))
                }
                val path = "/device/pairings/${pairing.getString("id")}/poll"
                val body = JSONObject().put("poll_token", pairing.getString("poll_token"))
                code.text = pairing.getString("code")
                code.visibility = View.VISIBLE
                status.text = "请在题库后台的「设备」页面输入上方配对码，10 分钟内有效。"
                while (isActive) {
                    delay(3000)
                    val result = withContext(Dispatchers.IO) { api.request("POST", path, body) }
                    if (result.getString("status") == "pending") continue
                    val token = result.getString("token")
                    if (result.getString("status") != "paired" || token.isBlank()) throw JSONException("Invalid pairing")
                    if (pending()) {
                        status.setTextColor(Theme.AMBER_400)
                        status.text = "请先完成当前题目，再重新配对。"
                        return@launch
                    }
                    prefs.edit().putString("baseUrl", url).putString("token", token).apply()
                    (pair.getChildAt(0) as TextView).text = "重新配对"
                    status.setTextColor(Theme.BAMBOO_400)
                    status.text = "配对成功，已连接在线题库。"
                    return@launch
                }
            } catch (e: IOException) {
                status.setTextColor(Theme.CINNABAR_400)
                status.text = KidsApi.userMessage(e)
            } catch (e: JSONException) {
                status.setTextColor(Theme.CINNABAR_400)
                status.text = "配对信息不完整，请确认题库服务地址。"
            } finally {
                code.visibility = View.GONE
                val restoreFocus = cancel.hasFocus()
                pair.visibility = View.VISIBLE
                address.isEnabled = true
                if (!isDestroyed && !isFinishing && restoreFocus) pair.requestFocus()
                parent.removeView(cancel)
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
