package com.homecam.dashboard;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class PhotoLibrary {
    private static final String TAG = "HomeCamPhotos";
    public static final String KEY_FOLDER_URI = "photo_folder_uri";
    public static final String KEY_GPHOTOS_URL = "gphotos_album_url";
    public static final String KEY_PHOTO_SOURCE = "photo_source"; // "local" or "gphotos"

    public static final List<Uri> localUris = Collections.synchronizedList(new ArrayList<Uri>());
    public static final List<String> localMimes = Collections.synchronizedList(new ArrayList<String>());
    public static final List<String> gphotosUrls = Collections.synchronizedList(new ArrayList<String>());

    public static int loadLocalFolder(Context ctx, String treeUriStr) {
        localUris.clear();
        localMimes.clear();
        if (treeUriStr == null || treeUriStr.trim().isEmpty()) return 0;
        try {
            Uri treeUri = Uri.parse(treeUriStr);
            String rootDocId = DocumentsContract.getTreeDocumentId(treeUri);
            scanDocTree(ctx, treeUri, rootDocId, 0);
            Log.i(TAG, "Loaded " + localUris.size() + " local photos from " + treeUriStr);
        } catch (Exception e) {
            Log.e(TAG, "Failed scanning local folder: " + e.getMessage());
        }
        return localUris.size();
    }

    private static void scanDocTree(Context ctx, Uri treeUri, String parentDocId, int depth) {
        if (depth > 3 || localUris.size() >= 1000) return;
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);
        String[] proj = new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_MIME_TYPE
        };
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(childrenUri, proj, null, null, null);
            if (c == null) return;
            while (c.moveToNext() && localUris.size() < 1000) {
                String docId = c.getString(0);
                String mime = c.getString(1);
                if (mime == null) continue;
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    scanDocTree(ctx, treeUri, docId, depth + 1);
                } else if (mime.startsWith("image/") && !mime.contains("svg")) {
                    Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
                    localUris.add(docUri);
                    localMimes.add(mime);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Child query failed at " + parentDocId + ": " + e.getMessage());
        } finally {
            if (c != null) c.close();
        }
    }

    public static int loadGooglePhotosAlbum(String albumUrl) {
        gphotosUrls.clear();
        if (albumUrl == null || albumUrl.trim().isEmpty()) return 0;
        String current = albumUrl.trim();
        HttpURLConnection conn = null;
        try {
            // Follow up to 5 redirects (photos.app.goo.gl -> photos.google.com/share/...)
            for (int r = 0; r < 5; r++) {
                URL url = new URL(current);
                conn = (HttpURLConnection) url.openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(10000);
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Safari/537.36");
                int code = conn.getResponseCode();
                if (code >= 300 && code < 400) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (loc == null || loc.isEmpty()) break;
                    current = loc;
                    continue;
                }
                break;
            }
            if (conn == null) return 0;
            StringBuilder html = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) {
                    html.append(line).append('\n');
                }
            }
            Set<String> unique = new LinkedHashSet<>();
            // Google Photos shared albums embed lh3.googleusercontent.com/pw/... URLs in page JSON
            Pattern p = Pattern.compile("https://lh3\\.googleusercontent\\.com/pw/[A-Za-z0-9_\\-]+");
            Matcher m = p.matcher(html.toString());
            while (m.find()) {
                unique.add(m.group(0) + "=w1920-h1200");
                if (unique.size() >= 500) break;
            }
            // Fallback: older shared album URLs without /pw/
            if (unique.isEmpty()) {
                Pattern p2 = Pattern.compile("https://lh3\\.googleusercontent\\.com/[A-Za-z0-9_\\-]{40,}");
                Matcher m2 = p2.matcher(html.toString());
                while (m2.find()) {
                    String u = m2.group(0);
                    if (u.contains("/a/") || u.contains("/ogw/")) continue;
                    unique.add(u + "=w1920-h1200");
                    if (unique.size() >= 500) break;
                }
            }
            gphotosUrls.addAll(unique);
            Log.i(TAG, "Loaded " + gphotosUrls.size() + " Google Photos URLs from shared album.");
        } catch (Exception e) {
            Log.e(TAG, "Google Photos album fetch failed: " + e.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
        return gphotosUrls.size();
    }

    public static String jsonEscape(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    public static String buildStatusJson(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(CameraRegistry.PREFS, Context.MODE_PRIVATE);
        String source = p.getString(KEY_PHOTO_SOURCE, "local");
        String folder = p.getString(KEY_FOLDER_URI, "");
        String gUrl = p.getString(KEY_GPHOTOS_URL, "");

        StringBuilder sb = new StringBuilder();
        sb.append("{");
        sb.append("\"source\":\"").append(jsonEscape(source)).append("\",");
        sb.append("\"folderSet\":").append(!folder.isEmpty()).append(",");
        sb.append("\"localCount\":").append(localUris.size()).append(",");
        sb.append("\"gphotosUrl\":\"").append(jsonEscape(gUrl)).append("\",");
        sb.append("\"gphotosCount\":").append(gphotosUrls.size()).append(",");
        sb.append("\"gphotosUrls\":[");
        synchronized (gphotosUrls) {
            for (int i = 0; i < gphotosUrls.size(); i++) {
                if (i > 0) sb.append(",");
                sb.append("\"").append(jsonEscape(gphotosUrls.get(i))).append("\"");
            }
        }
        sb.append("]}");
        return sb.toString();
    }
}
