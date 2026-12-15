package app.panda.tv.kids;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.view.View;
import android.widget.TextView;

import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.ByteArrayDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;

import java.io.IOException;
import java.util.Locale;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Response;

/** 每次显示记忆页创建一个实例，进入答题时释放语音和本题音频。 */
final class RecitationSpeech {
    private static final int MAX_AUDIO = 12 * 1024 * 1024;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Activity activity;
    private final KidsApi api;
    private final String task, issue, text;
    private final Locale language;
    private final TextView feedback;
    private TextToSpeech engine;
    private boolean ready, closed, active, useServer;
    private int sequence;
    private Call download;
    private ExoPlayer player;
    private final Runnable timeout = this::serverSpeech;

    RecitationSpeech(Activity activity, KidsApi api, String task, String issue, String text,
                     boolean english, TextView feedback) {
        this.activity = activity;
        this.api = api;
        this.task = task;
        this.issue = issue;
        this.text = text;
        this.language = english ? Locale.US : Locale.SIMPLIFIED_CHINESE;
        this.feedback = feedback;
    }

    void speak() {
        if (closed || download != null) return;
        stop();
        active = true;
        feedback.setVisibility(View.GONE);
        if (useServer) {
            serverSpeech();
            return;
        }
        main.postDelayed(timeout, 5000);
        if (engine == null) {
            // 无语音服务时，初始化回调可能在构造函数返回前触发。
            engine = new TextToSpeech(activity.getApplicationContext(), result ->
                    main.post(() -> initialized(result)));
        } else if (ready) {
            read();
        }
    }

    private void initialized(int result) {
        if (closed || useServer) return;
        if (result != TextToSpeech.SUCCESS) {
            useServer = true;
            if (active) serverSpeech();
            return;
        }
        ready = true;
        engine.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) {
                main.post(() -> {
                    if (String.valueOf(sequence).equals(id)) main.removeCallbacks(timeout);
                });
            }
            @Override public void onDone(String id) {}
            @Override public void onError(String id) {
                main.post(() -> {
                    if (!useServer && String.valueOf(sequence).equals(id)) serverSpeech();
                });
            }
        });
        if (active) read();
    }

    private void read() {
        if (engine.setLanguage(language) < 0 ||
                engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, String.valueOf(sequence)) != TextToSpeech.SUCCESS) {
            serverSpeech();
        }
    }

    private void serverSpeech() {
        if (!active || closed || activity.isFinishing() || activity.isDestroyed()) return;
        main.removeCallbacks(timeout);
        useServer = true;
        if (engine != null) {
            if (ready) engine.stop();
            engine.shutdown();
            engine = null;
            ready = false;
        }
        if (player != null) {
            player.seekTo(0);
            player.play();
            return;
        }
        notice("正在加载朗读音频…");
        download = api.speech(task, issue);
        download.enqueue(new Callback() {
            @Override public void onFailure(Call call, IOException error) {
                main.post(() -> {
                    if (call == download) failed();
                });
            }

            @Override public void onResponse(Call call, Response response) {
                try (Response result = response) {
                    if (!result.isSuccessful() || !result.header("Content-Type", "").startsWith("audio/mpeg"))
                        throw new IOException("题库未返回朗读音频");
                    byte[] audio = result.peekBody(MAX_AUDIO + 1L).bytes();
                    if (audio.length == 0 || audio.length > MAX_AUDIO) throw new IOException("音频大小无效");
                    main.post(() -> {
                        if (call != download) return;
                        download = null;
                        play(audio);
                    });
                } catch (IOException error) {
                    onFailure(call, error);
                }
            }
        });
    }

    private void play(byte[] audio) {
        player = new ExoPlayer.Builder(activity).build();
        player.addListener(new Player.Listener() {
            @Override public void onPlayerError(PlaybackException error) { failed(); }
            @Override public void onIsPlayingChanged(boolean playing) {
                if (playing) feedback.setVisibility(View.GONE);
            }
        });
        player.setMediaSource(new ProgressiveMediaSource.Factory(() -> new ByteArrayDataSource(audio))
                .createMediaSource(MediaItem.fromUri("memory:///recitation.mp3")));
        player.prepare();
        player.play();
    }

    private void failed() {
        download = null;
        if (player != null) player.release();
        player = null;
        if (active) notice("朗读音频不可用，请按重读重试或直接答题");
    }

    private void notice(String message) {
        feedback.setText(message);
        feedback.setVisibility(View.VISIBLE);
    }

    void stop() {
        active = false;
        sequence++;
        main.removeCallbacks(timeout);
        if (ready) engine.stop();
        if (download != null) download.cancel();
        download = null;
        if (player != null) player.pause();
        feedback.setVisibility(View.GONE);
    }

    void close() {
        closed = true;
        stop();
        if (engine != null) engine.shutdown();
        if (player != null) player.release();
        player = null;
        engine = null;
        ready = false;
    }
}
