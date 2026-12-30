package vn.adsoptimizer.app;

import android.content.Context;
import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Bản lưu của trang web trong máy: mở app là hiện ngay, bản mới tải ngầm rồi thay vào. */
final class Shell {
  private static File file(Context c) { return new File(c.getFilesDir(), "app.html"); }
  static String version(Context c) { return file(c).exists() ? Ads.prefs(c).getString("web_tag", "") : ""; }

  /** Trả trang chính từ bản lưu; script của Telegram thì bỏ qua vì app không chạy trong Telegram. */
  static WebResourceResponse page(Context c, WebResourceRequest r) {
    Uri u = r.getUrl();
    if ("telegram.org".equals(u.getHost())) return new WebResourceResponse("text/javascript", "UTF-8", new ByteArrayInputStream(new byte[0]));
    if (!r.isForMainFrame() || !"GET".equals(r.getMethod()) || !MainActivity.HOST.equals(u.getHost()) || !"/".equals(u.getPath())) return null;
    try { return file(c).exists() ? new WebResourceResponse("text/html", "UTF-8", new FileInputStream(file(c))) : null; } catch (Exception e) { return null; }
  }

  /** Hỏi máy chủ có bản mới không (thường chỉ tốn vài trăm byte). true khi vừa lưu bản mới. */
  static synchronized boolean refresh(Context c) {
    HttpURLConnection h = null;
    try {
      h = (HttpURLConnection) new URL(MainActivity.HOME).openConnection();
      h.setConnectTimeout(10000);
      h.setReadTimeout(20000);
      if (!version(c).isEmpty()) h.setRequestProperty("If-None-Match", version(c));
      if (h.getResponseCode() != 200) return false;
      String tag = h.getHeaderField("ETag");
      byte[] b = bytes(h.getInputStream());
      if (tag == null || !good(b) || tag.equals(version(c))) return false;
      File t = new File(c.getFilesDir(), "app.tmp");
      try (FileOutputStream o = new FileOutputStream(t)) { o.write(b); }
      if (!t.renameTo(file(c))) return false;
      Ads.prefs(c).edit().putString("web_tag", tag).commit();
      return true;
    } catch (Exception e) { return false; } finally { if (h != null) h.disconnect(); }
  }
  /** Chỉ nhận trang đầy đủ, không nhận trang lỗi hay trang tải dở. */
  static boolean good(byte[] b) throws Exception {
    if (b.length < 200000) return false;
    return new String(b, "UTF-8").contains("window.AO_WIDGET") && new String(b, b.length - 300, 300, "UTF-8").trim().endsWith("</html>");
  }
  static byte[] bytes(InputStream in) throws Exception {
    ByteArrayOutputStream o = new ByteArrayOutputStream();
    byte[] buf = new byte[16384];
    int n;
    while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
    return o.toByteArray();
  }
}
