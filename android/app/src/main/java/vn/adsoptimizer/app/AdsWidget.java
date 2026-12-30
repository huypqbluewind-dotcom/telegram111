package vn.adsoptimizer.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.SizeF;
import android.view.View;
import android.widget.RemoteViews;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONObject;

public class AdsWidget extends AppWidgetProvider {
  private static final String REFRESH = "vn.adsoptimizer.app.REFRESH";
  private static final float[][] SIZES = {{110, 90}, {110, 150}, {110, 230}, {250, 90}, {250, 150}, {250, 250}};

  @Override public void onDisabled(Context c) { SyncJob.cancel(c); }
  @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { SyncJob.schedule(c); for (int id : ids) draw(c, m, id, false); }
  @Override public void onAppWidgetOptionsChanged(Context c, AppWidgetManager m, int id, Bundle o) { draw(c, m, id, false); }
  @Override public void onDeleted(Context c, int[] ids) { for (int id : ids) Ads.prefs(c).edit().remove("w_" + id).apply(); }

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
    JSONObject d = Ads.data(c, p);
    RemoteViews v;
    if (Build.VERSION.SDK_INT >= 31) {
      Map<SizeF, RemoteViews> all = new LinkedHashMap<>();
      for (float[] s : SIZES) all.put(new SizeF(s[0], s[1]), build(c, p, d, s[0], s[1], id, busy));
      v = new RemoteViews(all);
    } else {
      Bundle o = m.getAppWidgetOptions(id);
      v = build(c, p, d, o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 150), o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 150), id, busy);
    }
    m.updateAppWidget(id, v);
  }

  /** w, h: cỡ nhỏ nhất (dp) mà bố cục này phải vừa. */
  static RemoteViews build(Context c, String p, JSONObject d, float w, float h, int id, boolean busy) {
    JSONObject cfg = Ads.cfg(c);
    Ads.Fig f = Ads.fig(cfg, p, d);
    String unit = Ads.unit(cfg, p), err = d.optString("err");
    boolean wide = w >= 250, row = wide && h < 250, low = h < 150;
    RemoteViews v = new RemoteViews(c.getPackageName(), row ? R.layout.w_row : R.layout.w_col);
    String when = !f.ok ? "" : f.today ? (wide ? " hôm nay" : "") : " " + f.day.substring(8) + "/" + f.day.substring(5, 7);
    long at = d.optLong("at");
    v.setTextViewText(R.id.name, busy ? "Đang tải…" : Ads.name(p) + when + (wide && at > 0 ? " · " + new SimpleDateFormat("HH:mm", Locale.US).format(new Date(at)) : ""));

    if (!f.ok) {
      v.setTextViewText(R.id.hero, err.isEmpty() ? "Đang tải" : "Chưa có số");
      v.setTextViewTextSize(R.id.hero, 2, 18);
      v.setTextViewText(R.id.spend, err);
      show(v, R.id.cost, false);
      show(v, R.id.verdict, false);
      show(v, R.id.chart, false);
    } else {
      boolean has = f.n > 0, said = has && f.ref > 0;
      int pc = said ? (int) Math.round((f.cost / f.ref - 1) * 100) : 0;
      String base = f.target ? "mục tiêu" : "TB 7 ngày";
      v.setTextViewText(R.id.hero, Ads.num(f.n) + " " + unit);
      v.setTextViewTextSize(R.id.hero, 2, low ? 24 : !wide && f.n > 999 ? 22 : 30);
      // Cỡ thấp chỉ đủ một dòng dưới số chính: lỗi được ưu tiên, còn lại là giá kèm màu đắt/rẻ
      v.setTextViewText(R.id.cost, low && !err.isEmpty() ? err : has ? Ads.money(f.cost) + "/" + unit : "Chi " + Ads.money(f.s));
      String verdict = !err.isEmpty() ? err : !said ? "" : Math.abs(pc) < 5 ? "sát " + base : (pc > 0 ? "đắt" : "rẻ") + " hơn " + Math.abs(pc) + "%" + (wide ? " so với " + base : "");
      v.setTextViewText(R.id.verdict, verdict);
      show(v, R.id.verdict, !low && !verdict.isEmpty());
      int tone = !err.isEmpty() || pc >= 5 ? R.color.bad : pc <= -5 ? R.color.good : 0;
      tint(c, v, R.id.verdict, tone == 0 ? R.color.soft : tone);
      tint(c, v, R.id.cost, low && tone != 0 ? tone : R.color.ink);
      String more = Ads.event(cfg, p).equals("purchase") ? (f.v > 0 && f.s > 0 ? "ROAS " + Ads.num((double) f.v / f.s) : "") : f.avgN > 0 ? "TB " + Ads.num(f.avgN) + "/ngày" : "";
      String spend = !has ? more : "Chi " + Ads.money(f.s) + (more.isEmpty() ? "" : " · " + more);
      v.setTextViewText(R.id.spend, spend);
      show(v, R.id.spend, !low && !spend.isEmpty());
      boolean chart = row || h >= 230;
      show(v, R.id.chart, chart);
      if (chart) {
        // Vẽ theo cỡ thường gặp trên máy, lớn hơn cỡ tối thiểu, để chữ không bị kéo giãn
        int cw = Math.round(row ? (w + 60) / 2 - 10 : wide ? w + 60 : w + 25), ch = Math.round(row ? h - 40 : h - 155);
        if (Build.VERSION.SDK_INT >= 31) v.setIcon(R.id.chart, "setImageIcon", Icon.createWithBitmap(bars(mode(c, false), f, cw, ch)), Icon.createWithBitmap(bars(mode(c, true), f, cw, ch)));
        else v.setImageViewBitmap(R.id.chart, bars(c, f, cw, ch));
      }
    }
    v.setOnClickPendingIntent(android.R.id.background, open(c, p));
    v.setOnClickPendingIntent(R.id.refresh, PendingIntent.getBroadcast(c, id, new Intent(c, AdsWidget.class).setAction(REFRESH).putExtra("id", id), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
    return v;
  }

  /** Mở app ở Việc cần làm của dự án p. */
  static PendingIntent open(Context c, String p) {
    Intent i = new Intent(c, MainActivity.class).setAction(Intent.ACTION_VIEW).setData(Uri.parse("adsopt:open/" + p)).putExtra("project", p).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    return PendingIntent.getActivity(c, p.hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
  }

  private static void show(RemoteViews v, int id, boolean on) { v.setViewVisibility(id, on ? View.VISIBLE : View.GONE); }
  private static Context mode(Context c, boolean night) {
    Configuration q = new Configuration(c.getResources().getConfiguration());
    q.uiMode = (q.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | (night ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO);
    return c.createConfigurationContext(q);
  }
  private static void tint(Context c, RemoteViews v, int id, int color) {
    if (Build.VERSION.SDK_INT >= 31) v.setColorInt(id, "setTextColor", mode(c, false).getColor(color), mode(c, true).getColor(color));
    else v.setTextColor(id, c.getColor(color));
  }

  /** 7 cột: số ở trên, thứ ở dưới, hôm nay đậm màu. */
  private static Bitmap bars(Context c, Ads.Fig f, int wdp, int hdp) {
    float k = Math.min(3f, c.getResources().getDisplayMetrics().density);
    int W = Math.max(1, Math.round(wdp * k)), H = Math.max(1, Math.round(hdp * k)), cols = f.ns.length;
    Bitmap b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
    Canvas g = new Canvas(b);
    long top = 1;
    for (long n : f.ns) top = Math.max(top, n);
    float gap = 5 * k, bw = (W - gap * (cols - 1)) / cols, line = 14 * k, foot = hdp < 80 ? 0 : line, room = Math.max(4 * k, H - line - foot);
    Paint t = new Paint(Paint.ANTI_ALIAS_FLAG), r = new Paint(Paint.ANTI_ALIAS_FLAG);
    t.setTextAlign(Paint.Align.CENTER);
    String[] wd = {"CN", "T2", "T3", "T4", "T5", "T6", "T7"};
    for (int i = 0; i < cols; i++) {
      boolean now = i == cols - 1;
      float x = i * (bw + gap), bh = Math.max(3 * k, room * f.ns[i] / top), y = line + room - bh;
      r.setColor(c.getColor(now ? R.color.accent : R.color.bar));
      g.drawRoundRect(x, y, x + bw, line + room, 4 * k, 4 * k, r);
      t.setTypeface(now ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
      t.setColor(c.getColor(now ? R.color.ink : R.color.soft));
      t.setTextSize(11 * k);
      String s = String.valueOf(f.ns[i]);
      while (t.measureText(s) > bw + (now ? 0 : gap - k) && t.getTextSize() > 7 * k) t.setTextSize(t.getTextSize() - k / 2);
      g.drawText(s, x + bw / 2, y - 3 * k, t);
      if (foot == 0) continue;
      t.setTextSize(10 * k);
      while (t.measureText("CN") > bw && t.getTextSize() > 7 * k) t.setTextSize(t.getTextSize() - k / 2);
      Calendar q = Calendar.getInstance();
      q.set(Integer.parseInt(f.ds[i].substring(0, 4)), Integer.parseInt(f.ds[i].substring(5, 7)) - 1, Integer.parseInt(f.ds[i].substring(8)), 12, 0);
      g.drawText(wd[q.get(Calendar.DAY_OF_WEEK) - 1], x + bw / 2, H - 3 * k, t);
    }
    return b;
  }
}
