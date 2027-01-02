package com.homecam.dashboard;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class PhotoServer {
    private static final String TAG = "CamframePhotoSrv";
    public static final int PORT = 1985;

    private final Context ctx;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private ExecutorService pool;

    public PhotoServer(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    public void start() {
        if (!running.compareAndSet(false, true)) return;
        pool = Executors.newFixedThreadPool(6);
        acceptThread = new Thread(() -> {
            try {
                serverSocket = new ServerSocket();
                serverSocket.setReuseAddress(true);
                serverSocket.bind(new InetSocketAddress("0.0.0.0", PORT));
                Log.i(TAG, "Photo server listening on :" + PORT);
                while (running.get()) {
                    final Socket sock = serverSocket.accept();
                    pool.submit(() -> handle(sock));
                }
            } catch (Exception e) {
                if (running.get()) Log.w(TAG, "Photo server error: " + e.getMessage());
            } finally {
                closeSocketQuietly();
            }
        }, "photo-http-server");
        acceptThread.start();
    }

    public void stop() {
        running.set(false);
        closeSocketQuietly();
        if (pool != null) {
            pool.shutdownNow();
            pool = null;
        }
    }

    private void closeSocketQuietly() {
        if (serverSocket != null) {
            try { serverSocket.close(); } catch (Exception ignored) {}
            serverSocket = null;
        }
    }

    private void handle(Socket sock) {
        try {
            sock.setSoTimeout(5000);
            BufferedReader br = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.US_ASCII));
            OutputStream out = sock.getOutputStream();
            String requestLine = br.readLine();
            if (requestLine == null || requestLine.isEmpty()) return;

            String line;
            while ((line = br.readLine()) != null && !line.isEmpty()) {
                // drain headers
            }

            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                sendText(out, "400 Bad Request", "text/plain", "Bad Request");
                return;
            }
            String method = parts[0];
            String rawPath = parts[1];
            int q = rawPath.indexOf('?');
            String path = q >= 0 ? rawPath.substring(0, q) : rawPath;

            if ("OPTIONS".equalsIgnoreCase(method)) {
                sendHeaders(out, "204 No Content", "text/plain", 0, "no-store");
                out.flush();
                return;
            }

            if ("/photos.json".equals(path)) {
                String json = PhotoLibrary.buildStatusJson(ctx);
                sendText(out, "200 OK", "application/json; charset=utf-8", json);
                return;
            }

            if (path.startsWith("/local-photo/")) {
                String idStr = path.substring("/local-photo/".length());
                int idx = Integer.parseInt(idStr);
                Uri docUri;
                String mime;
                synchronized (PhotoLibrary.localUris) {
                    if (idx < 0 || idx >= PhotoLibrary.localUris.size()) {
                        sendText(out, "404 Not Found", "text/plain", "Not Found");
                        return;
                    }
                    docUri = PhotoLibrary.localUris.get(idx);
                    mime = PhotoLibrary.localMimes.get(idx);
                }
                try (InputStream is = ctx.getContentResolver().openInputStream(docUri)) {
                    if (is == null) {
                        sendText(out, "404 Not Found", "text/plain", "Not Found");
                        return;
                    }
                    String hdr = "HTTP/1.1 200 OK\r\n"
                            + "Content-Type: " + (mime != null ? mime : "image/jpeg") + "\r\n"
                            + "Access-Control-Allow-Origin: *\r\n"
                            + "Cache-Control: public, max-age=300\r\n"
                            + "Connection: close\r\n\r\n";
                    out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = is.read(buf)) != -1) {
                        out.write(buf, 0, n);
                    }
                    out.flush();
                }
                return;
            }

            sendText(out, "404 Not Found", "text/plain", "Not Found");
        } catch (Exception e) {
            Log.w(TAG, "Request error: " + e.getMessage());
        } finally {
            try { sock.close(); } catch (Exception ignored) {}
        }
    }

    private void sendHeaders(OutputStream out, String status, String contentType, int contentLength, String cacheControl) throws Exception {
        String hdr = "HTTP/1.1 " + status + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + contentLength + "\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Access-Control-Allow-Methods: GET, OPTIONS\r\n"
                + "Cache-Control: " + cacheControl + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
    }

    private void sendText(OutputStream out, String status, String contentType, String body) throws Exception {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        sendHeaders(out, status, contentType, bytes.length, "no-store");
        out.write(bytes);
        out.flush();
    }
}
