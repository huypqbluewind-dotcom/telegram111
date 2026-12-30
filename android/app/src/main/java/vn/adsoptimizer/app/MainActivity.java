package vn.adsoptimizer.app;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;
import java.io.OutputStream;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Vỏ của app web: trang web cập nhật trên Vercel là app cập nhật theo. */
public class MainActivity extends Activity {
  private static final String HOST = "metaadsminiapp.vercel.app", HOME = "https://" + HOST + "/";
  // Token và cài đặt mà app web đang dùng, chỉ lưu trong máy để widget đọc số.
  static final String READ = "(function(){try{var o={t:getToken(),ev:S.events,tg:S.targets,at:S.attribution,ex:excludedList(),E:{},O:OBJECTIVE_EVENT};"
      + "for(var k in EVENTS)o.E[k]=EVENTS[k].types;return JSON.stringify(o)}catch(e){return ''}})()";
  // Tải file CSV và giữ màn hình sáng: WebView không tự làm được.
  static final String HOOK = "(function(){if(window.__ads)return;window.__ads=1;var c=HTMLAnchorElement.prototype.click;"
      + "HTMLAnchorElement.prototype.click=function(){var a=this;if(a.download&&a.href.indexOf('blob:')===0){fetch(a.href).then(function(r){return r.blob()}).then(function(b){"
      + "var f=new FileReader();f.onload=function(){AdsApp.save(a.download,f.result.split(',')[1])};f.readAsDataURL(b)});return}return c.call(a)};"
      + "try{Object.defineProperty(navigator,'wakeLock',{configurable:true,value:{request:function(){AdsApp.awake(true);"
      + "return Promise.resolve({release:function(){AdsApp.awake(false);return Promise.resolve()},addEventListener:function(){}})}}})}catch(e){}})()";
  private static final String BACK = "(function(){try{if(!document.getElementById('ov').classList.contains('hidden')){closeSheet();return 1}"
      + "if(currentTab!=='todo'){switchTab('todo');return 1}}catch(e){}return 0})()";

  private WebView web;
  private String project;
  private boolean ready, failed;

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    project = getIntent().getStringExtra("project");
    web = new WebView(this);
    web.setBackgroundColor(getColor(R.color.bg));
    FrameLayout root = new FrameLayout(this);
    root.setFitsSystemWindows(true);
    root.addView(web);
    setContentView(root);
    WebSettings s = web.getSettings();
    s.setJavaScriptEnabled(true);
    s.setDomStorageEnabled(true);
    s.setAllowFileAccess(false);
    s.setAllowContentAccess(false);
    web.addJavascriptInterface(new Bridge(), "AdsApp");
    web.setWebChromeClient(new WebChromeClient());
    web.setWebViewClient(new WebViewClient() {
      @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
        Uri u = r.getUrl();
        if (!r.isForMainFrame() || (HOST.equals(u.getHost()) && "https".equals(u.getScheme()))) return false;
        try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception e) { toast("Không mở được liên kết"); }
        return true;
      }
      @Override public void onPageStarted(WebView v, String u, Bitmap i) { ready = false; failed = false; }
      @Override public void onPageFinished(WebView v, String u) {
        if (failed || u == null || !u.startsWith(HOME)) return;
        ready = true;
        web.evaluateJavascript(HOOK, null);
        go();
        web.postDelayed(MainActivity.this::sync, 1500);
      }
      @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
        if (!r.isForMainFrame()) return;
        failed = true;
        v.loadDataWithBaseURL(null, "<meta name=viewport content='width=device-width'><style>body{font:16px sans-serif;text-align:center;padding:38vh 24px 0;color:#0F172A}"
            + "a{color:#3B82F6;font-weight:bold}@media(prefers-color-scheme:dark){body{background:#131C2E;color:#F1F5F9}}</style><b style='font-size:20px'>Không có mạng</b>"
            + "<p>Kiểm tra kết nối rồi thử lại.</p><a href='" + HOME + "'>Thử lại</a>", "text/html", "UTF-8", null);
      }
    });
    web.loadUrl(HOME);
  }

  @Override protected void onNewIntent(Intent i) {
    super.onNewIntent(i);
    setIntent(i);
    if (i.getStringExtra("project") != null) { project = i.getStringExtra("project"); go(); }
  }

  static String goScript(String p) {
    for (String k : Ads.KEYS) if (k.equals(p)) return "(function(){try{closeSheet();if(currentProject!=='" + k + "'){var b=document.querySelector('#projSeg button[data-proj=\"" + k + "\"]');if(b)b.click()}switchTab('todo')}catch(e){}})()";
    return "(function(){try{closeSheet();switchTab('set')}catch(e){}})()";
  }
  private void go() {
    if (!ready || project == null) return;
    String js = goScript(project);
    project = null;
    web.evaluateJavascript(js, null);
  }

  private void sync() {
    if (!ready) return;
    web.evaluateJavascript(READ, r -> {
      try {
        String j = String.valueOf(new JSONTokener(r).nextValue());
        if (new JSONObject(j).optString("t").length() < 20 || j.equals(Ads.prefs(this).getString("cfg", ""))) return;
        Ads.prefs(this).edit().putString("cfg", j).apply();
        if (AdsWidget.ids(this).length > 0) SyncJob.once(this);
      } catch (Exception e) { /* trang chưa sẵn sàng, lần sau đọc lại */ }
    });
  }
  @Override protected void onPause() { sync(); super.onPause(); }

  @Override public void onBackPressed() {
    if (!ready) { super.onBackPressed(); return; }
    web.evaluateJavascript(BACK, r -> { if (!"1".equals(r)) moveTaskToBack(true); });
  }
  private void toast(String t) { Toast.makeText(this, t, Toast.LENGTH_LONG).show(); }

  private final class Bridge {
    @JavascriptInterface public void awake(boolean on) {
      runOnUiThread(() -> {
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
      });
    }
    @JavascriptInterface public void save(String name, String data) {
      String done = "Không lưu được file";
      if (Build.VERSION.SDK_INT >= 29) try {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name.replaceAll("[\\\\/:*?\"<>|]", "_"));
        v.put(MediaStore.MediaColumns.MIME_TYPE, "text/csv");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
        Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        try (OutputStream o = getContentResolver().openOutputStream(u)) { o.write(Base64.decode(data, Base64.DEFAULT)); }
        done = "Đã lưu vào thư mục Download";
      } catch (Exception e) { /* báo lỗi bên dưới */ }
      String t = done;
      runOnUiThread(() -> toast(t));
    }
  }
}
