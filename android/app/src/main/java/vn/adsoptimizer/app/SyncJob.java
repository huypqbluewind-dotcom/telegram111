package vn.adsoptimizer.app;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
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
import java.util.LinkedHashSet;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** Chạy khoảng 30 phút một lần khi có ít nhất một widget: lấy việc cần làm và số liệu, vẽ lại widget, xét thông báo. */
public class SyncJob extends JobService {
  private static final int LOOP = 1, ONCE = 2, MORNING = 3;

  private static JobInfo.Builder job(Context c, int id) {
    return new JobInfo.Builder(id, new ComponentName(c, SyncJob.class)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
  }
  static void schedule(Context c) {
    JobScheduler s = c.getSystemService(JobScheduler.class);
    if (s.getPendingJob(LOOP) == null) s.schedule(job(c, LOOP).setPeriodic(30 * 60000L).setPersisted(true).build());
  }
  static void once(Context c, long wait) { c.getSystemService(JobScheduler.class).schedule(job(c, ONCE).setMinimumLatency(wait).build()); }
  /** 8h sáng: chạy ngay để kịp báo cáo hôm qua. */
  static void morning(Context c) {
    JobInfo.Builder b = job(c, MORNING);
    if (Build.VERSION.SDK_INT >= 31) b.setExpedited(true);
    c.getSystemService(JobScheduler.class).schedule(b.build());
  }
  static void cancel(Context c) { c.getSystemService(JobScheduler.class).cancel(LOOP); }

  /** Tách ra để bản thử thay được bằng dữ liệu giả. */
  Set<String> projects() {
    Set<String> s = new LinkedHashSet<>(AdsWidget.projects(this));
    if (reportDue(this)) s.addAll(Ads.list(Ads.cfg(this)));   // báo cáo sáng cần cả dự án không hiện trên widget
    return s;
  }
  WebResourceResponse intercept(WebResourceRequest r) { return Shell.page(this, r); }

  private WebView web;
  private JobParameters job;
  private final Handler ui = new Handler(Looper.getMainLooper());
  private final Runnable late = () -> finishWith(null);

  @Override public boolean onStartJob(JobParameters q) {
    if (job != null) { ui.post(() -> jobFinished(q, true)); return true; }   // đang chạy lần khác: hẹn chạy lại sau
    job = q;
    Set<String> ps = projects();
    if (ps.isEmpty()) { job = null; return false; }
    boolean manual = q.getJobId() == ONCE, night = Ads.hour() < 6;
    // Bấm làm mới: lấy số trước cho nhanh, việc cần làm tính sau. Ban đêm chỉ lấy số.
    if (manual || night) new Thread(() -> {
      for (String p : ps) Ads.load(this, p);
      AdsWidget.drawAll(this);
      if (manual) ui.post(this::runWeb); else ui.post(() -> { job = null; jobFinished(q, false); });
    }).start();
    else runWeb();
    return true;
  }
  @Override public boolean onStopJob(JobParameters q) {
    if (job != null && job.getJobId() == q.getJobId()) { close(); job = null; }
    return false;
  }

  /** Chạy ngầm app web để lấy đúng danh sách của tab Việc cần làm. Chỉ đọc. */
  private void runWeb() {
    if (job == null || web != null) return;
    if (Ads.cfg(this).optString("t").length() < 20) { finishWith(null); return; }
    try {
      web = MainActivity.webView(this);
      web.addJavascriptInterface(new Object() {
        @JavascriptInterface public void done(String json) { ui.post(() -> finishWith(json)); }
        @JavascriptInterface public String later() { return Wake.takeLater(SyncJob.this); }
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
        Set<String> shown = watched();
        for (String p : projects()) {
          if (Ads.saveWeb(this, p, all.optJSONObject(p))) { if (shown.contains(p) && !newTasks(this, p, Ads.todo(this, p))) alert(this, p, Ads.data(this, p)); continue; }
          JSONObject d = Ads.load(this, p);   // không chạy được app web: ít nhất vẫn có số
          if (!d.has("err")) { if (shown.contains(p)) alert(this, p, d); }
          else if (d.optString("err").startsWith("Token")) tokenAlert(this);
        }
        AdsWidget.drawAll(this);
        if (reportDue(this)) report(this);
        Shell.refresh(this);
        Update.notifyOnce(this);
      } finally { jobFinished(q, false); }
    }).start();
  }

  /** Dự án được theo dõi để báo việc gấp: các dự án đang hiện trên widget. */
  Set<String> watched() { return AdsWidget.projects(this); }

  static boolean reportDue(Context c) {
    return Ads.hour() >= Wake.AT && Ads.hour() < Wake.AT + 3 && Ads.cfg(c).optString("t").length() >= 20 && !Ads.day(0).equals(Ads.prefs(c).getString("report", ""));
  }
  private static void report(Context c) {
    StringBuilder b = new StringBuilder();
    String first = "";
    for (String p : Ads.list(Ads.cfg(c))) {
      String line = line(p, Ads.data(c, p), Ads.todo(c, p), Ads.cfg(c));
      if (line == null) continue;
      if (first.isEmpty()) first = p;
      b.append(b.length() > 0 ? "\n" : "").append(line);
    }
    if (first.isEmpty()) return;   // chưa lấy được số nào: để lần chạy sau thử lại
    Ads.prefs(c).edit().putString("report", Ads.day(0)).apply();
    String y = Ads.day(1);
    Note.morning(c, "Hôm qua " + y.substring(8) + "/" + y.substring(5, 7), b.toString(), first);
  }
  /** Một dòng báo cáo hôm qua, null nếu chưa có số mới. */
  static String line(String p, JSONObject d, JSONObject t, JSONObject cfg) {
    JSONArray a = d.optJSONArray("days");
    JSONObject x = null;
    for (int i = 0; a != null && i < a.length(); i++) if (a.optJSONObject(i).optString("d").equals(Ads.day(1))) x = a.optJSONObject(i);
    if (x == null || a.optJSONObject(a.length() - 1) == null || !a.optJSONObject(a.length() - 1).optString("d").equals(Ads.day(0))) return null;
    long s = x.optLong("s"), n = x.optLong("n"), v = x.optLong("v");
    String u = Ads.unit(cfg, p), o = Ads.name(p) + ": ";
    if (s == 0) return o + "không chi tiêu";
    o += n + " " + u + ", " + (n > 0 ? Ads.money((double) s / n) + "/" + u : "chi " + Ads.money(s));
    if (Ads.event(cfg, p).equals("purchase") && v > 0) o += ", ROAS " + Ads.num((double) v / s);
    int k = t.optInt("yt");
    return k > 0 ? o + ", " + k + " việc cần làm" : o;
  }

  /** Gộp các việc Tắt/Giảm mới xuất hiện thành một thông báo. Mỗi việc chỉ báo một lần trong ngày. */
  private static boolean newTasks(Context c, String p, JSONObject t) {
    String[] m = fresh(t, new HashSet<>(Arrays.asList(seen(c, p).split("\n"))));
    if (m == null || Ads.hour() < 7 || Ads.hour() >= 23) return false;
    Ads.prefs(c).edit().putString("seen_" + p, Ads.day(0) + "\n" + seen(c, p) + "\n" + m[2]).apply();
    Note.tasks(c, p, Ads.name(p) + ": " + m[0], m[1], m[2]);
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
    if (a != null && firstToday(c, "n_" + p + "_" + a[0])) Note.alert(c, (p + a[0]).hashCode(), Ads.name(p) + ": " + a[1], a[2], p);
  }
  private static void tokenAlert(Context c) {
    if (firstToday(c, "n_token")) Note.alert(c, 7, "Widget không lấy được số", "Kiểm tra lại token Meta trong Cài đặt của app.", "");
  }
}
