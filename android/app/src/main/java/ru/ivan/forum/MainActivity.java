package ru.ivan.forum;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Оболочка для веб-приложения Forum: показывает assets/index.html в WebView
 * и даёт странице мост ForumNative для загрузки RSS без CORS-прокси.
 */
public class MainActivity extends Activity {

    private static final String START_URL = "file:///android_asset/index.html";
    private static final int FILE_REQUEST = 1001;
    private static final int MAX_BYTES = 3 * 1024 * 1024;

    private WebView web;
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private ValueCallback<Uri[]> fileCallback;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        web.setBackgroundColor(0xFF08080D);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);          // localStorage: аккаунты, посты, кэш новостей
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowFileAccessFromFileURLs(true);
        s.setAllowUniversalAccessFromFileURLs(true); // запасной путь: fetch из file:// без CORS
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setTextZoom(100);
        s.setSupportMultipleWindows(false);

        web.addJavascriptInterface(new Bridge(), "ForumNative");

        web.setWebViewClient(new WebViewClient() {
            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleUrl(url);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleUrl(request.getUrl().toString());
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            // <input type="file"> — выбор фото для обложки
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("image/*");
                try {
                    startActivityForResult(Intent.createChooser(i, "Выбери фото"), FILE_REQUEST);
                } catch (ActivityNotFoundException e) {
                    fileCallback = null;
                    Toast.makeText(MainActivity.this, "Нет приложения для выбора фото", Toast.LENGTH_SHORT).show();
                    return false;
                }
                return true;
            }
        });

        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState);
        } else {
            web.loadUrl(START_URL);
        }
    }

    private boolean handleUrl(String url) {
        if (url == null) return false;
        if (url.startsWith("file:///android_asset/")) return false;
        openExternal(url);
        return true;
    }

    private void openExternal(String url) {
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Нет браузера для открытия ссылки", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == FILE_REQUEST) {
            if (fileCallback != null) {
                fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data));
                fileCallback = null;
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("(window.App && App.handleBack) ? App.handleBack() : false", value -> {
            if (!"true".equals(value)) finish();
        });
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        web.saveState(outState);
    }

    @Override
    protected void onPause() {
        super.onPause();
        web.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
    }

    @Override
    protected void onDestroy() {
        pool.shutdownNow();
        web.destroy();
        super.onDestroy();
    }

    /** Методы, доступные из JavaScript как window.ForumNative.* */
    private class Bridge {
        @JavascriptInterface
        public void fetchText(final String id, final String url) {
            pool.execute(() -> {
                boolean ok = false;
                int code = 0;
                String text;
                try {
                    Result r = download(url);
                    code = r.code;
                    ok = r.code >= 200 && r.code < 300;
                    text = ok ? r.body : "";
                } catch (Exception e) {
                    text = e.getClass().getSimpleName() + ": " + e.getMessage();
                }
                deliver(id, ok, code, text);
            });
        }

        @JavascriptInterface
        public void openExternal(final String url) {
            ui.post(() -> MainActivity.this.openExternal(url));
        }

        @JavascriptInterface
        public String version() {
            return "0.1";
        }
    }

    private void deliver(String id, boolean ok, int code, String text) {
        String js = "window.__forumNativeDone(" + JSONObject.quote(id) + "," + ok + "," + code + ","
                + JSONObject.quote(text == null ? "" : text).replace("\u2028", "\\u2028").replace("\u2029", "\\u2029") + ")";
        ui.post(() -> {
            if (web != null) web.evaluateJavascript(js, null);
        });
    }

    private static class Result {
        int code;
        String body;
    }

    private static Result download(String address) throws Exception {
        if (address == null || !(address.startsWith("https://") || address.startsWith("http://"))) {
            throw new IllegalArgumentException("bad url");
        }
        URL url = new URL(address);
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android " + Build.VERSION.RELEASE + ") ForumApp/0.1");
            c.setRequestProperty("Accept", "application/rss+xml, application/atom+xml, application/xml;q=0.9, text/xml;q=0.9, */*;q=0.8");
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new Exception("redirect without location");
                url = new URL(url, loc);   // в т.ч. переход http -> https
                continue;
            }
            Result r = new Result();
            r.code = code;
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            byte[] bytes = new byte[0];
            if (in != null) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                    if (out.size() > MAX_BYTES) break;
                }
                in.close();
                bytes = out.toByteArray();
            }
            r.body = new String(bytes, detectCharset(c.getContentType(), bytes));
            c.disconnect();
            return r;
        }
        throw new Exception("too many redirects");
    }

    private static Charset detectCharset(String contentType, byte[] bytes) {
        String name = null;
        if (contentType != null) {
            Matcher m = Pattern.compile("charset=([\\w.:-]+)", Pattern.CASE_INSENSITIVE).matcher(contentType);
            if (m.find()) name = m.group(1);
        }
        if (name == null) {
            String head = new String(bytes, 0, Math.min(bytes.length, 200), Charset.forName("ISO-8859-1"));
            Matcher m = Pattern.compile("encoding=[\"']([\\w.:-]+)[\"']", Pattern.CASE_INSENSITIVE).matcher(head);
            if (m.find()) name = m.group(1);
        }
        try {
            if (name != null) return Charset.forName(name);
        } catch (Exception ignored) { }
        return Charset.forName("UTF-8");
    }
}
