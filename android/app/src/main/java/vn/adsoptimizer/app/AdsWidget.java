package vn.adsoptimizer.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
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
  private static final String REFRESH = "vn.adsoptimizer.app.REFRESH", NEXT = "vn.adsoptimizer.app.NEXT";
  static final int[][] SIZES = {{110, 90}, {110, 155}, {110, 230}, {250, 90}, {250, 155}, {250, 190}, {250, 270}, {250, 320}, {250, 365}};

  @Override public void onDisabled(Context c) { SyncJob.cancel(c); }
  @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { SyncJob.schedule(c); for (int id : ids) draw(c, m, id, false); }
  @Override public void onAppWidgetOptionsChanged(Context c, AppWidgetManager m, int id, Bundle o) { draw(c, m, id, false); }
  @Override public void onDeleted(Context c, int[] ids) { for (int id : ids) Ads.prefs(c).edit().remove("w_" + id).remove("i_" + id).apply(); }

  @Override public void onReceive(Context c, Intent i) {
    if (NEXT.equals(i.getAction())) {
      int id = i.getIntExtra("id", 0);
      Ads.prefs(c).edit().putInt("i_" + id, Ads.prefs(c).getInt("i_" + id, 0) + 1).apply();
      draw(c, AppWidgetManager.getInstance(c), id, false);
      return;
    }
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
    int at = Ads.prefs(c).getInt("i_" + id, 0);
    RemoteViews v;
    if (Build.VERSION.SDK_INT >= 31) {
      Map<SizeF, RemoteViews> all = new LinkedHashMap<>();
      for (int[] s : SIZES) all.put(new SizeF(s[0], s[1]), build(c, p, d, t, s[0], s[1], id, at, busy));
      v = new RemoteViews(all);
    } else {
      Bundle o = m.getAppWidgetOptions(id);
      v = build(c, p, d, t, o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250), o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 155), id, at, busy);
    }
    m.updateAppWidget(id, v);
  }

  /** w, h: cỡ nhỏ nhất (dp) mà bố cục này phải vừa. Đủ cao và rộng: danh sách việc; còn lại: một việc gấp nhất. */
  static RemoteViews build(Context c, String p, JSONObject d, JSONObject t, int w, int h, int id, int at, boolean busy) {
    JSONObject cfg = Ads.cfg(c);
    Ads.Fig f = Ads.fig(cfg, p, d, t);
    JSONArray tasks = t.optJSONArray("tasks");
    int n = tasks == null ? 0 : tasks.length(), total = Math.max(n, t.optInt("count"));
    String unit = t.optString("unit", Ads.unit(cfg, p)), err = d.optString("err");
    boolean wide = w >= 250, list = wide && h >= 270 && n > 1, btns = h >= 155, roomy = !wide && h >= 230 || wide && h >= 190;
    RemoteViews v = new RemoteViews(c.getPackageName(), list ? R.layout.w_list : R.layout.w_task);

    long time = d.optLong("at");
    v.setTextViewText(R.id.name, busy ? "Đang tải…" : Ads.name(p) + (wide && time > 0 ? " · " + new SimpleDateFormat("HH:mm", Locale.US).format(new Date(time)) : ""));
    int i = n > 0 ? at % n : 0;
    v.setTextViewText(R.id.count, !list && n > 1 && (btns || wide) ? (i + 1) + "/" + n : "");

    // Dòng số: kết quả, giá so với mục tiêu, ngân sách đã tiêu
    int pc = f.ok && f.n > 0 && f.ref > 0 ? (int) Math.round((f.cost / f.ref - 1) * 100) : 0;
    String figs = !err.isEmpty() ? err : !f.ok ? "" : Ads.num(f.n) + " " + unit + " · " + (f.n > 0 ? Ads.money(f.cost) + "/" + unit + (Math.abs(pc) < 5 || !wide ? "" : (pc > 0 ? ", đắt hơn " : ", rẻ hơn ") + Math.abs(pc) + "%") : "chi " + Ads.money(f.s));
    int used = t.optInt("pct", -1);
    boolean purchase = Ads.event(cfg, p).equals("purchase") && f.v > 0 && f.s > 0;
    String money = !f.ok || !err.isEmpty() ? "" : used >= 0 ? (wide ? "Chi " + Ads.money(f.s) + " · " : "") + "ngân sách " + used + "%" + (roomy && wide ? ", giờ này nên khoảng " + t.optInt("exp") + "%" : "") : "Chi " + Ads.money(f.s) + (purchase ? " · ROAS " + Ads.num((double) f.v / f.s) : "");
    if (!wide && !money.isEmpty()) money = money.substring(0, 1).toUpperCase(new Locale("vi")) + money.substring(1);
    boolean figsOn = !figs.isEmpty() && (list || wide && btns || roomy || !err.isEmpty() && btns), moneyOn = !money.isEmpty() && (list || roomy);
    if (figsOn && !moneyOn && wide && used >= 0 && err.isEmpty()) figs += " · ngân sách " + used + "%";
    v.setTextViewText(R.id.figs, figs);
    v.setTextViewText(R.id.money, money);
    show(v, R.id.figs, figsOn);
    show(v, R.id.money, moneyOn);
    tint(c, v, R.id.figs, !err.isEmpty() || pc >= 5 ? R.color.bad : pc <= -5 ? R.color.good : R.color.soft);
    show(v, R.id.bar, moneyOn && used >= 0);
    v.setProgressBar(R.id.bar, 100, Math.max(0, Math.min(100, used)), false);

    if (list) {
      v.setTextViewText(R.id.act, total + " việc cần làm");
      v.removeAllViews(R.id.rows);
      int fit = Math.min(n, h >= 365 ? 5 : h >= 320 ? 4 : 3);
      for (int k = 0; k < fit; k++) {
        JSONObject x = tasks.optJSONObject(k);
        RemoteViews r = new RemoteViews(c.getPackageName(), R.layout.w_item);
        r.setTextViewText(R.id.tag, x.optString("a"));
        r.setInt(R.id.tag, "setBackgroundResource", x.optString("t").equals("kill") ? R.drawable.t_kill : x.optString("t").equals("cut") ? R.drawable.t_cut : R.drawable.t_scale);
        tint(c, r, R.id.tag, tone(x));
        r.setTextViewText(R.id.title, x.optString("n"));
        r.setTextViewText(R.id.sub, x.optString("s"));
        r.setOnClickPendingIntent(R.id.item, open(c, p, x.optString("k")));
        v.addView(R.id.rows, r);
      }
    } else {
      JSONObject x = n > 0 ? tasks.optJSONObject(i) : null;
      String act, title, why = "";
      int color = R.color.ink;
      if (x != null) {
        act = x.optString("a"); title = x.optString("n"); why = x.optString("s"); color = tone(x);
      } else if (tasks != null) {
        JSONObject best = t.optJSONObject("best");
        int watch = t.optInt("watch");
        act = "Đang ổn"; color = R.color.good;
        title = watch > 0 ? watch + " mục cần theo dõi" : "Không có việc gấp";
        if (best != null) why = "Tốt nhất: " + best.optString("n");
      } else if (f.ok) {
        act = Ads.num(f.n) + " " + unit; title = f.n > 0 ? Ads.money(f.cost) + "/" + unit : "Chi " + Ads.money(f.s); why = busy || err.isEmpty() ? "Đang tính việc cần làm" : "";
      } else {
        act = err.isEmpty() ? "Đang tải" : "Chưa có số"; title = err;
      }
      // Rộng: lý do nằm cạnh hành động. Hẹp: nằm dòng dưới, nếu đủ cao.
      boolean beside = wide && x != null;
      v.setTextViewText(R.id.act, act);
      tint(c, v, R.id.act, color);
      v.setTextViewText(R.id.why, beside ? why : "");
      v.setTextViewText(R.id.title, title);
      v.setTextViewText(R.id.sub, why);
      show(v, R.id.sub, !beside && !why.isEmpty() && btns);
      show(v, R.id.btns, btns && x != null);
      show(v, R.id.next, n > 1);
      if (x != null) {
        v.setOnClickPendingIntent(R.id.go, open(c, p, x.optString("k")));
        v.setOnClickPendingIntent(R.id.next, send(c, NEXT, id));
      }
    }
    v.setOnClickPendingIntent(android.R.id.background, open(c, p, ""));
    v.setOnClickPendingIntent(R.id.refresh, send(c, REFRESH, id));
    return v;
  }
  private static int tone(JSONObject x) { return x.optString("t").equals("kill") ? R.color.bad : x.optString("t").equals("cut") ? R.color.warn : R.color.good; }
  private static PendingIntent send(Context c, String action, int id) {
    return PendingIntent.getBroadcast(c, id, new Intent(c, AdsWidget.class).setAction(action).putExtra("id", id), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
  }

  /** Mở app ở Việc cần làm của dự án p; có task thì hiện luôn bảng xác nhận việc đó. */
  static PendingIntent open(Context c, String p, String task) {
    Intent i = new Intent(c, MainActivity.class).setAction(Intent.ACTION_VIEW).setData(new Uri.Builder().scheme("adsopt").authority("open").appendPath(p).appendPath(task).build())
        .putExtra("project", p).putExtra("task", task).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    return PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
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
}
