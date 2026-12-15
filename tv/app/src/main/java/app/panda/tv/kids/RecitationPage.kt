package app.panda.tv.kids

import android.app.Activity
import android.os.CountDownTimer
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import app.panda.tv.ui.Theme
import org.json.JSONArray
import org.json.JSONObject

internal class RecallInput(private val length: Int, private val deadline: Long) {
    private val selected = mutableListOf<Pair<String, String>>()

    fun choose(id: String, value: String, now: Long) {
        if (now < deadline && selected.size < length) selected.add(id to value)
    }

    fun delete(now: Long) {
        if (now < deadline && selected.isNotEmpty()) selected.removeAt(selected.lastIndex)
    }

    fun fill(stem: String): String {
        val slots = (0 until length).joinToString(" ") { selected.getOrNull(it)?.second ?: "＿" }
        return stem.replaceFirst("___", slots)
    }

    fun ids() = selected.map { it.first }
    val complete get() = selected.size == length
}

internal class RecitationPage(private val activity: Activity) {
    fun interface Submit { fun send(ids: JSONArray) }

    private var speech: RecitationSpeech? = null
    private var timer: CountDownTimer? = null

    // 触屏设备也需要接收遥控焦点。按下时先聚焦，抬起时仍由系统触发一次点击。
    private fun View.enableMixedInput() {
        isFocusableInTouchMode = true
        setOnTouchListener { view, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) view.requestFocus()
            false
        }
    }

    fun stopSpeech() { speech?.stop() }

    fun cancel() {
        timer?.cancel()
        timer = null
        speech?.close()
        speech = null
    }

    fun show(api: KidsApi, taskId: String, issue: JSONObject, begin: Runnable, submit: Submit): TextView {
        val question = issue.getJSONObject("question")
        val english = question.getString("kind") == "english"
        val original = question.getString("stem")
        val caption = question.getString("explanation")
        val recall = issue.has("remaining_ms")
        if (recall) require(original.contains("___"))
        // 长篇在记忆页完整显示，答题时让填空处和选字区保持在同一屏。
        val stem = if (recall && (original.length > 100 || original.count { it == '\n' } > 3)) {
            val before = original.substringBefore("___").takeLast(36).replace('\n', ' ')
            val after = original.substringAfter("___").take(36).replace('\n', ' ')
            (if (original.indexOf("___") > 36) "…" else "") + before + "___" + after +
                (if (original.substringAfter("___").length > 36) "…" else "")
        } else original
        val title = if (english) "英文背诵" else "古诗背诵"
        val page = KidsUi.question(activity, title)
        val notice = KidsUi.notice(activity, page, "")
        fun line(text: String, size: Float, color: Int): TextView {
            val label = Theme.label(activity, text, size, color, bold = true, maxLines = 0)
            label.gravity = Gravity.CENTER
            page.addView(label, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            return label
        }
        if (!english) line(caption, 18f, Theme.PAPER_70)
        val body = line(stem, if (stem.length > 60) 19f else 25f, Theme.PAPER_100)
        if (english) line(caption, 18f, Theme.PAPER_70)
        if (!recall) {
            line("记住后有 ${question.getInt("countdown_seconds")} 秒答题", 15f, Theme.BAMBOO_400)
            val feedback = KidsUi.notice(activity, page, "")
            val reader = RecitationSpeech(activity, api, taskId, issue.getString("id"), stem, english, feedback)
            speech = reader
            val row = KidsUi.row(activity, page)
            KidsUi.action(activity, row, "重读", false) { reader.speak() }
                .enableMixedInput()
            val ready = KidsUi.action(activity, row, "记住了", true) { begin.run() }
            ready.enableMixedInput()
            ready.requestFocus()
            reader.speak()
            return notice
        }

        val remaining = issue.getLong("remaining_ms").coerceAtLeast(0)
        val length = question.getInt("blank_length")
        val columns = question.getInt("columns")
        val options = question.getJSONArray("options")
        require(length in 1..20 && columns in 2..5 && options.length() in 4..25 &&
            options.length() % columns == 0)
        val input = RecallInput(length, SystemClock.elapsedRealtime() + remaining)
        body.text = input.fill(stem)
        val clock = line("", 16f, Theme.BAMBOO_400)
        val grid = GridLayout(activity).apply {
            columnCount = columns
            clipChildren = false
        }
        page.addView(grid, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(8)
        })
        val size = dp(if (options.length() / columns > 3) 46 else 60)
        val tiles = List(options.length()) { index ->
            val option = options.getJSONObject(index)
            val id = option.getString("id")
            val value = option.getString("value")
            val tile = Theme.label(activity, value, 22f, bold = true).apply {
                this.id = View.generateViewId()
                gravity = Gravity.CENTER
                enableMixedInput()
                background = Theme.focusBox(activity, Theme.INK_900, Theme.INK_850, radiusDp = 10)
                Theme.focusScale(this, 1.05f)
                setOnClickListener {
                    input.choose(id, value, SystemClock.elapsedRealtime())
                    body.text = input.fill(stem)
                }
            }
            grid.addView(tile, GridLayout.LayoutParams().apply {
                width = size
                height = size
                val gap = dp(4)
                setMargins(gap, gap, gap, gap)
            })
            tile
        }
        val row = KidsUi.row(activity, page)
        val delete = Theme.pillButton(activity, "删除上一格", sp = 15f).apply {
            id = View.generateViewId()
            enableMixedInput()
            setOnClickListener {
                input.delete(SystemClock.elapsedRealtime())
                body.text = input.fill(stem)
            }
        }
        row.addView(delete)
        fun submitAnswer() {
            if (timer == null || activity.isFinishing || activity.isDestroyed) return
            timer?.cancel()
            timer = null
            submit.send(JSONArray(input.ids()))
        }
        val confirm = KidsUi.action(activity, row, "确认答案", true) {
            if (input.complete) submitAnswer()
            else Toast.makeText(activity, "请先填完所有空格", Toast.LENGTH_SHORT).show()
        }
        confirm.enableMixedInput()
        delete.nextFocusRightId = confirm.id
        confirm.nextFocusLeftId = delete.id
        delete.nextFocusUpId = tiles[tiles.size - columns].id
        confirm.nextFocusUpId = tiles.last().id
        tiles.forEachIndexed { i, tile ->
            tile.nextFocusLeftId = tiles[if (i % columns == 0) i else i - 1].id
            tile.nextFocusRightId = tiles[if (i % columns == columns - 1) i else i + 1].id
            if (i >= columns) tile.nextFocusUpId = tiles[i - columns].id
            tile.nextFocusDownId = tiles.getOrNull(i + columns)?.id
                ?: if (i % columns < columns / 2) delete.id else confirm.id
        }
        tiles.first().requestFocus()
        timer = object : CountDownTimer(remaining, 1000) {
            override fun onTick(ms: Long) {
                clock.text = "${(ms + 999) / 1000} 秒后自动判题 · 同一格可重复选"
            }

            override fun onFinish() = submitAnswer()
        }.apply { onTick(remaining) }
        timer?.start()
        return notice
    }

    private fun dp(value: Int) = KidsUi.dp(activity, value)
}
