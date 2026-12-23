package kz.nefshum.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Full-screen WebView with nefshum. Audio keeps playing when the app goes to the background. */
public class MainActivity extends Activity {
    static final String APP_URL = "https://nezerteam.github.io/shum/";
    static MainActivity current;
    WebView web;
    boolean pageReady = false;
    String pendingLink;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        current = this;
        web = new MusicWebView(this);
        web.setBackgroundColor(Color.parseColor("#131418"));
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);   // tracks may start on their own, no double taps
        s.setSupportMultipleWindows(false);
        s.setUserAgentString(s.getUserAgentString() + " nefshum-android");
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);

        web.addJavascriptInterface(new Bridge(), "NefAndroid");
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (!request.isForMainFrame()) return false;
                String url = request.getUrl().toString();
                if (url.startsWith(APP_URL)) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception ignored) { }
                return true;   // links to SoundCloud etc. open in the browser
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                pageReady = url != null && url.startsWith(APP_URL);
                if (pageReady && pendingLink != null) { String l = pendingLink; pendingLink = null; addLink(l); }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) { pageReady = false; view.loadDataWithBaseURL(null, OFFLINE, "text/html", "utf-8", null); }
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                web = null;          // the system took the page's memory: start it again instead of crashing
                recreate();
                return true;
            }
        });

        web.loadUrl(APP_URL);
        handleShare(getIntent());

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleShare(intent);
    }

    @Override protected void onStart() { super.onStart(); hidden(false); }
    @Override protected void onStop() { hidden(true); super.onStop(); }

    void hidden(boolean v) {
        if (web != null && pageReady) web.evaluateJavascript("window.nef&&nef.hidden&&nef.hidden(" + v + ")", null);
    }

    /** "Share" from the SoundCloud app: the link goes straight into the collection. */
    void handleShare(Intent intent) {
        if (intent == null || !Intent.ACTION_SEND.equals(intent.getAction())) return;
        String text = intent.getStringExtra(Intent.EXTRA_TEXT);
        intent.setAction(Intent.ACTION_MAIN);
        Matcher m = Pattern.compile("https?://[^\\s]*soundcloud\\.com/[^\\s]+").matcher(text == null ? "" : text);
        if (!m.find()) return;
        final String link = m.group();
        new Thread(() -> { final String full = expand(link); runOnUiThread(() -> { if (pageReady) addLink(full); else pendingLink = full; }); }).start();
    }

    void addLink(String url) {
        if (web != null) web.evaluateJavascript("window.nef&&nef.add&&nef.add(" + JSONObject.quote(url) + ")", null);
    }

    /** The SoundCloud app shares short on.soundcloud.com links; the player needs the full address. */
    static String expand(String url) {
        try {
            for (int i = 0; i < 5 && url.contains("//on.soundcloud.com/"); i++) {
                HttpURLConnection c = (HttpURLConnection) new URL(url.replace("http://", "https://")).openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(8000); c.setReadTimeout(8000);
                String next = c.getHeaderField("Location");
                c.disconnect();
                if (next == null || !next.startsWith("http")) break;
                url = next;
            }
        } catch (Exception ignored) { }
        int q = url.indexOf('?');
        return q > 0 ? url.substring(0, q) : url;
    }

    // No web.onPause() here on purpose: the music must keep going in the background.

    @Override
    public void onBackPressed() {
        if (web == null || !pageReady) { moveTaskToBack(true); return; }
        web.evaluateJavascript("!!(window.nef&&nef.back&&nef.back())", r -> { if (!"true".equals(r)) moveTaskToBack(true); });
    }

    @Override
    protected void onDestroy() {
        if (current == this) current = null;
        stopService(new Intent(this, PlaybackService.class));
        if (web != null) web.destroy();
        super.onDestroy();
    }

    /** Runs a command in the page (next / prev / toggle from the notification or lock screen). */
    static void command(String name) {
        MainActivity a = current;
        if (a == null || a.web == null) return;
        a.runOnUiThread(() -> { if (a.web != null) a.web.evaluateJavascript(
                "window.nef&&window.nef." + name + "&&window.nef." + name + "()", null); });
    }

    static void seek(long ms) {
        MainActivity a = current;
        if (a == null || a.web == null) return;
        a.runOnUiThread(() -> { if (a.web != null) a.web.evaluateJavascript("window.nef&&nef.seek&&nef.seek(" + ms + ")", null); });
    }

    /** Android tells a page it is hidden when the screen locks, and then its timers almost stop. Music needs them. */
    static class MusicWebView extends WebView {
        MusicWebView(android.content.Context c) { super(c); }
        @Override protected void onWindowVisibilityChanged(int visibility) {
            if (visibility != View.GONE) super.onWindowVisibilityChanged(View.VISIBLE);
        }
    }

    static final String OFFLINE = "<!doctype html><meta name=viewport content='width=device-width,initial-scale=1'>"
            + "<body style='margin:0;height:100vh;display:grid;place-content:center;justify-items:center;gap:18px;background:#131418;color:#ebebe7;font:600 17px sans-serif;text-align:center'>"
            + "<div>Нет интернета.<br><span style='opacity:.6;font-weight:400;font-size:15px'>Музыка играет только с сетью.</span></div>"
            + "<a href='" + APP_URL + "' style='background:#ebebe7;color:#050506;padding:14px 24px;border-radius:99px;text-decoration:none'>Попробовать снова</a>";

    /** The page reports what is playing. */
    class Bridge {
        @JavascriptInterface
        public void state(String title, String artist, boolean playing, String art) {
            runOnUiThread(() -> PlaybackService.update(MainActivity.this, title, artist, playing, art));
        }

        @JavascriptInterface
        public void progress(double pos, double dur, boolean playing) {
            runOnUiThread(() -> { if (PlaybackService.instance != null) PlaybackService.instance.progress((long) pos, (long) dur); });
        }
    }
}
