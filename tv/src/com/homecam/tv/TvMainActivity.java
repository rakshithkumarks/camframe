package com.homecam.tv;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URL;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public class TvMainActivity extends Activity {
    private static final String PREFS = "homecam_tv_prefs";
    private static final String KEY_HUB_IP = "hub_ip";
    private static final String DEFAULT_HUB_IP = "192.168.1.10";

    private WebView webView;
    private TextView statusText;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean loaded = false;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#070B14"));

        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#070B14"));
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);
        ws.setCacheMode(WebSettings.LOAD_NO_CACHE);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);

        webView.setWebChromeClient(new WebChromeClient());
        webView.addJavascriptInterface(new TvMediaBridge(), "TvMedia");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                if (statusText != null) statusText.setVisibility(View.GONE);
                webView.setVisibility(View.VISIBLE);
            }
        });
        webView.setVisibility(View.INVISIBLE);

        statusText = new TextView(this);
        statusText.setText("Finding camframe hub on port 1984…");
        statusText.setTextColor(Color.parseColor("#F1F5F9"));
        statusText.setTextSize(22f);
        statusText.setGravity(Gravity.CENTER);

        root.addView(webView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        root.addView(statusText, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(root);
        root.post(this::hideSystemBars);

        findHubAndLoad();
    }

    private void findHubAndLoad() {
        new Thread(() -> {
            SharedPreferences p = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String cached = p.getString(KEY_HUB_IP, DEFAULT_HUB_IP);

            String hubIp = null;
            if (isHub(cached, 1200)) {
                hubIp = cached;
            } else if (!DEFAULT_HUB_IP.equals(cached) && isHub(DEFAULT_HUB_IP, 1200)) {
                hubIp = DEFAULT_HUB_IP;
            } else {
                hubIp = scanForHub();
            }

            if (hubIp != null) {
                p.edit().putString(KEY_HUB_IP, hubIp).apply();
                final String url = "http://" + hubIp + ":1984/";
                handler.post(() -> {
                    loaded = true;
                    statusText.setText("Opening " + url + " …");
                    webView.loadUrl(url);
                });
            } else {
                handler.post(() -> {
                    statusText.setText("Could not find camframe hub (port 1984).\nMake sure camframe is running on your tablet or server.\nRetrying in 5s…");
                    handler.postDelayed(this::findHubAndLoad, 5000);
                });
            }
        }).start();
    }

    private boolean isHub(String ip, int timeoutMs) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("http://" + ip + ":1984/api/streams").openConnection();
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            if (c.getResponseCode() != 200) return false;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
            String body = sb.toString().trim();
            return body.startsWith("{");
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private String getSubnetPrefix() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address) {
                        String ip = addr.getHostAddress();
                        if (ip != null && ip.startsWith("192.168.")) {
                            String[] parts = ip.split("\\.");
                            if (parts.length == 4) return parts[0] + "." + parts[1] + "." + parts[2];
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        return "192.168.1";
    }

    private String scanForHub() {
        String subnet = getSubnetPrefix();
        ExecutorService pool = Executors.newFixedThreadPool(24);
        try {
            List<Callable<String>> tasks = new ArrayList<>();
            for (int i = 1; i <= 254; i++) {
                final String ip = subnet + "." + i;
                tasks.add(() -> isHub(ip, 350) ? ip : null);
            }
            List<Future<String>> futures = pool.invokeAll(tasks, 12, TimeUnit.SECONDS);
            for (Future<String> f : futures) {
                try {
                    if (f.isDone() && !f.isCancelled()) {
                        String hit = f.get();
                        if (hit != null) return hit;
                    }
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {
        } finally {
            pool.shutdownNow();
        }
        return null;
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        // Quick remote shortcuts: DPAD_CENTER / PLAY_PAUSE reload, MENU jumps to Photo Frame
        if (keyCode == KeyEvent.KEYCODE_MENU && webView != null && loaded) {
            webView.evaluateJavascript("document.getElementById('tab-photos').click();", null);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE && webView != null && loaded) {
            webView.reload();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void hideSystemBars() {
        try {
            if (getWindow() == null || getWindow().peekDecorView() == null) return;
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController ctrl = getWindow().getInsetsController();
                if (ctrl != null) {
                    ctrl.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                    ctrl.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            } else {
                getWindow().getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                                | View.SYSTEM_UI_FLAG_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION);
            }
        } catch (Throwable ignored) {}
    }

    @Override
    protected void onResume() {
        super.onResume();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideSystemBars();
    }

    @Override
    protected void onDestroy() {
        if (webView != null) webView.destroy();
        super.onDestroy();
    }

    private class TvMediaBridge {
        @JavascriptInterface
        public void mediaControl(String action) {
            int code = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
            if ("next".equals(action)) code = KeyEvent.KEYCODE_MEDIA_NEXT;
            else if ("prev".equals(action)) code = KeyEvent.KEYCODE_MEDIA_PREVIOUS;
            else if ("pause".equals(action)) code = KeyEvent.KEYCODE_MEDIA_PAUSE;
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            long now = SystemClock.uptimeMillis();
            am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0));
            am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0));
        }

        @JavascriptInterface
        public void openMusicApp(String app) {
            String pkg = "spotify".equals(app) ? "com.spotify.music"
                    : "amazon".equals(app) ? "com.amazon.mp3"
                    : "ytmusic".equals(app) ? "com.google.android.apps.youtube.music" : null;
            if (pkg == null) return;
            final String label = "spotify".equals(app) ? "Spotify"
                    : "amazon".equals(app) ? "Amazon Music" : "YouTube Music";
            Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(launch);
            } else {
                handler.post(() -> Toast.makeText(
                        TvMainActivity.this, label + " is not installed on this TV.", Toast.LENGTH_SHORT).show());
            }
        }
    }
}
