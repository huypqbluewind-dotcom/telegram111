package vn.adsoptimizer.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.widget.Toast;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;

/** Tự báo khi có APK mới trên GitHub và cài đè. Android tự từ chối nếu không đúng khoá ký. */
final class Update {
  private static final String REPO = "huypqbluewind-dotcom/telegram111";
  static final String APK = "https://github.com/" + REPO + "/releases/download/android/AdsOptimizer.apk";

  static int mine(Context c) {
    try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode; } catch (Exception e) { return Integer.MAX_VALUE; }
  }
  static int number(String name) {
    Matcher m = Pattern.compile("(\\d+)\\s*$").matcher(name);
    return m.find() ? Integer.parseInt(m.group(1)) : 0;
  }
  /** Số bản mới nhất, 0 nếu chưa hỏi được. Hỏi lại sau mỗi `gap` mili giây. */
  static int latest(Context c, long gap) {
    SharedPreferences s = Ads.prefs(c);
    if (System.currentTimeMillis() - s.getLong("up_at", 0) < gap) return s.getInt("up_new", 0);
    HttpURLConnection h = null;
    try {
      h = (HttpURLConnection) new URL("https://api.github.com/repos/" + REPO + "/releases/tags/android").openConnection();
      h.setConnectTimeout(10000);
      h.setReadTimeout(15000);
      if (h.getResponseCode() != 200) return 0;
      int n = number(new JSONObject(new String(Shell.bytes(h.getInputStream()), "UTF-8")).optString("name"));
      s.edit().putLong("up_at", System.currentTimeMillis()).putInt("up_new", n).apply();
      return n;
    } catch (Exception e) { return 0; } finally { if (h != null) h.disconnect(); }
  }

  /** Từ lần chạy ngầm: mỗi bản chỉ báo một lần. */
  static void notifyOnce(Context c) {
    int n = latest(c, 6 * 3600000L);
    SharedPreferences s = Ads.prefs(c);
    if (n <= mine(c) || n == s.getInt("up_told", 0) || Ads.hour() < 7 || Ads.hour() >= 23) return;
    s.edit().putInt("up_told", n).apply();
    Note.update(c, n);
  }
  /** Khi mở app: hỏi một lần mỗi ngày cho mỗi bản, hoặc ngay khi bấm từ thông báo. */
  static void ask(Activity a, boolean now) {
    new Thread(() -> {
      int n = latest(a, now ? 0 : 3600000L);
      String key = n + "|" + Ads.day(0);
      if (n <= mine(a) || (!now && key.equals(Ads.prefs(a).getString("up_ask", "")))) return;
      a.runOnUiThread(() -> {
        if (a.isFinishing() || a.isDestroyed()) return;
        Ads.prefs(a).edit().putString("up_ask", key).apply();
        new AlertDialog.Builder(a).setTitle("Có bản mới 1.0." + n).setMessage("Bạn đang dùng bản 1.0." + mine(a) + ". Cài đè lên bản cũ, không mất token hay cài đặt.")
            .setPositiveButton("Cập nhật", (d, w) -> install(a)).setNegativeButton("Để sau", null).show();
      });
    }).start();
  }
  static void install(Context a) {
    Context c = a.getApplicationContext();
    Toast.makeText(c, "Đang tải bản mới…", Toast.LENGTH_SHORT).show();
    new Thread(() -> {
      HttpURLConnection h = null;
      try {
        h = (HttpURLConnection) new URL(APK).openConnection();
        h.setConnectTimeout(15000);
        h.setReadTimeout(60000);
        byte[] b = Shell.bytes(h.getInputStream());
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams q = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        q.setAppPackageName(c.getPackageName());
        int id = pi.createSession(q);
        try (PackageInstaller.Session s = pi.openSession(id)) {
          try (OutputStream o = s.openWrite("app", 0, b.length)) { o.write(b); s.fsync(o); }
          Intent i = new Intent(c, Wake.class).setAction(Wake.INSTALL);
          s.commit(PendingIntent.getBroadcast(c, id, i, PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0)).getIntentSender());
        }
      } catch (Exception e) { Wake.toast(c, "Chưa tải được bản mới, thử lại sau"); } finally { if (h != null) h.disconnect(); }
    }).start();
  }
}
