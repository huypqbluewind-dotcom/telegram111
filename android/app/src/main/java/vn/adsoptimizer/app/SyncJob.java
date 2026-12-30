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
import org.json.JSONObject;

/** Chạy khoảng 30 phút một lần khi có ít nhất một widget: tải số, vẽ lại widget, xét thông báo. */
public class SyncJob extends JobService {
  private static final int LOOP = 1, ONCE = 2;

  private static JobInfo.Builder job(Context c, int id) {
    return new JobInfo.Builder(id, new ComponentName(c, SyncJob.class)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
  }
  static void schedule(Context c) {
    JobScheduler s = c.getSystemService(JobScheduler.class);
    if (s.getPendingJob(LOOP) == null) s.schedule(job(c, LOOP).setPeriodic(30 * 60000L).setPersisted(true).build());
  }
  static void once(Context c) { c.getSystemService(JobScheduler.class).schedule(job(c, ONCE).build()); }
  static void cancel(Context c) { c.getSystemService(JobScheduler.class).cancel(LOOP); }

  @Override public boolean onStartJob(JobParameters q) {
    new Thread(() -> {
      try {
        for (String p : AdsWidget.projects(this)) {
          JSONObject d = Ads.load(this, p);
          if (!d.has("err")) alert(this, p, d);
          else if (d.optString("err").startsWith("Token")) tokenAlert(this);
        }
        AdsWidget.drawAll(this);
      } finally { jobFinished(q, false); }
    }).start();
    return true;
  }
  @Override public boolean onStopJob(JobParameters q) { return false; }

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
    String[] a = check(Ads.fig(cfg, p, d), Ads.unit(cfg, p));
    if (a != null && firstToday(c, "n_" + p + "_" + a[0])) post(c, (p + a[0]).hashCode(), Ads.name(p) + ": " + a[1], a[2], p);
  }
  private static void tokenAlert(Context c) {
    if (firstToday(c, "n_token")) post(c, 7, "Widget không lấy được số", "Kiểm tra lại token Meta trong Cài đặt của app.", "");
  }
  private static void post(Context c, int id, String title, String text, String p) {
    NotificationManager m = c.getSystemService(NotificationManager.class);
    m.createNotificationChannel(new NotificationChannel("ads", "Cảnh báo quảng cáo", NotificationManager.IMPORTANCE_DEFAULT));
    m.notify(id, new Notification.Builder(c, "ads").setSmallIcon(R.drawable.ic_note).setColor(0xFF2563EB).setContentTitle(title).setContentText(text)
        .setStyle(new Notification.BigTextStyle().bigText(text)).setAutoCancel(true).setContentIntent(AdsWidget.open(c, p)).build());
  }
}
