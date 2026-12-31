package vn.adsoptimizer.app;

import android.app.Activity;
import android.app.NotificationManager;
import android.content.ContentValues;
import android.content.Context;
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
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;
import java.io.OutputStream;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Vỏ của app web: trang web cập nhật trên Vercel là app cập nhật theo. */
public class MainActivity extends Activity {
  static final String HOST = "metaadsminiapp.vercel.app", HOME = "https://" + HOST + "/";
  // Token và cài đặt mà app web đang dùng, chỉ lưu trong máy để widget đọc số.
  static final String READ = "(function(){try{var o={t:getToken(),ev:S.events,tg:S.targets,at:S.attribution,ex:excludedList(),vis:widgetProjects(),E:{},O:OBJECTIVE_EVENT};"
      + "for(var k in EVENTS)o.E[k]=EVENTS[k].types;try{o.tik=tikCfg();o.tikA=TIK_ACCOUNTS}catch(e){}return JSON.stringify(o)}catch(e){return ''}})()";
  // Tải file CSV và giữ màn hình sáng: WebView không tự làm được.
  static final String HOOK = "(function(){if(window.__ads)return;window.__ads=1;var c=HTMLAnchorElement.prototype.click;"
      + "HTMLAnchorElement.prototype.click=function(){var a=this;if(a.download&&a.href.indexOf('blob:')===0){fetch(a.href).then(function(r){return r.blob()}).then(function(b){"
      + "var f=new FileReader();f.onload=function(){AdsApp.save(a.download,f.result.split(',')[1])};f.readAsDataURL(b)});return}return c.call(a)};"
      + "try{Object.defineProperty(navigator,'wakeLock',{configurable:true,value:{request:function(){AdsApp.awake(true);"
      + "return Promise.resolve({release:function(){AdsApp.awake(false);return Promise.resolve()},addEventListener:function(){}})}}})}catch(e){}})()";
  private static final String BACK = "(function(){try{if(!document.getElementById('ov').classList.contains('hidden')){closeSheet();return 1}"
      + "if(currentTab!=='todo'){switchTab('todo');return 1}}catch(e){}return 0})()";

  private WebView web;
  private String project, task;
  private boolean ready, failed, touched, busy, skip;
  private String shown = "";      // bản trang web đang mở
  private long checked;
  private ValueCallback<Uri[]> picker;

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    if (b == null) take(getIntent());
    web = webView(this);
    web.setBackgroundColor(getColor(R.color.bg));
    FrameLayout root = new FrameLayout(this);
    root.setFitsSystemWindows(true);
    root.addView(web);
    setContentView(root);
    web.addJavascriptInterface(new Bridge(), "AdsApp");
    web.setOnTouchListener((v, e) -> { touched = true; return false; });
    web.setWebChromeClient(new WebChromeClient() {
      @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams q) {
        if (picker != null) picker.onReceiveValue(null);
        picker = cb;
        try { startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 5); return true; }
        catch (Exception e) { picker = null; toast("Máy không mở được trình chọn file"); return false; }
      }
    });
    web.setWebViewClient(new WebViewClient() {
      @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
        Uri u = r.getUrl();
        if (!r.isForMainFrame() || (HOST.equals(u.getHost()) && "https".equals(u.getScheme()))) return false;
        try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception e) { toast("Không mở được liên kết"); }
        return true;
      }
      @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) { return Shell.page(MainActivity.this, r); }
      @Override public void onPageStarted(WebView v, String u, Bitmap i) { ready = false; failed = false; busy = false; }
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
    shown = Shell.version(this);
    web.loadUrl(HOME);
    Wake.arm(this);
    if (Build.VERSION.SDK_INT >= 33 && b == null) requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
  }

  /** Mỗi lần quay lại app: có trang web mới thì đổi sang ngay, trừ khi đang chạy việc hoặc vừa mở từ thông báo. */
  @Override protected void onResume() {
    super.onResume();
    boolean from = skip;
    skip = false;
    if (ready) web.evaluateJavascript("try{AO_WIDGET.later()}catch(e){}", null);
    if (System.currentTimeMillis() - checked > 5 * 60000L) {
      checked = System.currentTimeMillis();
      touched = false;
      new Thread(() -> { Shell.refresh(this); runOnUiThread(() -> swap(from)); }).start();
    } else swap(from);
    Update.ask(this, getIntent().getBooleanExtra("update", false));
    getIntent().removeExtra("update");
  }
  private void swap(boolean from) {
    String v = Shell.version(this);
    if (isDestroyed() || v.isEmpty() || v.equals(shown)) return;
    if (shown.isEmpty() && ready) { shown = v; return; }   // lần đầu: trang vừa tải từ mạng đã là bản mới
    if (from || touched || busy) return;                    // đang dùng dở: để lần mở sau
    shown = v;
    web.loadUrl(HOME);
  }
  @Override protected void onActivityResult(int q, int r, Intent d) {
    if (q != 5 || picker == null) { super.onActivityResult(q, r, d); return; }
    picker.onReceiveValue(r == RESULT_OK && d != null && d.getData() != null ? new Uri[]{d.getData()} : null);
    picker = null;
  }

  /** WebView dùng chung cho màn hình chính và lần chạy ngầm của widget: cùng bộ nhớ, cùng token. */
  static WebView webView(Context c) {
    WebView w = new WebView(c);
    WebSettings s = w.getSettings();
    s.setJavaScriptEnabled(true);
    s.setDomStorageEnabled(true);
    s.setAllowFileAccess(false);
    s.setAllowContentAccess(false);
    return w;
  }
  private void take(Intent i) {
    project = i.getStringExtra("project");
    task = i.getStringExtra("task");
    skip = project != null;
    if (i.getIntExtra("note", 0) != 0) getSystemService(NotificationManager.class).cancel(i.getIntExtra("note", 0));
  }

  @Override protected void onNewIntent(Intent i) {
    super.onNewIntent(i);
    setIntent(i);
    if (i.getStringExtra("project") != null) { take(i); go(); }
  }

  static String goScript(String p, String task) {
    if (TikJob.KEY.equals(p)) return "try{AO_WIDGET.open('TIK','')}catch(e){}";
    for (String k : Ads.KEYS) if (k.equals(p)) return "try{AO_WIDGET.open('" + k + "'," + JSONObject.quote(task == null ? "" : task) + ")}catch(e){}";
    return "(function(){try{closeSheet();switchTab('set')}catch(e){}})()";
  }
  private void go() {
    if (!ready || project == null) return;
    String js = goScript(project, task);
    project = task = null;
    web.evaluateJavascript(js, null);
  }

  private void sync() {
    if (!ready) return;
    web.evaluateJavascript(READ, r -> {
      try {
        String j = String.valueOf(new JSONTokener(r).nextValue());
        if (new JSONObject(j).optString("t").length() < 20) return;
        snap();
        if (j.equals(Ads.prefs(this).getString("cfg", ""))) return;
        Ads.prefs(this).edit().putString("cfg", j).apply();
        TikJob.schedule(this);
        AdsWidget.keepIn(this, Ads.list(new JSONObject(j)));
        if (AdsWidget.ids(this).length > 0) SyncJob.once(this, 0);
      } catch (Exception e) { /* trang chưa sẵn sàng, lần sau đọc lại */ }
    });
  }
  /** Vừa xử lý xong trong app thì widget đổi theo ngay, không phải đợi lần chạy sau. */
  private void snap() {
    Set<String> ps = AdsWidget.projects(this);
    if (ps.isEmpty()) return;
    web.evaluateJavascript("(function(){var o={};" + new JSONArray(ps) + ".forEach(function(p){try{o[p]=AO_WIDGET.snapshot(p)}catch(e){}});return JSON.stringify(o)})()", r -> {
      try {
        JSONObject o = new JSONObject(String.valueOf(new JSONTokener(r).nextValue()));
        for (String p : ps) Ads.saveWeb(this, p, o.optJSONObject(p));
        AdsWidget.drawAll(this);
      } catch (Exception e) { /* chưa có dữ liệu thì thôi */ }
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
        busy = on;
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
      });
    }
    @JavascriptInterface public String later() { return Wake.takeLater(MainActivity.this); }
    // Mục Phiên bản trong Cài đặt
    @JavascriptInterface public int apk() { return Update.mine(MainActivity.this); }
    @JavascriptInterface public void update() { Update.install(MainActivity.this); }
    @JavascriptInterface public void refresh() {
      new Thread(() -> {
        Shell.refresh(MainActivity.this);
        runOnUiThread(() -> {
          String v = Shell.version(MainActivity.this);
          if (isDestroyed()) return;
          if (v.isEmpty() || v.equals(shown)) { web.evaluateJavascript("try{verFail()}catch(e){}", null); return; }
          shown = v;
          web.loadUrl(HOME);
        });
      }).start();
    }
    @JavascriptInterface public void save(String name, String data) {
      String done = "Không lưu được file";
      if (Build.VERSION.SDK_INT >= 29) try {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name.replaceAll("[\\\\/:*?\"<>|]", "_"));
        v.put(MediaStore.MediaColumns.MIME_TYPE, name.endsWith(".json") ? "application/json" : "text/csv");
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
