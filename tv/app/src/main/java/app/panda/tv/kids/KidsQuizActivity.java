package app.panda.tv.kids;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.Html;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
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

    @Override protected void onDestroy() {
        generation++;
        worker.shutdownNow();
        super.onDestroy();
    }

    private void passed() {
        setResult(RESULT_OK);
        finish();
    }

    private void demo() {
        java.util.Random random = new java.util.Random();
        int a = 1 + random.nextInt(9), b = 1 + random.nextInt(9);
        LinearLayout page = KidsUi.page(this, "答对后继续观看");
        KidsUi.text(this, page, a + " + " + b + " = ?", 34);
        List<Integer> options = java.util.Arrays.asList(a+b, a+b-1, a+b+1);
        java.util.Collections.shuffle(options);
        for (int value : options) {
            KidsUi.button(this, page, Integer.toString(value), view -> {
                if (value == a+b) passed();
                else {
                    android.widget.Toast.makeText(this, "再试一道题", android.widget.Toast.LENGTH_SHORT).show();
                    demo();
                }
            });
        }
        page.getChildAt(2).requestFocus();
        KidsUi.text(this, page, "本地体验题 · 可在设置中配对题库", 16);
    }

    private void refresh() {
        if (api == null) { demo(); return; }
        request(null);
    }

    private void error(String message) {
        generation++;
        LinearLayout page = KidsUi.page(this, "暂时无法答题");
        KidsUi.text(this, page, message, 18);
        KidsUi.button(this, page, "重试", view -> refresh()).requestFocus();
    }

    private void request(JSONArray selected) {
        if (busy) return;
        busy = true;
        int current = ++generation;
        KidsUi.page(this, selected == null ? "正在获取题目…" : "正在提交答案…");
        worker.execute(() -> {
            try {
                JSONObject next;
                if (selected == null) {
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
                        if (selected != null && task.optJSONObject("issue") != null) status.setText("答案不对，请再试一次");
                    } catch (org.json.JSONException | IllegalArgumentException e) {
                        error("题目数据有误，请检查题库");
                    }
                });
            } catch (java.io.IOException | org.json.JSONException e) {
                runOnUiThread(() -> {
                    if (current != generation || isFinishing()) return;
                    busy = false;
                    error(e.getMessage());
                });
            }
        });
    }

    private void answer() {
        if (!imagesReady) { status.setText("请等待图片加载完成，加载失败时请重新加载"); return; }
        JSONArray selected = new JSONArray();
        for (CheckBox choice : choices) if (choice.isChecked()) selected.put(choice.getTag());
        if (selected.length() == 0) { status.setText("请先选择答案"); return; }
        request(selected);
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
        LinearLayout page = KidsUi.page(this, question == null ? "完成答题后继续观看" : title);
        page.setPadding(KidsUi.dp(this, 32), KidsUi.dp(this, 16), KidsUi.dp(this, 32), KidsUi.dp(this, 16));
        status = KidsUi.text(this, page, "", 18);
        if (question == null) {
            status.setText(task.optString("message", "暂无可用题目，请在网页后台选择或补充题库"));
        } else {
            String stem = question.optString("stem");
            List<String> stemImages = new ArrayList<>();
            KidsUi.text(this, page, Html.fromHtml(stem, source -> { stemImages.add(source); return null; }, null), 22);
            for (String source : stemImages) addImage(page, source, "题干图片", current);
            JSONArray options = question.getJSONArray("options");
            int availableWidth = Math.round(getResources().getDisplayMetrics().widthPixels / getResources().getDisplayMetrics().density) - 64;
            int columns = Math.max(1, Math.min(options.length(), Math.min(4, availableWidth / 160)));
            int imageWidth = Math.max(48, (availableWidth - (columns - 1) * 8) / columns - 48);
            GridLayout grid = new GridLayout(this);
            grid.setColumnCount(columns);
            page.addView(grid, new LinearLayout.LayoutParams(-1, -2));
            for (int index = 0; index < options.length(); index++) {
                JSONObject option = options.getJSONObject(index);
                String type = option.optString("type");
                CheckBox choice = new CheckBox(this);
                choice.setId(View.generateViewId());
                choice.setTextSize(22);
                choice.setMinHeight(KidsUi.dp(this, 56));
                choice.setGravity(Gravity.CENTER);
                choice.setPadding(KidsUi.dp(this, 8), KidsUi.dp(this, 8), KidsUi.dp(this, 8), KidsUi.dp(this, 8));
                choice.setCompoundDrawablePadding(KidsUi.dp(this, 8));
                choice.setBackgroundResource(android.R.drawable.list_selector_background);
                choice.setTag(option.getString("id"));
                choice.setText("text".equals(type) ? option.optString("value") : option.optString("label"));
                choice.setOnCheckedChangeListener((button, checked) -> {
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
                                (float) KidsUi.dp(this, 120) / bitmap.getHeight());
                        drawable.setBounds(0, 0, Math.max(1, Math.round(bitmap.getWidth() * scale)),
                                Math.max(1, Math.round(bitmap.getHeight() * scale)));
                        choice.setCompoundDrawables(null, drawable, null, null);
                        choice.setOnLongClickListener(view -> { enlargeImage(bitmap, description, choice); return true; });
                    });
                }
                if ("color".equals(type)) {
                    GradientDrawable swatch = new GradientDrawable();
                    swatch.setColor(Color.parseColor(option.getString("value")));
                    swatch.setBounds(0, 0, KidsUi.dp(this, imageWidth), KidsUi.dp(this, 64));
                    choice.setCompoundDrawables(null, swatch, null, null);
                }
            }
            LinearLayout actions = new LinearLayout(this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            page.addView(actions, new LinearLayout.LayoutParams(-1, -2));
            Button submit = KidsUi.button(this, actions, "提交答案", view -> answer());
            submit.setId(View.generateViewId());
            KidsUi.button(this, actions, "重新加载", view -> refresh());
            for (int index = 0; index < actions.getChildCount(); index++) {
                LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(0, -2, 1);
                layout.setMargins(index == 0 ? 0 : KidsUi.dp(this, 8), KidsUi.dp(this, 8), 0, 0);
                actions.getChildAt(index).setLayoutParams(layout);
            }
            for (int index = 0; index < choices.size(); index++) {
                CheckBox choice = choices.get(index);
                choice.setNextFocusLeftId(choices.get(Math.max(0, index - 1)).getId());
                choice.setNextFocusRightId(choices.get(Math.min(choices.size() - 1, index + 1)).getId());
                if (index >= columns) choice.setNextFocusUpId(choices.get(index - columns).getId());
                choice.setNextFocusDownId(index + columns < choices.size() ? choices.get(index + columns).getId() : submit.getId());
            }
            if (!choices.isEmpty()) choices.get(0).requestFocus();
            return;
        }
        KidsUi.button(this, page, "重新加载", view -> refresh());
    }

    private void addImage(LinearLayout page, String source, String description, int current) {
        ImageView image = new ImageView(this);
        image.setContentDescription(description.isEmpty() ? "题目图片" : description);
        image.setAdjustViewBounds(true);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setMaxHeight(KidsUi.dp(this, 160));
        image.setMinimumHeight(KidsUi.dp(this, 100));
        page.addView(image, new LinearLayout.LayoutParams(-1, -2));
        loadImage(source, current, bitmap -> {
            image.setImageBitmap(bitmap);
            image.setFocusable(true);
            image.setBackgroundResource(android.R.drawable.list_selector_background);
            image.setOnClickListener(view -> enlargeImage(bitmap, description, image));
        });
    }

    private void enlargeImage(Bitmap bitmap, String description, View focus) {
        View questionPage = ((ViewGroup) findViewById(android.R.id.content)).getChildAt(0);
        LinearLayout enlarged = KidsUi.page(this, "题目图片");
        ImageView large = new ImageView(this);
        large.setImageBitmap(bitmap);
        large.setContentDescription(description);
        large.setAdjustViewBounds(true);
        enlarged.addView(large, new LinearLayout.LayoutParams(-1, -2));
        KidsUi.button(this, enlarged, "返回答题", button -> { setContentView(questionPage); focus.requestFocus(); }).requestFocus();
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
                    status.setText("图片加载失败，请重新加载后答题");
                });
            }
        });
    }
}
