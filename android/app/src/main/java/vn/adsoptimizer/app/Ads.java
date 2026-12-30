package vn.adsoptimizer.app;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONObject;

/** Lấy số từ Meta bằng token đã lưu trong app. Chỉ đọc, không gửi lệnh nào. Cách đếm giống app web. */
final class Ads {
  static final String[] KEYS = {"SL", "GM", "GD", "AI", "TT"};
  private static final String GRAPH = "https://graph.facebook.com/v23.0/";
  private static final Object LOCK = new Object();

  static SharedPreferences prefs(Context c) { return c.getSharedPreferences("ads", Context.MODE_PRIVATE); }

  static String name(String p) {
    switch (p) {
      case "SL": return "Seleen";
      case "GM": return "Gomie";
      case "GD": return "Growdemy";
      case "AI": return "Dự án AI";
      default: return "Dự án TT";
    }
  }

  static JSONObject cfg(Context c) {
    try { return new JSONObject(prefs(c).getString("cfg", "{}")); } catch (Exception e) { return new JSONObject(); }
  }

  /** Các dự án được chọn cho widget trong Cài đặt của app. */
  static java.util.List<String> list(JSONObject cfg) {
    java.util.List<String> l = new java.util.ArrayList<>();
    JSONArray vis = cfg.optJSONArray("vis");
    for (int i = 0; vis != null && i < vis.length(); i++) if (java.util.Arrays.asList(KEYS).contains(vis.optString(i))) l.add(vis.optString(i));
    if (l.isEmpty()) l = java.util.Arrays.asList(KEYS);
    return l;
  }
  static String next(JSONObject cfg, String p) {
    java.util.List<String> l = list(cfg);
    return l.get((l.indexOf(p) + 1) % l.size());
  }
  static String event(JSONObject cfg, String p) {
    JSONObject ev = cfg.optJSONObject("ev");
    String d = p.equals("SL") ? "purchase" : p.equals("GM") ? "messages" : "complete_registration";
    return ev == null ? d : ev.optString(p, d);
  }

  static String unit(JSONObject cfg, String p) {
    String e = event(cfg, p);
    return e.equals("purchase") ? "đơn" : e.equals("messages") ? "mess" : "lead";
  }

  /** Số đã lưu của một dự án: {at, err, days:[{d,s,n,v} x 8, cũ đến mới]} */
  static JSONObject data(Context c, String p) {
    try { return new JSONObject(prefs(c).getString("d_" + p, "{}")); } catch (Exception e) { return new JSONObject(); }
  }

  /** Việc cần làm do app web tính (AO_WIDGET.snapshot). Rỗng khi chưa có hoặc là của hôm trước. */
  static JSONObject todo(Context c, String p) {
    try {
      JSONObject t = new JSONObject(prefs(c).getString("t_" + p, "{}"));
      return t.optString("day").equals(day(0)) ? t : new JSONObject();
    } catch (Exception e) { return new JSONObject(); }
  }
  /** Lưu kết quả từ app web: cả việc cần làm lẫn số liệu, để widget và app luôn cùng một số. */
  static boolean saveWeb(Context c, String p, JSONObject t) {
    if (t == null || !t.has("tasks") || !t.has("days")) return false;
    try { save(c, p, new JSONObject().put("at", t.optLong("at")).put("days", t.getJSONArray("days"))); } catch (Exception e) { return false; }
    prefs(c).edit().putString("t_" + p, t.toString()).apply();
    return true;
  }

  static String day(int ago) {
    SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
    f.setTimeZone(TimeZone.getTimeZone("GMT+7"));
    return f.format(new Date(System.currentTimeMillis() - ago * 86400000L));
  }

  static int testHour = -1;   // chỉ bản thử đặt giá trị này
  static int hour() { return testHour >= 0 ? testHour : (int) ((System.currentTimeMillis() / 3600000L + 7) % 24); }

  /** Cùng thứ tự với projectOf() trong index.html. */
  static String project(String n, JSONArray ex) {
    if (ex != null) for (int i = 0; i < ex.length(); i++) if (!ex.optString(i).isEmpty() && n.contains(ex.optString(i))) return null;
    if (n.toLowerCase(Locale.ROOT).contains("gomie")) return "GM";
    if (n.contains("GD") || n.contains("Growdemy")) return "GD";
    if (n.contains("Seleen") || n.contains("SL_")) return "SL";
    if (n.contains("TT")) return "TT";
    if (n.contains("AI")) return "AI";
    return null;
  }

  static final class MetaError extends Exception {
    final int code;
    MetaError(int code, String m) { super(m); this.code = code; }
  }

  private static JSONObject get(String path, String token, String... q) throws Exception {
    StringBuilder u = new StringBuilder(GRAPH).append(path).append('?');
    for (int i = 0; i < q.length; i += 2) {
      if (q[i + 1].isEmpty()) continue;
      u.append(q[i]).append('=').append(URLEncoder.encode(q[i + 1], "UTF-8")).append('&');
    }
    HttpURLConnection h = (HttpURLConnection) new URL(u.toString()).openConnection();
    h.setConnectTimeout(15000);
    h.setReadTimeout(25000);
    h.setRequestProperty("Authorization", "Bearer " + token);
    try {
      InputStream in = h.getResponseCode() >= 400 ? h.getErrorStream() : h.getInputStream();
      ByteArrayOutputStream b = new ByteArrayOutputStream();
      byte[] buf = new byte[8192];
      int n;
      while (in != null && (n = in.read(buf)) > 0) b.write(buf, 0, n);
      JSONObject j = new JSONObject(b.toString("UTF-8")), e = j.optJSONObject("error");
      if (e != null) throw new MetaError(e.optInt("code"), e.optString("message"));
      return j;
    } finally { h.disconnect(); }
  }

  private static double pick(JSONArray acts, JSONArray types, String at) {
    if (acts == null || types == null) return 0;
    for (int t = 0; t < types.length(); t++) for (int i = 0; i < acts.length(); i++) {
      JSONObject a = acts.optJSONObject(i);
      if (a != null && a.optString("action_type").equals(types.optString(t))) return a.optDouble(at, a.optDouble("value", 0));
    }
    return 0;
  }

  /** Tải một dự án và lưu lại. Lỗi thì giữ số cũ, chỉ ghi err. */
  static JSONObject load(Context c, String p) {
    synchronized (LOCK) {
      JSONObject old = data(c, p);
      String err;
      try {
        JSONObject cfg = cfg(c);
        String token = cfg.optString("t");
        if (token.length() < 20) err = "Mở app để kết nối";
        else {
          long wait = prefs(c).getLong("pause", 0) - System.currentTimeMillis();
          if (wait > 0) throw new MetaError(17, "đang nghỉ");
          JSONObject fresh = fetch(cfg, token, p, accounts(c, token));
          if (fresh != null) return save(c, p, fresh);
          err = "Token không thấy tài khoản";
        }
      } catch (MetaError e) {
        // Meta báo quá nhiều lượt gọi: nghỉ 1 giờ rồi mới gọi lại
        if (limited(e.code) && prefs(c).getLong("pause", 0) < System.currentTimeMillis()) prefs(c).edit().putLong("pause", System.currentTimeMillis() + 3600000L).apply();
        err = e.code == 190 ? "Token hết hạn, mở app để đổi" : "Meta đang bận, thử lại sau";
      } catch (Exception e) {
        err = "Chưa kết nối được mạng";
      }
      try { old.put("err", err); } catch (Exception e) { /* giữ số cũ */ }
      return save(c, p, old);
    }
  }

  static boolean limited(int code) { return code == 4 || code == 17 || code == 32 || code == 613 || (code >= 80000 && code <= 80014); }

  /** [{id, name}]. Nhớ trong 12 giờ để đỡ lượt gọi; đổi token thì tải lại. */
  private static JSONArray accounts(Context c, String token) throws Exception {
    SharedPreferences s = prefs(c);
    String key = String.valueOf(token.hashCode());
    if (key.equals(s.getString("accs_key", "")) && System.currentTimeMillis() - s.getLong("accs_at", 0) < 12 * 3600000L) return new JSONArray(s.getString("accs", "[]"));
    JSONArray out = new JSONArray();
    String next = "";
    do {
      JSONObject r = get("me/adaccounts", token, "fields", "id,name", "limit", "200", "after", next);
      JSONArray list = r.optJSONArray("data");
      for (int i = 0; list != null && i < list.length(); i++) out.put(list.getJSONObject(i));
      next = cursor(r);
    } while (!next.isEmpty());
    s.edit().putString("accs", out.toString()).putString("accs_key", key).putLong("accs_at", System.currentTimeMillis()).apply();
    return out;
  }

  private static JSONObject fetch(JSONObject cfg, String token, String p, JSONArray list) throws Exception {
    String at = cfg.optString("at", "default"), ev = event(cfg, p);
    boolean std = at.equals("default");
    JSONObject types = cfg.optJSONObject("E"), byGoal = cfg.optJSONObject("O");
    if (types == null) types = new JSONObject();
    String[] days = new String[8];
    double[][] v = new double[8][3];
    for (int i = 0; i < 8; i++) days[i] = day(7 - i);
    String range = new JSONObject().put("since", days[0]).put("until", days[7]).toString();
    int found = 0;
      for (int i = 0; i < list.length(); i++) {
        JSONObject a = list.getJSONObject(i);
        if (!p.equals(project(a.optString("name"), cfg.optJSONArray("ex")))) continue;
        found++;
        String after = "";
        do {
          JSONObject r = get(a.getString("id") + "/insights", token, "level", "campaign", "time_increment", "1", "limit", "500",
              "fields", "campaign_id,objective,spend,actions,action_values", "time_range", range,
              std ? "use_unified_attribution_setting" : "action_attribution_windows", std ? "true" : new JSONArray().put(at).toString(), "after", after);
          JSONArray rows = r.optJSONArray("data");
          for (int k = 0; rows != null && k < rows.length(); k++) {
            JSONObject x = rows.getJSONObject(k);
            int d = java.util.Arrays.asList(days).indexOf(x.optString("date_start"));
            if (d < 0) continue;
            String e = ev.equals("purchase") || ev.equals("messages") || byGoal == null ? ev : byGoal.optString(x.optString("objective"), ev);
            v[d][0] += x.optDouble("spend", 0);
            v[d][1] += pick(x.optJSONArray("actions"), types.optJSONArray(e), at);
            v[d][2] += pick(x.optJSONArray("action_values"), types.optJSONArray("purchase"), at);
          }
          after = cursor(r);
        } while (!after.isEmpty());
      }
    if (found == 0) return null;
    JSONArray out = new JSONArray();
    for (int i = 0; i < 8; i++) out.put(new JSONObject().put("d", days[i]).put("s", Math.round(v[i][0])).put("n", Math.round(v[i][1])).put("v", Math.round(v[i][2])));
    return new JSONObject().put("at", System.currentTimeMillis()).put("days", out);
  }

  private static String cursor(JSONObject r) {
    JSONObject pg = r.optJSONObject("paging");
    if (pg == null || !pg.has("next")) return "";
    JSONObject cur = pg.optJSONObject("cursors");
    return cur == null ? "" : cur.optString("after");
  }

  private static JSONObject save(Context c, String p, JSONObject j) {
    prefs(c).edit().putString("d_" + p, j.toString()).apply();
    return j;
  }

  /** Số hôm nay so với 7 ngày trước. ref: mục tiêu đặt trong app; không có thì giá trung bình 7 ngày (từ 3 kết quả). */
  static final class Fig {
    boolean ok, today, target;
    String day = "";
    long s, n, v;
    double cost, ref, avgN;
    long[] ns = new long[0];
    String[] ds = new String[0];
  }

  static Fig fig(JSONObject cfg, String p, JSONObject data, JSONObject todo) {
    Fig f = new Fig();
    JSONArray days = data.optJSONArray("days");
    if (days == null || days.length() == 0) return f;
    int k = days.length();
    JSONObject t = days.optJSONObject(k - 1);
    f.ok = true;
    f.day = t.optString("d");
    f.today = f.day.equals(day(0));
    f.s = t.optLong("s");
    f.n = t.optLong("n");
    f.v = t.optLong("v");
    f.cost = f.n > 0 ? (double) f.s / f.n : 0;
    double s = 0, n = 0;
    f.ns = new long[Math.min(7, k)];
    f.ds = new String[f.ns.length];
    for (int i = 0; i < k; i++) {
      JSONObject x = days.optJSONObject(i);
      if (i < k - 1) { s += x.optDouble("s"); n += x.optDouble("n"); }
      int z = i - (k - f.ns.length);
      if (z >= 0) { f.ns[z] = x.optLong("n"); f.ds[z] = x.optString("d"); }
    }
    f.avgN = k > 1 ? n / (k - 1) : 0;
    JSONObject tg = cfg.optJSONObject("tg");
    double set = tg == null ? 0 : tg.optDouble(p, 0);
    f.target = set > 0;
    f.ref = f.target ? set : n >= 3 ? s / n : 0;
    if (todo.optDouble("ref", 0) > 0) { f.ref = todo.optDouble("ref"); f.target = todo.optBoolean("target"); }
    return f;
  }

  static String full(long v) { return new DecimalFormat("#,##0", new DecimalFormatSymbols(new Locale("vi", "VN"))).format(v) + "đ"; }
  static String num(double v) { return new DecimalFormat("#,##0.#", new DecimalFormatSymbols(new Locale("vi", "VN"))).format(v); }
  static String money(double v) { return v >= 999.5e6 ? num(v / 1e9) + " tỷ" : v >= 999500 ? num(v / 1e6) + "tr" : Math.round(v / 1000) + "k"; }
}
