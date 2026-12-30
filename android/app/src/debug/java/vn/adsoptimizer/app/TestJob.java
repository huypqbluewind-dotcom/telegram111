package vn.adsoptimizer.app;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.net.Uri;
import android.util.Log;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** Chỉ có trong bản debug: chạy ngầm đúng như thật, nhưng trang web lấy từ file kèm theo và Meta là giả. */
public class TestJob extends SyncJob {
  static void start(Context c) {
    try { Ads.prefs(c).edit().clear().putString("cfg", new JSONObject().put("t", "token-gia-de-thu-0123456789").put("vis", new JSONArray().put("SL").put("GM")).toString()).commit(); } catch (Exception e) { return; }
    c.getSystemService(JobScheduler.class).schedule(new JobInfo.Builder(9, new ComponentName(c, TestJob.class)).setMinimumLatency(4000).setOverrideDeadline(5000).build());
  }
  @Override Set<String> watched() { return Collections.singleton("SL"); }
  @Override Set<String> projects() { Ads.testHour = 9; return Collections.singleton("SL"); }

  @Override WebResourceResponse intercept(WebResourceRequest r) {
    Uri u = r.getUrl();
    try {
      if (MainActivity.HOST.equals(u.getHost())) return reply("text/html", getAssets().open("index.html"));
      if (!"graph.facebook.com".equals(u.getHost())) return reply("text/plain", new ByteArrayInputStream(new byte[0]));
      if (!r.getMethod().equals("GET")) Log.e("ADSTEST", "CÓ LỆNH GHI: " + u.getPath());
      return reply("application/json", new ByteArrayInputStream(new JSONObject().put("data", meta(u)).toString().getBytes("UTF-8")));
    } catch (Exception e) { Log.e("ADSTEST", "giả lỗi", e); return null; }
  }
  private static WebResourceResponse reply(String type, InputStream in) {
    Map<String, String> h = new HashMap<>();
    h.put("Access-Control-Allow-Origin", "*");
    return new WebResourceResponse(type, "UTF-8", 200, "OK", h, in);
  }
  private static JSONArray meta(Uri u) throws Exception {
    JSONArray a = new JSONArray();
    String p = u.getPath();
    if (p.endsWith("/adaccounts")) a.put(new JSONObject().put("id", "act_1").put("name", "Seleen thu").put("account_status", 1).put("currency", "VND").put("timezone_name", "Asia/Ho_Chi_Minh"));
    else if (p.endsWith("/adsets")) for (int i = 1; i <= 3; i++) a.put(new JSONObject().put("id", "s" + i).put("name", "Nhom thu " + i).put("daily_budget", "300000").put("campaign", new JSONObject().put("id", "c1").put("name", "CD thu")));
    else if (p.endsWith("/insights") && "adset".equals(u.getQueryParameter("level")) && u.getQueryParameter("time_range") != null) {
      JSONObject t = new JSONObject(u.getQueryParameter("time_range"));
      for (int d = 0; d < 15; d++) {
        String day = Ads.day(d);
        if (day.compareTo(t.getString("since")) < 0 || day.compareTo(t.getString("until")) > 0) continue;
        for (int i = 1; i <= 3; i++) {
          int buys = i == 1 ? 0 : i == 2 ? 4 : d == 0 ? 1 : 3;   // nhóm 1 không ra đơn, nhóm 2 rẻ, nhóm 3 hôm nay đắt
          a.put(new JSONObject().put("adset_id", "s" + i).put("adset_name", "Nhom thu " + i).put("campaign_id", "c1").put("campaign_name", "CD thu").put("date_start", day).put("spend", "290000").put("impressions", "9000").put("clicks", "200").put("inline_link_clicks", "120")
              .put("actions", new JSONArray().put(new JSONObject().put("action_type", "omni_purchase").put("value", String.valueOf(buys)))).put("action_values", new JSONArray().put(new JSONObject().put("action_type", "omni_purchase").put("value", String.valueOf(buys * 400000)))));
        }
      }
    }
    return a;
  }
}
