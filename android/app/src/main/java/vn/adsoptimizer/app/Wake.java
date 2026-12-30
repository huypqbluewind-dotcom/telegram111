package vn.adsoptimizer.app;

import android.app.AlarmManager;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

/** Các mốc đánh thức app: 8h sáng, khởi động máy, vừa cập nhật, nút "Để sau", kết quả cài đặt. Không mở cho app khác gọi. */
public class Wake extends BroadcastReceiver {
  static final String MORNING = "vn.adsoptimizer.app.MORNING", LATER = "vn.adsoptimizer.app.LATER", INSTALL = "vn.adsoptimizer.app.INSTALL";
  static final int AT = 8;

  static void toast(Context c, String s) { new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(c, s, Toast.LENGTH_LONG).show()); }

  /** Mốc 8h sáng (giờ Việt Nam) kế tiếp sau `now`. */
  static long next(long now) {
    long day = 86400000L, vn = 7 * 3600000L, t = (now + vn) / day * day - vn + AT * 3600000L;
    return t > now ? t : t + day;
  }
  static void arm(Context c) {
    AlarmManager m = c.getSystemService(AlarmManager.class);
    long at = next(System.currentTimeMillis());
    m.setWindow(AlarmManager.RTC_WAKEUP, at, 10 * 60000L, morning(c, 0));             // đúng giờ khi máy đang dùng
    m.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at + 60000L, morning(c, 1));      // dự phòng khi máy đang ngủ sâu
  }
  private static PendingIntent morning(Context c, int id) {
    return PendingIntent.getBroadcast(c, id, new Intent(c, Wake.class).setAction(MORNING), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
  }

  @Override public void onReceive(Context c, Intent i) {
    String a = String.valueOf(i.getAction());
    if (a.equals(MORNING)) {
      arm(c);
      if (SyncJob.reportDue(c)) SyncJob.morning(c);
    } else if (a.equals(LATER)) {
      c.getSystemService(NotificationManager.class).cancel(i.getIntExtra("id", 0));
      later(c, i.getStringExtra("keys"));
      SyncJob.once(c, 0);
    } else if (a.equals(INSTALL)) {
      int s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
      Log.i("AdsOptimizer", "cài đặt: " + s + " " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
      if (s == PackageInstaller.STATUS_PENDING_USER_ACTION) {
        Intent ask = i.getParcelableExtra(Intent.EXTRA_INTENT);
        if (ask != null) c.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      } else if (s != PackageInstaller.STATUS_SUCCESS && s != PackageInstaller.STATUS_FAILURE_ABORTED) toast(c, "Không cài được bản mới. Bạn tải lại từ link cũ nhé.");
    } else if (a.equals(Intent.ACTION_BOOT_COMPLETED) || a.equals(Intent.ACTION_MY_PACKAGE_REPLACED)) {
      arm(c);
      if (AdsWidget.ids(c).length > 0) { SyncJob.schedule(c); AdsWidget.drawAll(c); }
    }
  }

  /** Việc bấm "Để sau" được chuyển sang app web ở lần chạy kế tiếp. */
  static synchronized void later(Context c, String keys) {
    SharedPreferences s = Ads.prefs(c);
    s.edit().putString("later", (s.getString("later", "") + "\n" + keys).trim()).commit();
  }
  static synchronized String takeLater(Context c) {
    String k = Ads.prefs(c).getString("later", "");
    if (!k.isEmpty()) Ads.prefs(c).edit().remove("later").commit();
    return k;
  }
}
