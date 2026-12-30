package vn.adsoptimizer.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.SizeF;
import android.view.View;
import android.widget.RemoteViews;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

public class AdsWidget extends AppWidgetProvider {
  private static final String REFRESH = "vn.adsoptimizer.app.REFRESH";
  static final int[][] SIZES = {{110, 90}, {110, 155}, {250, 90}, {250, 155}, {250, 230}, {250, 292}};
  private static final String[] TILE = {"Cần tắt", "Giảm", "Tăng", "Xem lại"}, TILE_S = {"Tắt", "Giảm", "Tăng", "Xem"}, TILE_KEY = {"kill", "cut", "scale", "watch"};
  private static final int[] TILE_BG = {R.drawable.t_kill, R.drawable.t_cut, R.drawable.t_scale, R.drawable.t_watch}, TILE_INK = {R.color.bad, R.color.warn, R.color.good, R.color.view};

  @Override public void onDisabled(Context c) { SyncJob.cancel(c); }
  @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { SyncJob.schedule(c); for (int id : ids) draw(c, m, id, false); }
  @Override public void onAppWidgetOptionsChanged(Context c, AppWidgetManager m, int id, Bundle o) { draw(c, m, id, false); }
  @Override public void onDeleted(Context c, int[] ids) { for (int id : ids) Ads.prefs(c).edit().remove("w_" + id).remove("i_" + id).apply(); }

  @Override public void onReceive(Context c, Intent i) {
    if (!REFRESH.equals(i.getAction())) { super.onReceive(c, i); return; }
    int id = i.getIntExtra("id", 0);
    if (project(c, id) == null) return;
    draw(c, AppWidgetManager.getInstance(c), id, true);
    SyncJob.once(c);
  }

  static String project(Context c, int id) { return Ads.prefs(c).getString("w_" + id, null); }
  static int[] ids(Context c) { return AppWidgetManager.getInstance(c).getAppWidgetIds(new ComponentName(c, AdsWidget.class)); }
  static Set<String> projects(Context c) {
    Set<String> s = new LinkedHashSet<>();
    for (int id : ids(c)) if (project(c, id) != null) s.add(project(c, id));
    return s;
  }
  static void drawAll(Context c) { for (int id : ids(c)) draw(c, AppWidgetManager.getInstance(c), id, false); }

  static void draw(Context c, AppWidgetManager m, int id, boolean busy) {
    String p = project(c, id);
    if (p == null) return;
    JSONObject d = Ads.data(c, p), t = Ads.todo(c, p);
    RemoteViews v;
    if (Build.VERSION.SDK_INT >= 31) {
      Map<SizeF, RemoteViews> all = new LinkedHashMap<>();
      for (int[] s : SIZES) all.put(new SizeF(s[0], s[1]), build(c, p, d, t, s[0], s[1], id, busy));
      v = new RemoteViews(all);
    } else {
      Bundle o = m.getAppWidgetOptions(id);
      v = build(c, p, d, t, o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250), o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 155), id, busy);
    }
    m.updateAppWidget(id, v);
  }

  /** w, h: cỡ nhỏ nhất (dp) mà bố cục này phải vừa. Thẻ tổng quan như trong app; đủ cao thì thêm việc cần làm. */
  static RemoteViews build(Context c, String p, JSONObject d, JSONObject t, int w, int h, int id, boolean busy) {
    JSONObject cfg = Ads.cfg(c);
    Ads.Fig f = Ads.fig(cfg, p, d, t);
    JSONArray tasks = t.optJSONArray("tasks"), kpi = t.optJSONArray("kpi");
    int n = tasks == null ? 0 : tasks.length(), total = Math.max(n, t.optInt("count")), used = t.optInt("pct", -1), exp = t.optInt("exp");
    String unit = t.optString("unit", Ads.unit(cfg, p)), err = d.optString("err");
    boolean wide = w >= 250;
    int grid = !f.ok || !wide || h < 155 ? 0 : h < 292 ? 1 : 2;
    boolean tight = h < 230;   // cỡ 4×2: ô gọn để vừa cả số liệu lẫn việc cần làm
    RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.w_card);

    long time = d.optLong("at");
    v.setTextViewText(R.id.name, busy ? "Đang tải…" : Ads.name(p) + (wide ? " · hôm nay" + (time > 0 ? " · " + new SimpleDateFormat("HH:mm", Locale.US).format(new Date(time)) : "") : ""));
    v.setTextViewText(R.id.count, tasks == null || grid > 0 ? "" : total > 0 ? total + " việc" : "");
    v.setTextColor(R.id.count, c.getColor(total == 0 ? R.color.good : n > 0 && tasks.optJSONObject(0).optString("t").equals("scale") ? R.color.good : R.color.bad));

    // Chi tiêu, % ngân sách và thanh tiến độ có vạch mức nên tiêu
    v.setTextViewText(R.id.spend, !f.ok ? (err.isEmpty() ? "Đang tải" : "Chưa có số") : wide ? t.optString("spend", Ads.full(f.s)) : Ads.money(f.s));
    String budget = !err.isEmpty() ? err : used >= 0 ? used + "% ngân sách" + (wide ? " " + t.optString("budgetText") : "") : f.ok ? "đã chi hôm nay" : "";
    v.setTextViewText(R.id.pct, wide ? budget : "");
    v.setTextViewText(R.id.under, budget);
    show(v, R.id.under, !wide && !budget.isEmpty());
    for (int x : new int[]{R.id.pct, R.id.under}) v.setTextColor(x, c.getColor(err.isEmpty() ? R.color.soft : R.color.bad));
    show(v, R.id.bar, f.ok && used >= 0);
    if (f.ok && used >= 0) v.setImageViewBitmap(R.id.bar, bar(c, used, exp, wide ? w + 70 : w + 20));
    boolean pace = grid > 0 && !tight && used >= 0;
    show(v, R.id.pace, pace);
    if (pace) {
      boolean slow = used < exp * 0.7, fast = used > exp * 1.3;
      v.setTextViewText(R.id.pace, slow ? "Đang tiêu chậm hơn dự kiến" : fast ? "Đang tiêu nhanh hơn dự kiến" : "Tốc độ tiêu bình thường");
      v.setTextColor(R.id.pace, c.getColor(slow || fast ? R.color.warn : R.color.good));
    }

    // Cỡ hẹp: hai dòng chữ thay cho các ô
    boolean lines = !wide && f.ok && h >= 155;
    show(v, R.id.line1, lines);
    show(v, R.id.line2, lines);
    if (lines) {
      v.setTextViewText(R.id.line1, Ads.num(f.n) + " " + unit + (f.n > 0 ? " · " + Ads.money(f.cost) : ""));
      v.setTextViewText(R.id.line2, Ads.event(cfg, p).equals("purchase") ? "Doanh thu " + Ads.money(f.v) : "TB " + Ads.num(f.avgN) + "/ngày");
    }

    // Các ô số liệu do app web tính sẵn; chưa có thì dùng số tải trực tiếp
    if (kpi == null || kpi.length() < 6) { kpi = basic(cfg, p, f, unit); if (grid == 2) grid = 1; }
    show(v, R.id.g1, grid > 0);
    show(v, R.id.g2, grid > 1);
    v.removeAllViews(R.id.g1);
    v.removeAllViews(R.id.g2);
    int[] pick = grid == 1 && kpi.length() > 3 ? new int[]{0, 1, 5} : new int[]{0, 1, 2, 3, 4, 5};
    for (int k = 0; k < grid * 3; k++) {
      JSONObject x = kpi.optJSONObject(pick[k]);
      if (x == null) continue;
      RemoteViews r = new RemoteViews(c.getPackageName(), tight ? R.layout.w_cell_s : R.layout.w_cell);
      String s = x.optString("c");
      r.setTextViewText(R.id.cl, x.optString("l"));
      r.setTextViewText(R.id.cv, x.optString("v"));
      r.setTextColor(R.id.cv, c.getColor(s.equals("good") ? R.color.good : s.equals("warn") ? R.color.warn : s.equals("bad") ? R.color.bad : R.color.ink));
      if (!tight) r.setTextViewText(R.id.cs, x.optString("s"));
      v.addView(k < 3 ? R.id.g1 : R.id.g2, r);
    }

    // Việc cần làm: 4 ô đếm như trong app, chạm để mở danh sách đã lọc
    JSONArray tiles = t.optJSONArray("tiles");
    boolean on = grid > 0 && tiles != null && tiles.length() == 4;
    show(v, R.id.g3, on);
    v.removeAllViews(R.id.g3);
    for (int k = 0; on && k < 4; k++) {
      RemoteViews r = new RemoteViews(c.getPackageName(), tight ? R.layout.w_tile_s : R.layout.w_tile);
      r.setInt(R.id.item, "setBackgroundResource", TILE_BG[k]);
      r.setTextViewText(R.id.cv, tiles.optString(k));
      r.setTextViewText(R.id.cl, tight ? TILE_S[k] : TILE[k]);
      r.setTextColor(R.id.cv, c.getColor(TILE_INK[k]));
      r.setTextColor(R.id.cl, c.getColor(TILE_INK[k]));
      if (!tight) {
        long waste = k == 0 ? t.optLong("waste") : 0;
        r.setTextViewText(R.id.cs, waste > 0 ? "đang đốt " + Ads.money(waste) : "");
        show(r, R.id.cs, waste > 0);
      }
      r.setOnClickPendingIntent(R.id.item, open(c, p, "filter:" + TILE_KEY[k]));
      v.addView(R.id.g3, r);
    }

    v.setOnClickPendingIntent(android.R.id.background, open(c, p, ""));
    v.setOnClickPendingIntent(R.id.refresh, PendingIntent.getBroadcast(c, id, new Intent(c, AdsWidget.class).setAction(REFRESH).putExtra("id", id), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
    return v;
  }

  private static JSONArray basic(JSONObject cfg, String p, Ads.Fig f, String unit) {
    JSONArray a = new JSONArray();
    try {
      boolean sale = Ads.event(cfg, p).equals("purchase");
      a.put(new JSONObject().put("l", sale ? "Lượt mua" : unit.equals("mess") ? "Tin nhắn" : "Kết quả").put("v", Ads.num(f.n)).put("s", "TB " + Ads.num(f.avgN) + "/ngày"));
      a.put(new JSONObject().put("l", unit.equals("mess") ? "Chi phí / tin nhắn" : "CPR").put("v", f.n > 0 ? Ads.full(Math.round(f.cost)) : "—").put("s", f.ref > 0 ? "MT " + Ads.money(f.ref) : ""));
      if (sale) a.put(new JSONObject().put("l", "Doanh thu từ QC").put("v", Ads.money(f.v)).put("s", f.s > 0 ? "ROAS " + Ads.num((double) f.v / f.s) : ""));
    } catch (Exception e) { /* thiếu ô thì thôi */ }
    return a;
  }

  /** Thanh ngân sách với vạch trắng là mức nên tiêu giờ này. */
  private static Bitmap bar(Context c, int used, int exp, int wdp) {
    float k = Math.min(3f, c.getResources().getDisplayMetrics().density), W = wdp * k, H = 10 * k, a = 2 * k, z = 8 * k, r = 3 * k;
    Bitmap b = Bitmap.createBitmap(Math.round(W), Math.round(H), Bitmap.Config.ARGB_8888);
    Canvas g = new Canvas(b);
    Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
    q.setColor(c.getColor(R.color.bar));
    g.drawRoundRect(0, a, W, z, r, r, q);
    q.setColor(c.getColor(R.color.accent));
    if (used > 0) g.drawRoundRect(0, a, Math.max(2 * r, W * Math.min(100, used) / 100f), z, r, r, q);
    float x = Math.min(W - 2 * k, W * Math.min(100, exp) / 100f);
    q.setColor(c.getColor(R.color.ink));
    g.drawRoundRect(x - k, 0, x + k, H, k, k, q);
    return b;
  }

  /** Mở app ở Việc cần làm của dự án p; có task thì hiện luôn bảng xác nhận việc đó. */
  static PendingIntent open(Context c, String p, String task) {
    Intent i = new Intent(c, MainActivity.class).setAction(Intent.ACTION_VIEW).setData(new Uri.Builder().scheme("adsopt").authority("open").appendPath(p).appendPath(task).build())
        .putExtra("project", p).putExtra("task", task).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    return PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
  }

  private static void show(RemoteViews v, int id, boolean on) { v.setViewVisibility(id, on ? View.VISIBLE : View.GONE); }
}
