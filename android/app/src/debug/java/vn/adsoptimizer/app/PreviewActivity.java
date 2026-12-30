package vn.adsoptimizer.app;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import org.json.JSONArray;
import org.json.JSONObject;

/** Chỉ có trong bản debug: vẽ widget bằng số giả để chụp ảnh và thử luật thông báo. Không gọi mạng. */
public class PreviewActivity extends Activity {
  private static JSONObject demo(long n, long spend, long value, String err) throws Exception {
    long[] a = {5, 5, 4, 8, 6, 7, 5, n};
    JSONArray d = new JSONArray();
    for (int i = 0; i < 8; i++) d.put(new JSONObject().put("d", Ads.day(7 - i)).put("n", a[i]).put("s", i == 7 ? spend : a[i] * 72000).put("v", i == 7 ? value : a[i] * 389000));
    JSONObject j = new JSONObject().put("at", System.currentTimeMillis()).put("days", d);
    return err == null ? j : j.put("err", err);
  }
  private LinearLayout page;

  private void row(Object[]... cells) {
    float k = getResources().getDisplayMetrics().density;
    LinearLayout q = new LinearLayout(this);
    q.setPadding(0, 0, 0, 24);
    for (Object[] x : cells) {
      int w = (int) x[2], h = (int) x[3];
      float bw = w >= 250 ? 250 : 110, bh = h >= 250 && w >= 250 ? 250 : h >= 230 && w < 250 ? 230 : h >= 150 ? 150 : 90;
      FrameLayout f = new FrameLayout(this);
      View v = AdsWidget.build(this, (String) x[0], (JSONObject) x[1], bw, bh, 1, false).apply(this, f);
      f.addView(v);
      LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Math.round(w * k), Math.round(h * k));
      p.setMarginEnd(24);
      q.addView(f, p);
    }
    page.addView(q);
  }

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    page = new LinearLayout(this);
    page.setOrientation(LinearLayout.VERTICAL);
    page.setPadding(30, 90, 30, 30);
    page.setBackgroundColor(0xFF7A8AA0);
    try {
      if (getIntent().getIntExtra("page", 0) == 0) {
        row(new Object[]{"SL", demo(9, 520000, 3500000, null), 110, 110}, new Object[]{"SL", demo(9, 990000, 3500000, null), 165, 170});
        row(new Object[]{"SL", demo(9, 520000, 3500000, null), 340, 170});
        row(new Object[]{"GM", demo(12, 610000, 0, null), 165, 250}, new Object[]{"GD", demo(0, 180000, 0, null), 165, 170});
      } else {
        row(new Object[]{"SL", new JSONObject(), 110, 110}, new Object[]{"SL", new JSONObject().put("err", "Mở app để kết nối"), 165, 170});
        row(new Object[]{"GD", demo(1240, 161200000, 0, "Token hết hạn, mở app để đổi"), 340, 110});
        row(new Object[]{"SL", demo(126, 9100000, 49000000, null), 340, 260});
      }
      for (long[] t : new long[][]{{0, 100000}, {0, 150000}, {1, 140000}, {2, 260000}, {9, 640000}}) {
        String[] a = SyncJob.check(Ads.fig(new JSONObject(), "SL", demo(t[0], t[1], 0, null)), "đơn");
        Log.i("ADSTEST", t[0] + " đơn, chi " + t[1] + " => " + (a == null ? "không báo" : a[1] + " | " + a[2]));
      }
      for (String n : new String[]{"Gomie 1", "GD_New_TKQC_01", "Seleen.me", "TT 2", "AI x", "Khac"}) Log.i("ADSTEST", n + " => " + Ads.project(n, null));
    } catch (Exception e) { Log.e("ADSTEST", "lỗi", e); }
    setContentView(page);
  }
}
