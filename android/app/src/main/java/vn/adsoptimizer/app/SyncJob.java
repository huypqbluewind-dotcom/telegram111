package vn.adsoptimizer.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** Chạy khoảng 30 phút một lần khi có ít nhất một widget: lấy việc cần làm và số liệu, vẽ lại widget, xét thông báo. */
public class SyncJob extends JobService {
  private static final int LOOP = 1, ONCE = 2;

  private static JobInfo.Builder job(Context c, int id) {
    return new JobInfo.Builder(id, new ComponentName(c, SyncJob.class)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
  }
  static void schedule(Context c) {
    JobScheduler s = c.getSystemService(JobScheduler.class);
    if (s.getPendingJob(LOOP) == null) s.schedule(job(c, LOOP).setPeriodic(30 * 60000L).setPersisted(true).build());
  }
  static void once(Context c, long wait) { c.getSystemService(JobScheduler.class).schedule(job(c, ONCE).setMinimumLatency(wait).build()); }
  static void cancel(Context c) { c.getSystemService(JobScheduler.class).cancel(LOOP); }

  /** Tách ra để bản thử thay được bằng dữ liệu giả. */
  Set<String> projects() { return AdsWidget.projects(this); }
  WebResourceResponse intercept(WebResourceRequest r) { return null; }

  private WebView web;
  private JobParameters job;
  private final Handler ui = new Handler(Looper.getMainLooper());
  private final Runnable late = () -> finishWith(null);

  @Override public boolean onStartJob(JobParameters q) {
    job = q;
    Set<String> ps = projects();
    if (ps.isEmpty()) return false;
    boolean manual = q.getJobId() == ONCE, night = Ads.hour() < 6;
    // Bấm làm mới: lấy số trước cho nhanh, việc cần làm tính sau. Ban đêm chỉ lấy số.
    if (manual || night) new Thread(() -> {
      for (String p : ps) Ads.load(this, p);
      AdsWidget.drawAll(this);
      if (manual) ui.post(this::runWeb); else ui.post(() -> jobFinished(q, false));
    }).start();
    else runWeb();
    return true;
  }
  @Override public boolean onStopJob(JobParameters q) { close(); job = null; return false; }

  /** Chạy ngầm app web để lấy đúng danh sách của tab Việc cần làm. Chỉ đọc. */
  private void runWeb() {
    if (job == null || web != null) return;
    if (Ads.cfg(this).optString("t").length() < 20) { finishWith(null); return; }
    try {
      web = MainActivity.webView(this);
      web.addJavascriptInterface(new Object() {
        @JavascriptInterface public void done(String json) { ui.post(() -> finishWith(json)); }
      }, "AdsApp");
      web.setWebViewClient(new WebViewClient() {
        @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) { return intercept(r); }
        @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return r.isForMainFrame(); }
        @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) { if (r.isForMainFrame()) finishWith(null); }
        @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) { finishWith(null); return true; }
      });
      ui.postDelayed(late, 150000);
      web.loadUrl(MainActivity.HOME + "#widget=" + String.join(",", projects()));
    } catch (Exception e) { finishWith(null); }
  }
  private void close() {
    ui.removeCallbacks(late);
    if (web != null) { web.destroy(); web = null; }
  }
  private void finishWith(String json) {
    if (job == null) return;
    JobParameters q = job;
    job = null;
    close();
    new Thread(() -> {
      try {
        JSONObject all = new JSONObject();
        try { if (json != null) all = new JSONObject(json); } catch (Exception e) { /* coi như chưa tải được */ }
        for (String p : projects()) {
          if (Ads.saveWeb(this, p, all.optJSONObject(p))) { if (!newTasks(this, p, Ads.todo(this, p))) alert(this, p, Ads.data(this, p)); continue; }
          JSONObject d = Ads.load(this, p);   // không chạy được app web: ít nhất vẫn có số
          if (!d.has("err")) alert(this, p, d);
          else if (d.optString("err").startsWith("Token")) tokenAlert(this);
        }
        AdsWidget.drawAll(this);
      } finally { jobFinished(q, false); }
    }).start();
  }

  /** Gộp các việc Tắt/Giảm mới xuất hiện thành một thông báo. Mỗi việc chỉ báo một lần trong ngày. */
  private static boolean newTasks(Context c, String p, JSONObject t) {
    String[] m = fresh(t, new HashSet<>(Arrays.asList(seen(c, p).split("\n"))));
    if (m == null || Ads.hour() < 7 || Ads.hour() >= 23) return false;
    Ads.prefs(c).edit().putString("seen_" + p, Ads.day(0) + "\n" + seen(c, p) + "\n" + m[2]).apply();
    post(c, ("task" + p).hashCode(), Ads.name(p) + ": " + m[0], m[1], p, m[3]);
    return true;
  }
  private static String seen(Context c, String p) {
    String s = Ads.prefs(c).getString("seen_" + p, "");
    return s.startsWith(Ads.day(0)) ? s.substring(10).trim() : "";
  }
  /** {tiêu đề, nội dung, các khoá mới, khoá để mở (rỗng nếu nhiều việc)} hoặc null. */
  static String[] fresh(JSONObject t, Set<String> seen) {
    JSONArray a = t.optJSONArray("tasks");
    StringBuilder body = new StringBuilder(), keys = new StringBuilder();
    int n = 0;
    String only = "";
    for (int i = 0; a != null && i < a.length(); i++) {
      JSONObject x = a.optJSONObject(i);
      if (x == null || !(x.optString("t").equals("kill") || x.optString("t").equals("cut")) || seen.contains(x.optString("k"))) continue;
      n++;
      only = x.optString("k");
      keys.append(only).append('\n');
      if (n <= 4) body.append(n > 1 ? "\n" : "").append(x.optString("a")).append(": ").append(x.optString("n")).append(" (").append(x.optString("s")).append(")");
    }
    if (n == 0) return null;
    if (n > 4) body.append("\nvà ").append(n - 4).append(" việc nữa");
    return new String[]{n + " việc gấp mới", body.toString(), keys.toString().trim(), n == 1 ? only : ""};
  }

  /** {loại, tiêu đề, nội dung} khi cần báo, không thì null. */
  static String[] check(Ads.Fig f, String unit) {
    if (!f.ok || !f.today || f.ref <= 0 || f.s < 2 * f.ref) return null;
    if (f.n == 0) return new String[]{"zero", "đã chi " + Ads.money(f.s) + " mà chưa có " + unit,
        (f.target ? "Mục tiêu là " : "Trung bình 7 ngày là ") + Ads.money(f.ref) + "/" + unit + "."};
    if (f.cost >= 1.5 * f.ref) return new String[]{"cost", "giá tăng lên " + Ads.money(f.cost) + "/" + unit,
        "Cao hơn " + (f.target ? "mục tiêu " : "trung bình 7 ngày ") + Ads.money(f.ref) + ". Hôm nay chi " + Ads.money(f.s) + ", được " + f.n + " " + unit + "."};
    return null;
  }

  private static boolean firstToday(Context c, String key) {
    SharedPreferences s = Ads.prefs(c);
    if (Ads.hour() < 7 || Ads.hour() >= 23 || Ads.day(0).equals(s.getString(key, ""))) return false;
    s.edit().putString(key, Ads.day(0)).apply();
    return true;
  }
  /** Mỗi loại, mỗi dự án chỉ báo một lần một ngày, từ 7h đến 23h. */
  private static void alert(Context c, String p, JSONObject d) {
    JSONObject cfg = Ads.cfg(c);
    String[] a = check(Ads.fig(cfg, p, d, Ads.todo(c, p)), Ads.unit(cfg, p));
    if (a != null && firstToday(c, "n_" + p + "_" + a[0])) post(c, (p + a[0]).hashCode(), Ads.name(p) + ": " + a[1], a[2], p, "");
  }
  private static void tokenAlert(Context c) {
    if (firstToday(c, "n_token")) post(c, 7, "Widget không lấy được số", "Kiểm tra lại token Meta trong Cài đặt của app.", "", "");
  }
  private static void post(Context c, int id, String title, String text, String p, String task) {
    NotificationManager m = c.getSystemService(NotificationManager.class);
    m.createNotificationChannel(new NotificationChannel("ads", "Cảnh báo quảng cáo", NotificationManager.IMPORTANCE_DEFAULT));
    m.notify(id, new Notification.Builder(c, "ads").setSmallIcon(R.drawable.ic_note).setColor(0xFF2563EB).setContentTitle(title).setContentText(text)
        .setStyle(new Notification.BigTextStyle().bigText(text)).setAutoCancel(true).setContentIntent(AdsWidget.open(c, p, task)).build());
  }
}
