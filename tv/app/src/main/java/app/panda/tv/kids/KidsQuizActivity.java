package app.panda.tv.kids;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import androidx.core.text.HtmlCompat;
import android.view.View;
import android.widget.CheckBox;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class KidsQuizActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final List<CheckBox> choices = new ArrayList<>();
    private TextView status;
    private JSONObject task;
    private boolean busy, imagesReady;
    private boolean imageFailed;
    private int generation, pendingImages;
    private final RecitationPage recitation = new RecitationPage(this);

    private KidsApi api;
    private String event;
    private interface ImageDisplay { void accept(Bitmap bitmap); }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        android.content.SharedPreferences prefs = getSharedPreferences("kids", MODE_PRIVATE);
        event = prefs.getString("eventId", "");
        if (event.isEmpty()) { finish(); return; }
        String token = prefs.getString("token", "");
        if (!token.isEmpty()) api = new KidsApi(prefs.getString("baseUrl", ""), token);
        refresh();
    }

    @Override protected void onStop() {
        recitation.stopSpeech();
        super.onStop();
    }

    @Override protected void onDestroy() {
        recitation.cancel();
        generation++;
        worker.shutdownNow();
        super.onDestroy();
    }

    private void passed() {
        setResult(RESULT_OK);
        finish();
    }

    private void demo(boolean retry) {
        java.util.Random random = new java.util.Random();
        int a = 1 + random.nextInt(9), b = 1 + random.nextInt(9);
        LinearLayout page = KidsUi.question(this, "答对后继续观看");
        KidsUi.notice(this, page, retry ? "再试一道题" : "");
        KidsUi.stem(this, page, a + " + " + b + " = ?", true);
        LinearLayout row = KidsUi.row(this, page);
        List<Integer> options = java.util.Arrays.asList(a+b, a+b-1, a+b+1);
        java.util.Collections.shuffle(options);
        for (int value : options) {
            KidsUi.localOption(this, row, value, view -> {
                if (value == a+b) passed();
                else demo(true);
            });
        }
        row.getChildAt(0).requestFocus();
    }

    private void refresh() {
        if (api == null) { demo(false); return; }
        request(null, false);
    }

    private void error(String message) {
        generation++;
        KidsUi.error(this, message, this::refresh);
    }

    private void request(JSONArray selected, boolean beginRecall) {
        if (busy) return;
        busy = true;
        recitation.cancel();
        int current = ++generation;
        KidsUi.loading(this, selected == null ? "正在获取题目…" : "正在提交答案…");
        worker.execute(() -> {
            try {
                JSONObject next;
                if (beginRecall) {
                    JSONObject body = new JSONObject().put("issue_id", task.getJSONObject("issue").getString("id"));
                    next = api.request("POST", "device/tasks/" + task.getString("id") + "/recall", body);
                } else if (selected == null) {
                    next = api.request("POST", "device/tasks",
                            new JSONObject().put("event_id", event).put("reselect_on_wrong", true));
                    if ("pending".equals(next.optString("status")) && next.optJSONObject("issue") == null)
                        next = api.request("GET", "device/tasks/" + next.getString("id"), null);
                } else {
                    JSONObject body = new JSONObject().put("issue_id", task.getJSONObject("issue").getString("id"))
                            .put("request_id", UUID.randomUUID().toString()).put("selected_ids", selected);
                    next = api.request("POST", "device/tasks/" + task.getString("id") + "/answers", body).getJSONObject("task");
                }
                JSONObject result = next;
                runOnUiThread(() -> {
                    if (current != generation || isFinishing()) return;
                    busy = false;
                    task = result;
                    if ("passed".equals(task.optString("status")) || "overridden".equals(task.optString("status"))) {
                        passed();
                        return;
                    }
                    try {
                        showQuestion();
                        if (selected != null && task.optJSONObject("issue") != null) showNotice("未答对，请再试一次");
                    } catch (org.json.JSONException | IllegalArgumentException e) {
                        error("题目数据有误，请检查题库");
                    }
                });
            } catch (java.io.IOException | org.json.JSONException e) {
                runOnUiThread(() -> {
                    if (current != generation || isFinishing()) return;
                    busy = false;
                    error(e instanceof java.io.IOException ? KidsApi.userMessage((java.io.IOException) e)
                            : "题目数据有误，请检查题库");
                });
            }
        });
    }

    private void showNotice(String text) {
        status.setText(text);
        status.setVisibility(View.VISIBLE);
    }

    private void answer() {
        if (!imagesReady) { showNotice("请等待图片加载完成，加载失败时请重新加载"); return; }
        JSONArray selected = new JSONArray();
        for (CheckBox choice : choices) if (choice.isChecked()) selected.put(choice.getTag());
        if (selected.length() == 0) { showNotice("请先选择答案"); return; }
        request(selected, false);
    }

    private void showQuestion() throws org.json.JSONException {
        generation++;
        int current = generation;
        choices.clear();
        imagesReady = true;
        imageFailed = false;
        pendingImages = 0;
        JSONObject issue = task.optJSONObject("issue");
        JSONObject question = issue == null ? null : issue.getJSONObject("question");
        boolean multiple = question != null && "multiple".equals(question.optString("kind"));
        String title = multiple ? "多选题，请选出所有正确选项" : "单选题，请选择一个选项";
        if (question == null) {
            error(task.optString("message", "暂无可用题目，请在网页后台选择或补充题库"));
            return;
        }
        String kind = question.getString("kind");
        if ("english".equals(kind) || "poem".equals(kind)) {
            status = recitation.show(api, task.getString("id"), issue,
                    () -> request(null, true), ids -> request(ids, false));
            return;
        }
        LinearLayout page = KidsUi.question(this, title);
        status = KidsUi.notice(this, page, "");
        String stem = question.optString("stem");
        List<String> stemImages = new ArrayList<>();
        KidsUi.stem(this, page, HtmlCompat.fromHtml(stem, HtmlCompat.FROM_HTML_MODE_COMPACT,
                source -> { stemImages.add(source); return null; }, null), false);
        for (String source : stemImages) addImage(page, source, current);
        JSONArray options = question.getJSONArray("options");
        int columns = Math.max(1, Math.min(options.length(), 4));
        int imageWidth = KidsUi.imageWidth(this, columns);
        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(columns);
        grid.setClipChildren(false);
        page.addView(grid, new LinearLayout.LayoutParams(-1, -2));
        for (int index = 0; index < options.length(); index++) {
            JSONObject option = options.getJSONObject(index);
            String type = option.optString("type");
            CheckBox choice = KidsUi.choice(this);
            choice.setTag(option.getString("id"));
            choice.setText("text".equals(type) ? option.optString("value") : option.optString("label"));
            choice.setOnCheckedChangeListener((button, checked) -> {
                choice.setSelected(checked);
                if (checked && !multiple) for (CheckBox other : choices) if (other != choice) other.setChecked(false);
            });
            choices.add(choice);
            GridLayout.LayoutParams layout = new GridLayout.LayoutParams(
                    GridLayout.spec(index / columns, GridLayout.FILL), GridLayout.spec(index % columns, 1f));
            layout.width = 0;
            layout.height = -2;
            layout.setMargins(0, 0, index % columns == columns - 1 ? 0 : KidsUi.dp(this, 8), KidsUi.dp(this, 8));
            grid.addView(choice, layout);
            if ("image".equals(type)) {
                String description = option.optString("label");
                choice.setContentDescription(description + "，长按查看图片");
                loadImage(option.getString("value"), current, bitmap -> {
                    BitmapDrawable drawable = new BitmapDrawable(getResources(), bitmap);
                    float scale = Math.min((float) KidsUi.dp(this, imageWidth) / bitmap.getWidth(),
                            (float) KidsUi.dp(this, 95) / bitmap.getHeight());
                    drawable.setBounds(0, 0, Math.max(1, Math.round(bitmap.getWidth() * scale)),
                            Math.max(1, Math.round(bitmap.getHeight() * scale)));
                    choice.setCompoundDrawables(null, drawable, null, null);
                    KidsUi.enablePreview(this, choice, bitmap, description);
                });
            }
            if ("color".equals(type)) {
                GradientDrawable swatch = new GradientDrawable();
                swatch.setColor(Color.parseColor(option.getString("value")));
                swatch.setCornerRadius(KidsUi.dp(this, 8));
                swatch.setStroke(KidsUi.dp(this, 1), app.panda.tv.ui.Theme.LINE_2);
                swatch.setBounds(0, 0, KidsUi.dp(this, imageWidth), KidsUi.dp(this, 64));
                choice.setCompoundDrawables(null, swatch, null, null);
            }
        }
        LinearLayout actions = KidsUi.row(this, page);
        View submit = KidsUi.action(this, actions, "提交答案", true, view -> answer());
        KidsUi.action(this, actions, "重新加载", false, view -> refresh());
        for (int index = 0; index < choices.size(); index++) {
            CheckBox choice = choices.get(index);
            choice.setNextFocusLeftId(choices.get(index % columns == 0 ? index : index - 1).getId());
            choice.setNextFocusRightId(choices.get((index + 1) % columns == 0 ? index : Math.min(choices.size() - 1, index + 1)).getId());
            if (index >= columns) choice.setNextFocusUpId(choices.get(index - columns).getId());
            choice.setNextFocusDownId(index + columns < choices.size() ? choices.get(index + columns).getId() : submit.getId());
        }
        if (!choices.isEmpty()) choices.get(0).requestFocus();
    }

    private void addImage(LinearLayout page, String source, int current) {
        ImageView image = KidsUi.stemImage(this, page);
        loadImage(source, current, bitmap -> {
            image.setImageBitmap(bitmap);
            image.setOnClickListener(view -> KidsUi.preview(this, bitmap, "题干图片", image));
        });
    }

    private void loadImage(String source, int current, ImageDisplay display) {
        imagesReady = false;
        pendingImages++;
        worker.execute(() -> {
            try {
                byte[] bytes = api.image(source);
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || (long) bounds.outWidth * bounds.outHeight > 40000000) throw new IllegalArgumentException("题目图片尺寸无效");
                BitmapFactory.Options options = new BitmapFactory.Options();
                while (bounds.outWidth / Math.max(1, options.inSampleSize) > 1920 || bounds.outHeight / Math.max(1, options.inSampleSize) > 1080) options.inSampleSize = Math.max(1, options.inSampleSize) * 2;
                Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
                if (bitmap == null) throw new IllegalArgumentException("题目图片无法读取");
                runOnUiThread(() -> {
                    if (generation != current || isDestroyed()) return;
                    pendingImages--;
                    display.accept(bitmap);
                    imagesReady = pendingImages == 0 && !imageFailed;
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (generation != current || isDestroyed()) return;
                    pendingImages--;
                    imageFailed = true;
                    imagesReady = false;
                    showNotice("图片加载失败，请重新加载后答题");
                });
            }
        });
    }
}
