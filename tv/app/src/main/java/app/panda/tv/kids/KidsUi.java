package app.panda.tv.kids;

import android.app.Activity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

final class KidsUi {
    private KidsUi() {}

    static int dp(Activity activity, int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    static LinearLayout page(Activity activity, String title) {
        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(activity, 32);
        column.setPadding(padding, padding, padding, padding);
        scroll.addView(column);
        activity.setContentView(scroll);
        text(activity, column, title, 26);
        return column;
    }

    static TextView text(Activity activity, LinearLayout parent, CharSequence text, int size) {
        TextView view = new TextView(activity);
        view.setText(text);
        view.setTextSize(size);
        view.setPadding(0, dp(activity, 8), 0, dp(activity, 8));
        parent.addView(view, new LinearLayout.LayoutParams(-1, -2));
        return view;
    }


    static Button button(Activity activity, LinearLayout parent, String title, View.OnClickListener action) {
        Button button = new Button(activity);
        button.setText(title);
        button.setTextSize(18);
        button.setAllCaps(false);
        button.setMinHeight(dp(activity, 52));
        button.setOnClickListener(action);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(activity, 8);
        parent.addView(button, params);
        return button;
    }
}
