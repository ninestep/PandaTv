package app.panda.tv.ui

import android.app.Activity
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.Player
import app.panda.tv.kids.KidsQuizActivity
import java.util.UUID

/** 点播和直播共用设备累计值，只在实际播放时计时。 */
internal class WatchGate(private val activity: Activity) : Player.Listener {
    companion object { const val REQUEST = 7412 }

    private val prefs = activity.getSharedPreferences("kids", Activity.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private val clock = WatchClock()
    private var current: Player? = null
    private val timeout = object : Runnable {
        override fun run() {
            val player = current ?: return
            stop()
            if (remaining() > 0) {
                if (player.isPlaying) start(player)
                return
            }
            player.pause()
            requireQuiz()
        }
    }

    private fun remaining() = prefs.getInt("intervalSeconds", 60) * 1000L - prefs.getLong("watchedMs", 0L)

    fun requireQuiz(): Boolean {
        if (!prefs.contains("eventId")) {
            if (remaining() > 0) return false
            prefs.edit().putString("eventId", UUID.randomUUID().toString()).apply()
        }
        activity.startActivityForResult(Intent(activity, KidsQuizActivity::class.java), REQUEST)
        return true
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (!events.contains(Player.EVENT_IS_PLAYING_CHANGED)) return
        if (player.isPlaying) start(player) else stop()
    }

    private fun start(player: Player) {
        if (current != null) return
        current = player
        clock.start(SystemClock.elapsedRealtime())
        handler.postDelayed(timeout, remaining().coerceIn(0L, 5_000L))
    }

    fun stop() {
        handler.removeCallbacks(timeout)
        current = null
        val elapsed = clock.stop(SystemClock.elapsedRealtime()) ?: return
        val watched = prefs.getLong("watchedMs", 0L) + elapsed
        prefs.edit().putLong("watchedMs", watched).apply()
    }
}

internal class WatchClock {
    private var startedAt: Long? = null

    fun start(now: Long) {
        if (startedAt == null) startedAt = now
    }

    fun stop(now: Long): Long? {
        val start = startedAt ?: return null
        startedAt = null
        return now - start
    }
}
