package vn.adsoptimizer.app;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import org.json.JSONArray;
import org.json.JSONObject;

/** Khoảng 15 phút một lần, hỏi Worker xem có chiến dịch TikTok nào đang live mà ngừng tiêu. Chỉ đọc. Không cần có widget. */
public class TikJob extends JobService {
  static final String KEY = "TIK";
  private static final int ID = 20;
  private volatile boolean stopped;

  /** Gọi mỗi khi cài đặt đổi: có địa chỉ Worker thì hẹn lịch, không thì huỷ. */
  static void schedule(Context c) {
    JobScheduler s = c.getSystemService(JobScheduler.class);
    if (url(Ads.cfg(c)).isEmpty()) { s.cancel(ID); return; }
    if (s.getPendingJob(ID) == null) s.schedule(new JobInfo.Builder(ID, new ComponentName(c, TikJob.class))
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(15 * 60000L).setPersisted(true).build());
  }
  private static String url(JSONObject cfg) {
    JSONObject t = cfg.optJSONObject("tik");
    String u = t == null ? "" : t.optString("url");
    return u.startsWith("https://") ? u : "";
  }

  @Override public boolean onStartJob(JobParameters q) {
    if (Ads.hour() < 7 || Ads.hour() >= 23) return false;
    stopped = false;
    new Thread(() -> {
      try { check(); } catch (Exception e) { /* mất mạng hoặc Worker lỗi: lần sau thử lại */ }
      if (!stopped) jobFinished(q, false);
    }).start();
    return true;
  }
  @Override public boolean onStopJob(JobParameters q) { stopped = true; return false; }

  private void check() throws Exception {
    JSONObject cfg = Ads.cfg(this);
    String url = url(cfg);
    JSONArray accs = cfg.optJSONArray("tikA");
    if (url.isEmpty() || accs == null) return;
    for (int i = 0; i < accs.length() && !stopped; i++) {
      JSONObject a = accs.getJSONObject(i);
      JSONObject j;
      try { j = get(url + "/watch?advertiser_id=" + a.optString("id") + "&store_id=" + a.optString("store"), cfg.getJSONObject("tik").optString("key")); }
      catch (Exception e) { continue; }   // một tài khoản lỗi thì vẫn xét tài khoản còn lại
      JSONObject d = j.optJSONObject("data");
      JSONArray l = d == null ? null : d.optJSONArray("list");
      for (int k = 0; l != null && k < l.length(); k++) {
        String[] m = message(l.getJSONObject(k));
        String id = l.getJSONObject(k).optString("id");
        if (m != null && SyncJob.firstToday(this, "n_tik_" + id)) Note.alert(this, ("tik" + id).hashCode(), a.optString("name") + ": " + m[0], m[1], KEY);
      }
    }
  }
  /** {tiêu đề, nội dung} khi đang live mà quảng cáo ngừng tiêu, không thì null. */
  static String[] message(JSONObject c) {
    JSONObject s = c.optJSONObject("stall");
    if (s == null || !s.optBoolean("live")) return null;
    int f = s.optInt("from");
    String at = f / 60 + "h" + (f % 60 < 10 ? "0" : "") + f % 60, n = c.optString("name") + ": ";
    switch (s.optString("reason")) {
      case "budget": return new String[]{"hết ngân sách khi đang live", n + "đã chi hết " + Ads.money(c.optDouble("budget")) + " từ khoảng " + at + "."};
      case "none": return new String[]{"đang live nhưng chưa có quảng cáo", n + "hôm nay chưa tiêu đồng nào. Kiểm tra trạng thái chiến dịch và ngân sách tài khoản."};
      default: return new String[]{"quảng cáo ngừng tiêu khi đang live", n + "dừng từ khoảng " + at + ", còn " + Ads.money(s.optDouble("left")) + " chưa dùng. Kiểm tra ngân sách tài khoản trước, rồi tới ROI mục tiêu."};
    }
  }
  private static JSONObject get(String u, String key) throws Exception {
    HttpURLConnection h = (HttpURLConnection) new URL(u).openConnection();
    h.setConnectTimeout(15000);
    h.setReadTimeout(40000);
    if (!key.isEmpty()) h.setRequestProperty("x-app-key", key);
    try {
      InputStream in = h.getResponseCode() >= 400 ? h.getErrorStream() : h.getInputStream();
      ByteArrayOutputStream b = new ByteArrayOutputStream();
      byte[] buf = new byte[8192];
      int n;
      while (in != null && (n = in.read(buf)) > 0) b.write(buf, 0, n);
      return new JSONObject(b.toString("UTF-8"));
    } finally { h.disconnect(); }
  }
}
