package com.homecam.dashboard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicBoolean;

public class Go2RtcService extends Service {
    private static final String TAG = "HomeCamSvc";
    private static final String CHANNEL_ID = "homecam_channel";
    private static final int NOTIF_ID = 1001;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private Process go2rtcProc;
    private PhotoServer photoServer;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private Thread serverThread;
    private Thread watchdogThread;

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        Notification notif = buildNotification("Running local camera hub");
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIF_ID, notif);
        }

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HomeCameras::ServerWakeLock");
            wakeLock.acquire();
        }
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm != null) {
            int mode = Build.VERSION.SDK_INT >= 29
                    ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
            wifiLock = wm.createWifiLock(mode, "HomeCameras::WifiLock");
            wifiLock.acquire();
        }

        extractAssets();
        CameraRegistry.writeConfig(this);
        photoServer = new PhotoServer(this);
        photoServer.start();
        startLoops();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    private void extractAssets() {
        File wwwDir = new File(getFilesDir(), "www");
        if (!wwwDir.exists()) wwwDir.mkdirs();
        copyAsset("www/index.html", new File(wwwDir, "index.html"));
        copyAsset("www/manifest.json", new File(wwwDir, "manifest.json"));
        copyAsset("www/favicon.svg", new File(wwwDir, "favicon.svg"));
        copyAsset("www/icon-192.png", new File(wwwDir, "icon-192.png"));
        copyAsset("www/icon-512.png", new File(wwwDir, "icon-512.png"));
    }

    private void copyAsset(String assetPath, File outFile) {
        try (InputStream in = getAssets().open(assetPath);
             FileOutputStream out = new FileOutputStream(outFile, false)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
        } catch (Exception e) {
            Log.e(TAG, "Copy asset failed (" + assetPath + "): " + e.getMessage());
        }
    }

    private void startLoops() {
        if (!running.compareAndSet(false, true)) return;

        serverThread = new Thread(() -> {
            String binPath = getApplicationInfo().nativeLibraryDir + "/libgo2rtc.so";
            File cfgFile = new File(getFilesDir(), "go2rtc.yaml");
            while (running.get()) {
                try {
                    Log.i(TAG, "Launching " + binPath);
                    ProcessBuilder pb = new ProcessBuilder(binPath, "-config", cfgFile.getAbsolutePath());
                    pb.directory(getFilesDir());
                    pb.redirectErrorStream(true);
                    go2rtcProc = pb.start();
                    try (InputStream is = go2rtcProc.getInputStream()) {
                        byte[] buf = new byte[1024];
                        while (is.read(buf) != -1 && running.get()) {}
                    }
                    Log.w(TAG, "go2rtc exited with code " + go2rtcProc.waitFor());
                } catch (Exception e) {
                    Log.e(TAG, "go2rtc run failed: " + e.getMessage());
                }
                if (running.get()) {
                    try { Thread.sleep(3000); } catch (InterruptedException ignored) {}
                }
            }
        }, "go2rtc-proc");
        serverThread.start();

        watchdogThread = new Thread(() -> {
            try { Thread.sleep(3000); } catch (InterruptedException ignored) {}
            while (running.get()) {
                try {
                    // Only re-scan if a saved camera stopped responding (keeps Wi-Fi quiet when healthy)
                    CameraRegistry.scanAndSync(Go2RtcService.this, false);
                } catch (Exception e) {
                    Log.w(TAG, "Watchdog scan failed: " + e.getMessage());
                }
                try { Thread.sleep(5 * 60 * 1000L); } catch (InterruptedException ignored) {
                    if (!running.get()) break;
                }
            }
        }, "cam-watchdog");
        watchdogThread.start();
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "camframe Service", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Keeps local camera hub running");
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification(String text) {
        Intent i = new Intent(this, MainActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getActivity(this, 0, i, piFlags);
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return b.setContentTitle("camframe")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    @Override
    public void onDestroy() {
        running.set(false);
        if (photoServer != null) { photoServer.stop(); photoServer = null; }
        if (go2rtcProc != null) { go2rtcProc.destroy(); go2rtcProc = null; }
        if (watchdogThread != null) watchdogThread.interrupt();
        if (serverThread != null) serverThread.interrupt();
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
