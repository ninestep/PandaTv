package app.panda.tv.kids;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.view.View;
import android.widget.TextView;

import java.util.Locale;

final class RecitationSpeech {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Activity activity;
    private TextToSpeech engine;
    private boolean ready, closed;
    private int sequence;
    private String text;
    private Locale language;
    private TextView feedback;

    RecitationSpeech(Activity activity) {
        this.activity = activity;
    }

    void speak(String text, boolean english, TextView feedback) {
        if (closed) return;
        stop();
        this.text = text;
        this.language = english ? Locale.US : Locale.SIMPLIFIED_CHINESE;
        this.feedback = feedback;
        feedback.setVisibility(View.GONE);
        if (engine == null) {
            // 某些电视没有语音服务，初始化失败回调可能在构造函数返回前触发。
            engine = new TextToSpeech(activity.getApplicationContext(), result ->
                    main.post(() -> initialized(result)));
        } else if (ready) {
            read();
        }
    }

    private void initialized(int result) {
        if (closed) return;
        if (result != TextToSpeech.SUCCESS) {
            engine.shutdown();
            engine = null;
            notice("电视语音服务不可用，可以直接答题");
            return;
        }
        ready = true;
        engine.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) {}
            @Override public void onDone(String id) {}
            @Override public void onError(String id) {
                main.post(() -> {
                    if (String.valueOf(sequence).equals(id)) notice("朗读失败，请重读或直接答题");
                });
            }
        });
        if (text != null) read();
    }

    private void read() {
        if (engine.setLanguage(language) < 0) {
            notice("电视缺少" + (Locale.US.equals(language) ? "英文" : "中文") + "语音包，可以直接答题");
        } else if (engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, String.valueOf(sequence)) != TextToSpeech.SUCCESS) {
            notice("朗读失败，请重读或直接答题");
        }
    }

    private void notice(String message) {
        if (feedback == null || activity.isFinishing() || activity.isDestroyed()) return;
        feedback.setText(message);
        feedback.setVisibility(View.VISIBLE);
    }

    void stop() {
        sequence++;
        text = null;
        feedback = null;
        if (ready) engine.stop();
    }

    void close() {
        stop();
        closed = true;
        if (engine != null) engine.shutdown();
        ready = false;
        engine = null;
    }
}
