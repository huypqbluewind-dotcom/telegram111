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
  private static JSONObject todo(int n, String unit, int pct) throws Exception {
    String[][] a = {{"kill", "Tắt", "281226_LINGS_CVS_HUYPQ_AOKHOAC02", "240k · chưa có " + unit}, {"kill", "Tắt", "Váy đỏ - Broad 25-45", "3 ngày: 210k · 3 " + unit},
        {"cut", "Giảm 50%", "Set len 05 - Remarketing", "Giá 198k · 2 " + unit}, {"scale", "Tăng 20%", "Áo len cổ lọ - Broad", "Giá 0,7× mục tiêu · 4 " + unit}, {"scale", "Tăng 20%", "Chân váy 11", "Giá 0,6× mục tiêu · 3 " + unit}};
    JSONArray l = new JSONArray();
    for (int i = 0; i < n; i++) l.put(new JSONObject().put("k", "k" + i).put("t", a[i][0]).put("a", a[i][1]).put("n", a[i][2]).put("s", a[i][3]));
    return new JSONObject().put("day", Ads.day(0)).put("unit", unit).put("tasks", l).put("count", n).put("watch", 0).put("pct", pct).put("exp", 97).put("tiles", new JSONArray(n == 0 ? "[0,0,0,2]" : "[1,0,0,9]")).put("waste", n == 0 ? 0 : 38000).put("spend", "1.064.991đ").put("budgetText", "960k").put("best", new JSONObject().put("n", "Áo len cổ lọ - Broad").put("r", 4).put("c", 62000)).put("kpi", kpi());
  }
  private static JSONArray kpi() throws Exception {
    JSONArray l = new JSONArray();
    for (String[] x : new String[][]{{"Lượt mua", "8", "TB 10,1/ngày", ""}, {"CPR", "133.124đ", "▲ 23% · MT 108k", "warn"}, {"CTR link", "1,89%", "7N: 1,97%", ""}, {"CPM", "28k", "7N: 26k", ""}, {"Click → Mua", "1,12%", "715 click", ""}, {"Doanh thu từ QC", "3,89tr", "ROAS 3,7", ""}})
      l.put(new JSONObject().put("l", x[0]).put("v", x[1]).put("s", x[2]).put("c", x[3]));
    return l;
  }
  private boolean skin;
  /** Hình nền giả nhiều mảng sáng tối, để xem chữ có đọc được trên nền kính không. */
  private static final class Wall extends android.graphics.drawable.Drawable {
    @Override public void draw(android.graphics.Canvas g) {
      android.graphics.Paint q = new android.graphics.Paint(1);
      g.drawColor(0xFF8C7C69);
      int[] cs = {0xFF1B1B22, 0xFFE0A21B, 0xFF7FB3F0, 0xFFB3261E, 0xFFF4E3C0, 0xFF3A2C22, 0xFFA8977F};
      java.util.Random r = new java.util.Random(4);
      for (int i = 0; i < 90; i++) { q.setColor(cs[i % cs.length]); g.drawCircle(r.nextInt(1100), r.nextInt(2400), 30 + r.nextInt(110), q); }
    }
    @Override public void setAlpha(int a) {}
    @Override public void setColorFilter(android.graphics.ColorFilter f) {}
    @Override public int getOpacity() { return android.graphics.PixelFormat.OPAQUE; }
  }
  private LinearLayout page;

  private void row(Object[]... cells) {
    float k = getResources().getDisplayMetrics().density;
    LinearLayout q = new LinearLayout(this);
    q.setPadding(0, 0, 0, 24);
    for (Object[] x : cells) {
      int w = (int) x[2], h = (int) x[3];
      int bw = 110, bh = 90;
      for (int[] z : AdsWidget.SIZES) if (z[0] <= w && z[1] <= h && z[0] * z[1] >= bw * bh) { bw = z[0]; bh = z[1]; }
      FrameLayout f = new FrameLayout(this);
      View v = AdsWidget.build(this, (String) x[0], (JSONObject) x[1], (JSONObject) x[4], bw, bh, 1, false, skin).apply(this, f);
      f.addView(v);
      LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Math.round(w * k), Math.round(h * k));
      p.setMarginEnd(24);
      q.addView(f, p);
    }
    page.addView(q);
  }

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    if (getIntent().getBooleanExtra("install", false)) { Update.install(this); return; }
    if (getIntent().getBooleanExtra("job", false)) { TestJob.start(getApplicationContext()); finish(); return; }
    if (getIntent().getBooleanExtra("result", false)) {
      JSONObject t = Ads.todo(this, "SL"), d = Ads.data(this, "SL");
      Log.i("ADSTEST", "hôm qua: " + SyncJob.line("SL", d, t, Ads.cfg(this)) + " | yt=" + t.opt("yt") + " | đã gửi báo cáo=" + Ads.prefs(this).getString("report", "chưa"));
      java.text.SimpleDateFormat z = new java.text.SimpleDateFormat("dd HH:mm");
      z.setTimeZone(java.util.TimeZone.getTimeZone("GMT+7"));
      long base = 1798650000000L;   // 31/12/2026 00:00 giờ VN
      Log.i("ADSTEST", "mốc sáng: " + z.format(Wake.next(base)) + ", " + z.format(Wake.next(base + 9 * 3600000L)));
      Wake.later(this, "k1"); Wake.later(this, "k2\nk3");
      Log.i("ADSTEST", "để sau: " + Wake.takeLater(this).replace("\n", ",") + " rồi rỗng=" + Wake.takeLater(this).isEmpty());
      new Thread(() -> {
        try {
          java.net.HttpURLConnection h = (java.net.HttpURLConnection) new java.net.URL(MainActivity.HOME).openConnection();
          int code = h.getResponseCode();
          byte[] x = Shell.bytes(code >= 400 ? h.getErrorStream() : h.getInputStream());
          Log.i("ADSTEST", "vercel: mã " + code + ", có ETag=" + h.getHeaderField("ETag") + ", " + x.length + " byte, hợp lệ=" + Shell.good(x));
          h = (java.net.HttpURLConnection) new java.net.URL(MainActivity.HOME + "pbi-data.js").openConnection();
          Log.i("ADSTEST", "vercel pbi: mã " + h.getResponseCode() + ", " + h.getContentType() + ", " + Shell.bytes(h.getInputStream()).length + " byte");
        } catch (Exception e) { Log.i("ADSTEST", "vercel lỗi " + e); }
        boolean one = Shell.refresh(this), two = Shell.refresh(this);
        Log.i("ADSTEST", "bản lưu web: đã có=" + !Shell.version(this).isEmpty() + ", lần 1=" + one + ", lần 2=" + two + ", số bản mới nhất=" + Update.latest(this, 0) + ", của mình=" + Update.mine(this) + ", tên thử=" + Update.number("Ads Optimizer Android 1.0.20"));
        runOnUiThread(() -> Wake.arm(this));
      }).start();
      Log.i("ADSTEST", "CHẠY NGẦM: việc=" + t.optJSONArray("tasks") + " ngân sách=" + t.opt("pct") + " err=" + d.opt("err") + " hôm nay=" + (d.optJSONArray("days") == null ? null : d.optJSONArray("days").opt(7)) + " đã báo=" + Ads.prefs(this).getString("seen_SL", "").replace("\n", " "));
      finish();
      return;
    }
    page = new LinearLayout(this);
    page.setOrientation(LinearLayout.VERTICAL);
    page.setPadding(30, 90, 30, 30);
    page.setBackground(new Wall());
    try {
      JSONObject sl = todo(5, "đơn", 111), one = todo(1, "đơn", 78), calm = todo(0, "đơn", 64), gm = todo(3, "mess", 91), none = new JSONObject();
      JSONObject d = demo(8, 1024000, 3890000, null);
      d = demo(8, 1064991, 3890000, null);
      if (getIntent().getIntExtra("page", 0) == 0) {
        row(new Object[]{"SL", d, 350, 162, sl});
        row(new Object[]{"SL", d, 350, 240, sl});
        row(new Object[]{"SL", d, 350, 305, sl});
      } else {
        row(new Object[]{"SL", d, 110, 95, sl}, new Object[]{"SL", d, 220, 162, sl});
        row(new Object[]{"SL", d, 260, 95, sl});
        row(new Object[]{"SL", d, 260, 158, calm});
        row(new Object[]{"SL", d, 350, 162, none});
        skin = true;
        row(new Object[]{"SL", d, 350, 162, sl});
        skin = false;
        row(new Object[]{"GD", demo(0, 180000, 0, "Token hết hạn, mở app để đổi"), 350, 162, none});
        row(new Object[]{"SL", none, 165, 162, none}, new Object[]{"GM", demo(12, 310000, 0, null), 165, 162, gm});
      }
      JSONObject cv = new JSONObject().put("vis", new JSONArray("[\"SL\",\"GM\"]"));
      Log.i("ADSTEST", "xoay: SL>" + Ads.next(cv, "SL") + " GM>" + Ads.next(cv, "GM") + " TT>" + Ads.next(cv, "TT") + " rỗng TT>" + Ads.next(new JSONObject(), "TT"));
      String[] nt = SyncJob.fresh(sl, new java.util.HashSet<>(java.util.Arrays.asList("k1")));
      Log.i("ADSTEST", "thông báo: " + nt[0] + " | " + nt[1].replace("\n", " / ") + " | mở: " + nt[3]);
      Log.i("ADSTEST", "đã báo hết: " + (SyncJob.fresh(one, new java.util.HashSet<>(java.util.Arrays.asList("k0"))) == null));
      for (long[] t : new long[][]{{0, 100000}, {0, 150000}, {1, 140000}, {2, 260000}, {9, 640000}}) {
        String[] a = SyncJob.check(Ads.fig(new JSONObject(), "SL", demo(t[0], t[1], 0, null), none), "đơn");
        Log.i("ADSTEST", t[0] + " đơn, chi " + t[1] + " => " + (a == null ? "không báo" : a[1] + " | " + a[2]));
      }
      for (String n : new String[]{"Gomie 1", "GD_New_TKQC_01", "Seleen.me", "TT 2", "AI x", "Khac"}) Log.i("ADSTEST", n + " => " + Ads.project(n, null));
    } catch (Exception e) { Log.e("ADSTEST", "lỗi", e); }
    setContentView(page);
  }
}
