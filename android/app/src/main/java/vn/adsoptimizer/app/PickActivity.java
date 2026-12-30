package vn.adsoptimizer.app;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Màn hình chọn dự án khi thêm widget. */
public class PickActivity extends Activity {
  private int id;

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    setResult(RESULT_CANCELED);
    id = getIntent().getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID);
    if (id == AppWidgetManager.INVALID_APPWIDGET_ID) { finish(); return; }
    if (Build.VERSION.SDK_INT >= 33 && b == null) requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
  }
  @Override protected void onResume() { super.onResume(); if (!isFinishing()) show(); }

  private void show() {
    int pad = Math.round(20 * getResources().getDisplayMetrics().density);
    boolean ready = Ads.cfg(this).optString("t").length() >= 20;
    LinearLayout l = new LinearLayout(this);
    l.setOrientation(LinearLayout.VERTICAL);
    l.setPadding(pad, pad, pad, pad);
    l.addView(text(ready ? "Widget hiện dự án nào?" : "Mở app một lần trước đã", 20, R.color.ink, pad / 3));
    l.addView(text(ready ? "Chọn màu nền, rồi chọn dự án hiện đầu tiên. Sau này chạm tên dự án trên widget để chuyển." : "Widget dùng token Meta đã lưu trong Ads Optimizer. Mở app, đợi hiện số, rồi quay lại đây.", 14, R.color.soft, pad));
    if (!ready) l.addView(button("Mở Ads Optimizer", () -> startActivity(new Intent(this, MainActivity.class))));
    else {
      boolean dark = AdsWidget.dark(this, id);
      LinearLayout s = new LinearLayout(this);
      s.setPadding(0, 0, 0, pad);
      for (boolean d : new boolean[]{false, true}) {
        Button b = button((d == dark ? "✓ " : "") + (d ? "Nền tối" : "Kính sáng"), () -> { Ads.prefs(this).edit().putString("s_" + id, d ? "dark" : "glass").apply(); show(); });
        s.addView(b, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
      }
      l.addView(s);
      for (String p : Ads.list(Ads.cfg(this))) l.addView(button(Ads.name(p), () -> choose(p)));
    }
    ScrollView sv = new ScrollView(this);
    sv.setFitsSystemWindows(true);
    sv.addView(l);
    setContentView(sv);
  }
  private TextView text(String s, int size, int color, int below) {
    TextView t = new TextView(this);
    t.setText(s);
    t.setTextSize(size);
    t.setTextColor(getColor(color));
    t.setPadding(0, 0, 0, below);
    return t;
  }
  private Button button(String s, Runnable r) {
    Button b = new Button(this);
    b.setText(s);
    b.setAllCaps(false);
    b.setTextSize(16);
    b.setOnClickListener(v -> r.run());
    return b;
  }
  private void choose(String p) {
    Ads.prefs(this).edit().putString("w_" + id, p).apply();
    AdsWidget.draw(this, AppWidgetManager.getInstance(this), id, false);
    SyncJob.schedule(this);
    SyncJob.once(this, 0);
    setResult(RESULT_OK, new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id));
    finish();
  }
}
