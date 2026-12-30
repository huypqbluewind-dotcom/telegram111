package vn.adsoptimizer.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;

/** Các thông báo. Mỗi loại một kênh để tắt riêng được trong cài đặt Android. */
final class Note {
  private static NotificationManager manager(Context c) { return c.getSystemService(NotificationManager.class); }
  private static Notification.Builder base(Context c, String channel, String label, String title, String text, PendingIntent tap) {
    manager(c).createNotificationChannel(new NotificationChannel(channel, label, NotificationManager.IMPORTANCE_DEFAULT));
    return new Notification.Builder(c, channel).setSmallIcon(R.drawable.ic_note).setColor(0xFF2563EB).setContentTitle(title).setContentText(text.replace("\n", " · "))
        .setStyle(new Notification.BigTextStyle().bigText(text)).setAutoCancel(true).setContentIntent(tap);
  }
  private static Notification.Action action(Context c, String label, PendingIntent p) { return new Notification.Action.Builder(Icon.createWithResource(c, R.drawable.ic_note), label, p).build(); }

  static void alert(Context c, int id, String title, String text, String p) {
    manager(c).notify(id, base(c, "ads", "Cảnh báo quảng cáo", title, text, AdsWidget.open(c, p, "")).build());
  }
  /** keys: khoá các việc, mỗi dòng một khoá. Một việc thì mở thẳng bảng xác nhận, nhiều việc thì mở danh sách. */
  static void tasks(Context c, String p, String title, String text, String keys) {
    int id = ("task" + p).hashCode();
    PendingIntent go = AdsWidget.open(c, p, keys.contains("\n") ? "" : keys, id);
    Intent later = new Intent(c, Wake.class).setAction(Wake.LATER).putExtra("keys", keys).putExtra("id", id);
    manager(c).notify(id, base(c, "ads", "Cảnh báo quảng cáo", title, text, go).addAction(action(c, "Xử lý", go))
        .addAction(action(c, "Để sau", PendingIntent.getBroadcast(c, id, later, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE))).build());
  }
  static void morning(Context c, String title, String text, String p) {
    manager(c).notify(8, base(c, "morning", "Báo cáo buổi sáng", title, text, AdsWidget.open(c, p, "yesterday")).build());
  }
  static void update(Context c, int n) {
    Intent i = new Intent(c, MainActivity.class).setAction("update").putExtra("update", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    manager(c).notify(9, base(c, "update", "Bản app mới", "Ads Optimizer có bản mới 1.0." + n, "Bấm để cập nhật, không mất token hay cài đặt.",
        PendingIntent.getActivity(c, 9, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)).build());
  }
}
