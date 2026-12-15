package app.panda.tv.kids

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import app.panda.tv.PandaTvApp
import app.panda.tv.tvbox.QrCodeRenderer
import app.panda.tv.ui.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class KidsSettingsActivity : Activity() {
    private val scope = MainScope()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val manager = (application as PandaTvApp).tvBox
        val page = KidsUi.page(this, "儿童答题") { finish() }
        val qr = ImageView(this).apply { contentDescription = "儿童管理二维码" }
        val size = Theme.dp(this, 190)
        page.addView(qr, LinearLayout.LayoutParams(size, size).apply { gravity = Gravity.CENTER_HORIZONTAL })
        val message = Theme.label(this, sp = 15f, color = Theme.PAPER_70, maxLines = 3).apply {
            gravity = Gravity.CENTER
        }
        page.addView(message)
        val retry = Theme.pillButton(this, "重试连接").apply {
            setOnClickListener { scope.launch(Dispatchers.IO) { manager.startPhoneManagement() } }
        }
        page.addView(retry, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL })
        scope.launch {
            manager.phoneManagementAccess.collectLatest { access ->
                val bitmap = access?.let {
                    withContext(Dispatchers.Default) { QrCodeRenderer.render(it.pairingUrl + "&kids=1", 540) }
                }
                qr.setImageBitmap(bitmap)
                retry.visibility = if (bitmap == null) android.view.View.VISIBLE else android.view.View.GONE
                message.text = if (bitmap == null) "请检查电视的局域网连接后重试"
                    else "请家长用同一网络下的手机扫码，进入儿童管理。\n已配对的手机也可打开 ${access.address} 选择“儿童管理”。"
            }
        }
        if (manager.phoneManagementAccess.value == null) scope.launch(Dispatchers.IO) { manager.startPhoneManagement() }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
