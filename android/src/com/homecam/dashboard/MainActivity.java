package com.homecam.dashboard;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

public class MainActivity extends Activity {
    private static final int REQ_OPEN_FOLDER = 201;
    private static final String TAG = "HomeCamHD";

    private FrameLayout rootLayout;
    private WebView webView;
    private TextView splashText;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean loaded = false;

    // Native hardware-accelerated HD player (bypasses WebView H.265 limitations)
    private FrameLayout hdOverlay;
    private TextureView hdTextureView;
    private Surface hdRenderSurface;
    private TextView hdStatusText;
    private TextView hdTitleText;
    private Button hdMuteBtn;
    private MediaPlayer hdPlayer;
    private boolean hdMuted = true;
    private String[] hdCandidates;
    private int hdCandidateIdx = 0;
    private boolean hdActive = false;
    private boolean hdHasVideo = false;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 101);
        }

        Intent svc = new Intent(this, Go2RtcService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(svc);
        } else {
            startService(svc);
        }

        preloadPhotosAsync();

        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.parseColor("#070B14"));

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
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                if (splashText != null) splashText.setVisibility(View.GONE);
                webView.setVisibility(View.VISIBLE);
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (uri != null && "127.0.0.1".equals(uri.getHost()) && uri.getPath() != null
                        && uri.getPath().startsWith("/local-photo/")) {
                    try {
                        int idx = Integer.parseInt(uri.getPath().substring("/local-photo/".length()));
                        Uri docUri;
                        String mime;
                        synchronized (PhotoLibrary.localUris) {
                            if (idx < 0 || idx >= PhotoLibrary.localUris.size()) {
                                return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", null, null);
                            }
                            docUri = PhotoLibrary.localUris.get(idx);
                            mime = PhotoLibrary.localMimes.get(idx);
                        }
                        InputStream is = getContentResolver().openInputStream(docUri);
                        if (is != null) return new WebResourceResponse(mime, null, is);
                    } catch (Exception e) {
                        Log.w("HomeCamPhotos", "Local photo serve failed: " + e.getMessage());
                    }
                    return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", null, null);
                }
                return super.shouldInterceptRequest(view, request);
            }
        });
        webView.addJavascriptInterface(new Bridge(), "AndroidApp");
        webView.setVisibility(View.INVISIBLE);

        splashText = new TextView(this);
        splashText.setText("Starting Home Hub…");
        splashText.setTextColor(Color.parseColor("#F1F5F9"));
        splashText.setTextSize(20f);
        splashText.setGravity(Gravity.CENTER);

        rootLayout.addView(webView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        rootLayout.addView(splashText, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        buildHdOverlay(rootLayout);
        setContentView(rootLayout);
        rootLayout.post(this::hideSystemBars);

        waitForServerAndLoad(0);
    }

    private void preloadPhotosAsync() {
        new Thread(() -> {
            SharedPreferences p = getSharedPreferences(CameraRegistry.PREFS, Context.MODE_PRIVATE);
            String folder = p.getString(PhotoLibrary.KEY_FOLDER_URI, "");
            if (folder != null && !folder.isEmpty()) PhotoLibrary.loadLocalFolder(MainActivity.this, folder);
            String gUrl = p.getString(PhotoLibrary.KEY_GPHOTOS_URL, "");
            if (gUrl != null && !gUrl.isEmpty()) PhotoLibrary.loadGooglePhotosAlbum(gUrl);
            notifyJs("window.onPhotosUpdated && window.onPhotosUpdated();");
        }, "photo-loader").start();
    }

    private void notifyJs(String script) {
        handler.post(() -> {
            if (webView != null && loaded) webView.evaluateJavascript(script, null);
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_OPEN_FOLDER && resultCode == RESULT_OK && data != null) {
            Uri treeUri = data.getData();
            if (treeUri != null) {
                try {
                    getContentResolver().takePersistableUriPermission(treeUri, data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception ignored) {}
                SharedPreferences p = getSharedPreferences(CameraRegistry.PREFS, Context.MODE_PRIVATE);
                p.edit().putString(PhotoLibrary.KEY_FOLDER_URI, treeUri.toString())
                        .putString(PhotoLibrary.KEY_PHOTO_SOURCE, "local").apply();
                new Thread(() -> {
                    PhotoLibrary.loadLocalFolder(MainActivity.this, treeUri.toString());
                    notifyJs("window.onPhotosUpdated && window.onPhotosUpdated();");
                }).start();
            }
        }
        hideSystemBars();
    }

    private void waitForServerAndLoad(int attempt) {
        if (loaded || isFinishing()) return;
        new Thread(() -> {
            boolean ready = false;
            try {
                HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:1984/api/streams").openConnection();
                c.setConnectTimeout(600);
                c.setReadTimeout(600);
                ready = (c.getResponseCode() == 200);
                c.disconnect();
            } catch (Exception ignored) {}

            final boolean ok = ready;
            handler.post(() -> {
                if (loaded || isFinishing()) return;
                if (ok) {
                    loaded = true;
                    webView.loadUrl("http://127.0.0.1:1984/");
                } else if (attempt < 40) {
                    splashText.setText("Starting Home Hub… (" + (attempt + 1) + ")");
                    handler.postDelayed(() -> waitForServerAndLoad(attempt + 1), 400);
                } else {
                    splashText.setText("Could not start embedded go2rtc server.\nRestart app to retry.");
                }
            });
        }).start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideSystemBars();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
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
                                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
            }
        } catch (Throwable ignored) {}
    }

    private void buildHdOverlay(FrameLayout parent) {
        hdOverlay = new FrameLayout(this);
        hdOverlay.setBackgroundColor(Color.BLACK);
        hdOverlay.setVisibility(View.GONE);
        hdOverlay.setClickable(true);

        hdTextureView = new TextureView(this);
        hdOverlay.addView(hdTextureView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        hdTextureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture st, int width, int height) {
                hdRenderSurface = new Surface(st);
                if (hdActive && hdCandidates != null && hdPlayer == null) {
                    handler.postDelayed(() -> startHdAttempt(hdCandidateIdx), 350);
                }
            }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {}
            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                releaseHdPlayer();
                if (hdRenderSurface != null) { hdRenderSurface.release(); hdRenderSurface = null; }
                return true;
            }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture st) {}
        });

        hdStatusText = new TextView(this);
        hdStatusText.setTextColor(Color.parseColor("#F1F5F9"));
        hdStatusText.setTextSize(18f);
        hdStatusText.setGravity(Gravity.CENTER);
        hdOverlay.addView(hdStatusText, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(28, 18, 28, 18);
        topBar.setBackgroundColor(Color.parseColor("#AA070B14"));

        hdTitleText = new TextView(this);
        hdTitleText.setText("HD Live");
        hdTitleText.setTextColor(Color.parseColor("#F1F5F9"));
        hdTitleText.setTextSize(16f);
        topBar.addView(hdTitleText, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        hdMuteBtn = new Button(this);
        hdMuteBtn.setText("Muted");
        hdMuteBtn.setTextColor(Color.parseColor("#F1F5F9"));
        hdMuteBtn.setBackgroundColor(Color.parseColor("#334155"));
        hdMuteBtn.setAllCaps(false);
        hdMuteBtn.setPadding(24, 10, 24, 10);
        hdMuteBtn.setOnClickListener(v -> {
            hdMuted = !hdMuted;
            hdMuteBtn.setText(hdMuted ? "Muted" : "Audio");
            if (hdPlayer != null) {
                float vol = hdMuted ? 0f : 1f;
                try { hdPlayer.setVolume(vol, vol); } catch (Exception ignored) {}
            }
        });
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        btnLp.rightMargin = 16;
        topBar.addView(hdMuteBtn, btnLp);

        Button closeBtn = new Button(this);
        closeBtn.setText("✕ Back");
        closeBtn.setTextColor(Color.parseColor("#E0F2FE"));
        closeBtn.setBackgroundColor(Color.parseColor("#0284C7"));
        closeBtn.setAllCaps(false);
        closeBtn.setPadding(28, 10, 28, 10);
        closeBtn.setOnClickListener(v -> closeNativeHd());
        topBar.addView(closeBtn);

        hdOverlay.addView(topBar, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP));
        parent.addView(hdOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
    }

    private void openNativeHd(String title, String[] urls) {
        handler.post(() -> {
            releaseHdPlayer();
            hdActive = true;
            hdCandidates = urls;
            hdCandidateIdx = 0;
            hdMuted = true;
            hdMuteBtn.setText("Muted");
            hdTitleText.setText(title + " • Connecting…");
            hdStatusText.setText("Opening hardware HD stream…");
            hdStatusText.setVisibility(View.VISIBLE);
            hdOverlay.setVisibility(View.VISIBLE);
            if (hdTextureView.isAvailable()) {
                if (hdRenderSurface == null) hdRenderSurface = new Surface(hdTextureView.getSurfaceTexture());
                handler.postDelayed(() -> startHdAttempt(0), 650);
            }
        });
    }

    private void startHdAttempt(int idx) {
        if (!hdActive || hdCandidates == null) return;
        if (idx >= hdCandidates.length) {
            hdStatusText.setText("HD stream unavailable on this device.\nTap 'Back' to return to dashboard.");
            hdStatusText.setVisibility(View.VISIBLE);
            return;
        }
        releaseHdPlayer();
        hdCandidateIdx = idx;
        hdHasVideo = false;
        String url = hdCandidates[idx];
        hdStatusText.setText("Connecting HD (" + (idx + 1) + "/" + hdCandidates.length + ")…");
        hdStatusText.setVisibility(View.VISIBLE);
        try {
            MediaPlayer mp = new MediaPlayer();
            hdPlayer = mp;
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .setUsage(AudioAttributes.USAGE_MEDIA).build());
            mp.setSurface(hdRenderSurface);
            mp.setDataSource(url);
            mp.setOnVideoSizeChangedListener((p, w, h) -> {
                if (!hdActive || hdPlayer != p || w <= 0 || h <= 0) return;
                hdHasVideo = true;
                fitSurface(w, h);
                hdStatusText.setVisibility(View.GONE);
                hdTitleText.setText("LIVE • " + w + "×" + h + " (Hardware)");
            });
            mp.setOnPreparedListener(p -> {
                if (!hdActive || hdPlayer != p) return;
                int vw = p.getVideoWidth(), vh = p.getVideoHeight();
                p.setVolume(hdMuted ? 0f : 1f, hdMuted ? 0f : 1f);
                p.start();
                if (vw > 0 && vh > 0) {
                    hdHasVideo = true;
                    fitSurface(vw, vh);
                    hdStatusText.setVisibility(View.GONE);
                    hdTitleText.setText("LIVE • " + vw + "×" + vh + " (Hardware)");
                } else {
                    handler.postDelayed(() -> {
                        if (hdActive && hdPlayer == p && !hdHasVideo) startHdAttempt(idx + 1);
                    }, 4000);
                }
            });
            mp.setOnErrorListener((p, what, extra) -> {
                if (hdActive && hdPlayer == p) handler.postDelayed(() -> startHdAttempt(idx + 1), 400);
                return true;
            });
            mp.prepareAsync();
        } catch (Exception e) {
            handler.postDelayed(() -> startHdAttempt(idx + 1), 400);
        }
    }

    private void fitSurface(int videoW, int videoH) {
        if (hdOverlay == null || hdTextureView == null) return;
        int pw = hdOverlay.getWidth(), ph = hdOverlay.getHeight();
        if (pw <= 0 || ph <= 0) return;
        float videoAspect = (float) videoW / videoH;
        float screenAspect = (float) pw / ph;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) hdTextureView.getLayoutParams();
        if (videoAspect > screenAspect) { lp.width = pw; lp.height = Math.round(pw / videoAspect); }
        else { lp.height = ph; lp.width = Math.round(ph * videoAspect); }
        lp.gravity = Gravity.CENTER;
        hdTextureView.setLayoutParams(lp);
    }

    private void releaseHdPlayer() {
        if (hdPlayer != null) {
            try { hdPlayer.reset(); } catch (Exception ignored) {}
            try { hdPlayer.release(); } catch (Exception ignored) {}
            hdPlayer = null;
        }
    }

    private void closeNativeHd() {
        handler.post(() -> {
            hdActive = false;
            releaseHdPlayer();
            hdOverlay.setVisibility(View.GONE);
            notifyJs("window.onNativeHdClosed && window.onNativeHdClosed();");
        });
    }

    @Override
    public void onBackPressed() {
        if (hdActive) closeNativeHd();
    }

    @Override
    protected void onDestroy() {
        releaseHdPlayer();
        if (webView != null) webView.destroy();
        super.onDestroy();
    }

    private class Bridge {
        @JavascriptInterface
        public boolean isAndroidApp() { return true; }

        @JavascriptInterface
        public String getCamerasJson() { return CameraRegistry.getCamerasPublicJson(MainActivity.this); }

        @JavascriptInterface
        public void scanCameras(boolean addNew) {
            new Thread(() -> {
                CameraRegistry.scanAndSync(MainActivity.this, addNew);
                notifyJs("window.onCamerasUpdated && window.onCamerasUpdated();");
            }).start();
        }

        @JavascriptInterface
        public void saveCameraJson(String json) {
            new Thread(() -> {
                try {
                    CameraRegistry.upsertCamera(MainActivity.this, new JSONObject(json));
                } catch (Exception e) {
                    Log.e(TAG, "saveCameraJson failed: " + e.getMessage());
                }
                notifyJs("window.onCamerasUpdated && window.onCamerasUpdated();");
            }).start();
        }

        @JavascriptInterface
        public void deleteCamera(String id) {
            new Thread(() -> {
                CameraRegistry.deleteCamera(MainActivity.this, id);
                notifyJs("window.onCamerasUpdated && window.onCamerasUpdated();");
            }).start();
        }

        @JavascriptInterface
        public void openNativeHdCamera(String id, String title, boolean hasHd) {
            String stream = hasHd ? (id + "_hd") : id;
            openNativeHd(title, new String[]{
                    "http://127.0.0.1:1984/api/stream.m3u8?src=" + stream,
                    "http://127.0.0.1:1984/api/stream.ts?src=" + stream,
                    "http://127.0.0.1:1984/api/stream.mp4?src=" + stream
            });
        }

        @JavascriptInterface
        public void pickPhotoFolder() {
            handler.post(() -> {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                startActivityForResult(i, REQ_OPEN_FOLDER);
            });
        }

        @JavascriptInterface
        public void setGooglePhotosAlbum(String url) {
            String clean = url == null ? "" : url.trim();
            SharedPreferences p = getSharedPreferences(CameraRegistry.PREFS, Context.MODE_PRIVATE);
            SharedPreferences.Editor ed = p.edit().putString(PhotoLibrary.KEY_GPHOTOS_URL, clean);
            if (!clean.isEmpty()) ed.putString(PhotoLibrary.KEY_PHOTO_SOURCE, "gphotos");
            ed.apply();
            new Thread(() -> {
                PhotoLibrary.loadGooglePhotosAlbum(clean);
                notifyJs("window.onPhotosUpdated && window.onPhotosUpdated();");
            }).start();
        }

        @JavascriptInterface
        public void setPhotoSource(String source) {
            getSharedPreferences(CameraRegistry.PREFS, Context.MODE_PRIVATE).edit()
                    .putString(PhotoLibrary.KEY_PHOTO_SOURCE, "gphotos".equals(source) ? "gphotos" : "local").apply();
            notifyJs("window.onPhotosUpdated && window.onPhotosUpdated();");
        }

        @JavascriptInterface
        public void refreshPhotos() { preloadPhotosAsync(); }

        @JavascriptInterface
        public String getPhotosJson() { return PhotoLibrary.buildStatusJson(MainActivity.this); }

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
                runOnUiThread(() -> android.widget.Toast.makeText(
                        MainActivity.this, label + " is not installed on this device.", android.widget.Toast.LENGTH_SHORT).show());
            }
        }
    }
}
