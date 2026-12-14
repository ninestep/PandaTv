package app.panda.tv.kids

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.text.SpannableStringBuilder
import android.text.style.ImageSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.panda.tv.ui.SettingsPage
import app.panda.tv.ui.Theme
import app.panda.tv.ui.TvIcon

internal object KidsUi {
    fun page(activity: Activity, title: String, back: () -> Unit): LinearLayout {
        val page = SettingsPage(activity, title, back)
        activity.setContentView(page.scroll)
        return page.col
    }

    @JvmStatic fun question(activity: Activity, title: String) = page(activity, title, activity::finish)
    @JvmStatic fun dp(activity: Activity, value: Int) = Theme.dp(activity, value)
    @JvmStatic fun imageWidth(activity: Activity, columns: Int): Int {
        val width = Theme.metrics(activity).innerW / Theme.unit(activity)
        return ((minOf(width.toInt(), SettingsPage.WIDTH) - (columns - 1) * 8) / columns - 56).coerceIn(48, 210)
    }

    @JvmStatic fun notice(activity: Activity, page: LinearLayout, message: String): TextView =
        Theme.label(activity, message, 15f, Theme.AMBER_400, maxLines = 0).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            if (message.isEmpty()) visibility = View.GONE
            page.addView(this, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

    @JvmStatic fun stem(activity: Activity, page: LinearLayout, text: CharSequence, local: Boolean) {
        val label = Theme.label(activity, sp = if (local) 46f else 21f, bold = true, maxLines = 0)
        // 图片单独展示，去掉占位符并保留题干文字样式。
        val content = SpannableStringBuilder(text)
        for (image in content.getSpans(0, content.length, ImageSpan::class.java)) {
            content.replace(content.getSpanStart(image), content.getSpanEnd(image), " ")
        }
        label.text = content.trim()
        if (label.text.isEmpty()) return
        label.gravity = if (local) Gravity.CENTER else Gravity.START
        val gap = dp(activity, if (local) 28 else 10)
        label.setPadding(0, gap, 0, gap)
        page.addView(label, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun styleOption(view: View) {
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        view.background = Theme.focusBox(view.context, Theme.INK_900, Theme.INK_850, radiusDp = 14)
        Theme.focusScale(view, 1.025f)
    }

    @JvmStatic fun localOption(activity: Activity, row: LinearLayout, value: Int, click: View.OnClickListener) {
        val label = Theme.label(activity, value.toString(), 27f, bold = true)
        label.gravity = Gravity.CENTER
        styleOption(label)
        label.setOnClickListener(click)
        row.addView(label, LinearLayout.LayoutParams(0, dp(activity, 88), 1f).apply {
            if (row.childCount > 0) leftMargin = dp(activity, 12)
        })
    }

    @JvmStatic fun choice(activity: Activity): CheckBox = CheckBox(activity).apply {
        id = View.generateViewId()
        Theme.applyTypeface(this)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Theme.textPx(activity, 17f))
        setTextColor(Theme.PAPER_100)
        buttonTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(Theme.BAMBOO_400, Theme.PAPER_52),
        )
        gravity = Gravity.CENTER
        minHeight = dp(activity, 66)
        val pad = dp(activity, 9)
        setPadding(pad, pad, pad, pad)
        compoundDrawablePadding = pad
        styleOption(this)
    }

    @JvmStatic fun row(activity: Activity, page: LinearLayout): LinearLayout =
        LinearLayout(activity).apply {
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
            page.addView(this, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(activity, 15)
            })
        }

    @JvmStatic fun action(activity: Activity, row: LinearLayout, title: String, primary: Boolean, click: View.OnClickListener) =
        Theme.pillButton(activity, title, primary = primary, icon = if (primary) null else TvIcon.REFRESH, sp = 15f).apply {
            id = View.generateViewId()
            setOnClickListener(click)
            row.addView(this, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                if (row.childCount > 0) leftMargin = dp(activity, 14)
            })
        }

    @JvmStatic fun loading(activity: Activity, message: String) {
        activity.setContentView(Theme.loadingBox(activity, message))
    }

    @JvmStatic fun error(activity: Activity, message: String?, retry: Runnable) {
        activity.setContentView(Theme.emptyOrErrorBox(activity, message ?: "暂时无法答题", "重新加载", true) { retry.run() })
    }

    @JvmStatic fun stemImage(activity: Activity, page: LinearLayout) = ImageView(activity).apply {
        contentDescription = "题干图片，按确定键放大"
        scaleType = ImageView.ScaleType.FIT_CENTER
        styleOption(this)
        page.addView(this, LinearLayout.LayoutParams(MATCH_PARENT, dp(activity, 116)).apply {
            bottomMargin = dp(activity, 6)
        })
    }

    @JvmStatic fun enablePreview(activity: Activity, choice: CheckBox, bitmap: Bitmap, description: String) {
        choice.setOnLongClickListener {
            preview(activity, bitmap, description, choice)
            true
        }
        choice.setOnKeyListener { view, key, event ->
            if (key != KeyEvent.KEYCODE_DPAD_CENTER && key != KeyEvent.KEYCODE_ENTER &&
                key != KeyEvent.KEYCODE_NUMPAD_ENTER) return@setOnKeyListener false
            // 部分遥控器直接上报长按标志，早于系统长按计时器。
            if (event.action != KeyEvent.ACTION_DOWN || !event.isLongPress || !view.isPressed) {
                return@setOnKeyListener false
            }
            view.cancelLongPress()
            view.isPressed = false
            view.performLongClick()
        }
    }

    @JvmStatic fun preview(activity: Activity, bitmap: Bitmap, description: String, source: View) {
        val dialog = Dialog(activity, android.R.style.Theme_Material_NoActionBar_Fullscreen)
        val root = FrameLayout(activity).apply { setBackgroundColor(Theme.INK_950) }
        val margins = Theme.metrics(activity)
        root.setPadding(margins.pageH, margins.safeV, margins.pageH, margins.safeV)
        val image = ImageView(activity).apply {
            setImageBitmap(bitmap)
            contentDescription = description
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        root.addView(image, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { bottomMargin = dp(activity, 54) })
        val back = Theme.pillButton(activity, "返回答题", icon = TvIcon.BACK)
        back.setOnClickListener { dialog.dismiss() }
        root.addView(back, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        dialog.setContentView(root)
        dialog.setOnDismissListener { if (source.isAttachedToWindow) source.requestFocus() }
        dialog.show()
        back.requestFocus()
    }
}
