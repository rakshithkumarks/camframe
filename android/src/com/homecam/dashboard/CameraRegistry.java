package com.homecam.dashboard;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileWriter;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Generic multi-camera registry and LAN auto-discovery engine.
 * Works with any number of ONVIF/RTSP cameras without hardcoded brands, IPs, or counts.
 */
public class CameraRegistry {
    private static final String TAG = "HomeCamRegistry";
    public static final String PREFS = "homecam_prefs";
    public static final String KEY_CAMERAS_JSON = "cameras_json";

    private static final String[] COMMON_RTSP_PATHS = new String[]{
            "/live/channel1",
            "/cam/realmonitor?channel=1&subtype=1",
            "/stream1",
            "/onvif1",
            "/h264",
            "/live/ch0",
            "/live"
    };

    private static final int[] RTSP_PORTS = new int[]{554, 5543, 8554, 10554};

    public static class Camera {
        public String id;
        public String name;
        public String ip;
        public int port = 554;
        public String path = "/stream1";
        public String hdPath = "";
        public String username = "";
        public String password = "";
        public String realm = "";
        public boolean authRequired = false;
        public boolean enabled = true;

        public JSONObject toJson(boolean includePassword) throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("name", name);
            o.put("ip", ip);
            o.put("port", port);
            o.put("path", path);
            o.put("hdPath", hdPath == null ? "" : hdPath);
            o.put("username", username == null ? "" : username);
            if (includePassword) {
                o.put("password", password == null ? "" : password);
            } else {
                o.put("hasPassword", password != null && !password.isEmpty());
            }
            o.put("realm", realm == null ? "" : realm);
            o.put("authRequired", authRequired);
            o.put("enabled", enabled);
            return o;
        }

        public static Camera fromJson(JSONObject o) {
            Camera c = new Camera();
            c.id = sanitizeId(o.optString("id", "cam_" + Math.abs(o.optString("ip").hashCode())));
            c.name = o.optString("name", "Camera " + o.optString("ip"));
            c.ip = o.optString("ip", "");
            c.port = o.optInt("port", 554);
            c.path = o.optString("path", "/stream1");
            c.hdPath = o.optString("hdPath", "");
            c.username = o.optString("username", "");
            c.password = o.optString("password", "");
            c.realm = o.optString("realm", "");
            c.authRequired = o.optBoolean("authRequired", false);
            c.enabled = o.optBoolean("enabled", true);
            return c;
        }

        public String buildRtspUrl(boolean hd) {
            String targetPath = (hd && hdPath != null && !hdPath.isEmpty()) ? hdPath : path;
            if (!targetPath.startsWith("/")) targetPath = "/" + targetPath;
            String auth = "";
            if (username != null && !username.isEmpty() && password != null && !password.isEmpty()) {
                try {
                    String u = URLEncoder.encode(username, "UTF-8").replace("+", "%20");
                    String p = URLEncoder.encode(password, "UTF-8").replace("+", "%20");
                    auth = u + ":" + p + "@";
                } catch (Exception ignored) {
                    auth = username + ":" + password + "@";
                }
            }
            return "rtsp://" + auth + ip + ":" + port + targetPath;
        }

        public boolean readyToStream() {
            if (!enabled || ip == null || ip.isEmpty()) return false;
            if (authRequired && (password == null || password.isEmpty())) return false;
            return true;
        }
    }

    public static String sanitizeId(String raw) {
        String s = raw == null ? "cam" : raw.toLowerCase().replaceAll("[^a-z0-9_]", "_");
        if (s.isEmpty() || Character.isDigit(s.charAt(0))) s = "cam_" + s;
        return s.length() > 24 ? s.substring(0, 24) : s;
    }

    public static List<Camera> loadCameras(Context ctx) {
        List<Camera> list = new ArrayList<>();
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String raw = prefs.getString(KEY_CAMERAS_JSON, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                list.add(Camera.fromJson(arr.getJSONObject(i)));
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed parsing saved cameras: " + e.getMessage());
        }
        return list;
    }

    public static void saveCameras(Context ctx, List<Camera> cams) {
        JSONArray arr = new JSONArray();
        for (Camera c : cams) {
            try { arr.put(c.toJson(true)); } catch (Exception ignored) {}
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_CAMERAS_JSON, arr.toString()).apply();
    }

    public static String getCamerasPublicJson(Context ctx) {
        JSONArray arr = new JSONArray();
        for (Camera c : loadCameras(ctx)) {
            try { arr.put(c.toJson(false)); } catch (Exception ignored) {}
        }
        return arr.toString();
    }

    public static void upsertCamera(Context ctx, JSONObject obj) throws Exception {
        List<Camera> cams = loadCameras(ctx);
        Camera incoming = Camera.fromJson(obj);
        // Preserve existing password if caller omitted it
        boolean replaced = false;
        for (int i = 0; i < cams.size(); i++) {
            if (cams.get(i).id.equals(incoming.id)) {
                if (!obj.has("password") || (obj.optString("password", "").isEmpty() && !obj.optBoolean("clearPassword", false))) {
                    incoming.password = cams.get(i).password;
                }
                cams.set(i, incoming);
                replaced = true;
                break;
            }
        }
        if (!replaced) cams.add(incoming);
        saveCameras(ctx, cams);
        writeConfig(ctx);
        hotReloadCamera(incoming);
    }

    public static void deleteCamera(Context ctx, String id) {
        List<Camera> cams = loadCameras(ctx);
        cams.removeIf(c -> c.id.equals(id));
        saveCameras(ctx, cams);
        writeConfig(ctx);
        apiCall("DELETE", "http://127.0.0.1:1984/api/streams?src=" + encode(id));
        apiCall("DELETE", "http://127.0.0.1:1984/api/streams?src=" + encode(id + "_hd"));
    }

    public static String getSubnetPrefix() {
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
                        if (ip != null && (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172."))) {
                            String[] parts = ip.split("\\.");
                            if (parts.length == 4) return parts[0] + "." + parts[1] + "." + parts[2];
                        }
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Subnet detect failed: " + e.getMessage());
        }
        return "192.168.1";
    }

    private static boolean tcpOpen(String ip, int port, int timeoutMs) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(ip, port), timeoutMs);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String rtspRequest(String ip, int port, String method, String path, int timeoutMs) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(ip, port), timeoutMs);
            s.setSoTimeout(timeoutMs + 400);
            String req = method + " rtsp://" + ip + ":" + port + path + " RTSP/1.0\r\nCSeq: 1\r\n\r\n";
            OutputStream os = s.getOutputStream();
            os.write(req.getBytes(StandardCharsets.US_ASCII));
            os.flush();
            byte[] buf = new byte[1024];
            int n = s.getInputStream().read(buf);
            if (n > 0) return new String(buf, 0, n, StandardCharsets.US_ASCII);
        } catch (Exception ignored) {}
        return null;
    }

    private static String extractRealm(String rtspResp) {
        if (rtspResp == null) return "";
        Matcher m = Pattern.compile("realm=\"([^\"]+)\"").matcher(rtspResp);
        return m.find() ? m.group(1) : "";
    }

    private static Set<String> onvifMulticastDiscover() {
        Set<String> ips = new HashSet<>();
        String probe = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<e:Envelope xmlns:e=\"http://www.w3.org/2003/05/soap-envelope\" "
                + "xmlns:w=\"http://schemas.xmlsoap.org/ws/2004/08/addressing\" "
                + "xmlns:d=\"http://schemas.xmlsoap.org/ws/2005/04/discovery\" "
                + "xmlns:dn=\"http://www.onvif.org/ver10/network/wsdl\">"
                + "<e:Header><w:MessageID>uuid:" + UUID.randomUUID() + "</w:MessageID>"
                + "<w:To e:mustUnderstand=\"true\">urn:schemas-xmlsoap-org:ws:2005:04/discovery</w:To>"
                + "<w:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action></e:Header>"
                + "<e:Body><d:Probe><d:Types>dn:NetworkVideoTransmitter</d:Types></d:Probe></e:Body></e:Envelope>";
        DatagramSocket ds = null;
        try {
            ds = new DatagramSocket();
            ds.setSoTimeout(1200);
            byte[] data = probe.getBytes(StandardCharsets.UTF_8);
            DatagramPacket pkt = new DatagramPacket(data, data.length, InetAddress.getByName("239.255.255.250"), 3702);
            ds.send(pkt);
            long end = System.currentTimeMillis() + 1800;
            byte[] buf = new byte[4096];
            while (System.currentTimeMillis() < end) {
                DatagramPacket resp = new DatagramPacket(buf, buf.length);
                ds.receive(resp);
                ips.add(resp.getAddress().getHostAddress());
            }
        } catch (Exception ignored) {
        } finally {
            if (ds != null) ds.close();
        }
        return ips;
    }

    private static Camera probeRtspCamera(String ip) {
        for (int port : RTSP_PORTS) {
            if (!tcpOpen(ip, port, 400)) continue;
            String opt = rtspRequest(ip, port, "OPTIONS", "/", 600);
            if (opt == null || !opt.contains("RTSP/1.0")) continue;

            Camera c = new Camera();
            c.ip = ip;
            c.port = port;
            c.id = sanitizeId("cam_" + ip.replace(".", "_"));
            c.name = "Camera " + ip.substring(ip.lastIndexOf('.') + 1);
            c.realm = extractRealm(opt);

            if (opt.contains("401")) {
                c.authRequired = true;
                // Default common sub/main paths for authenticated cameras
                if (c.realm.toLowerCase().contains("login to")) {
                    c.path = "/cam/realmonitor?channel=1&subtype=1";
                    c.hdPath = "/cam/realmonitor?channel=1&subtype=0";
                    c.username = "admin";
                } else {
                    c.path = "/stream1";
                    c.hdPath = "/stream1";
                    c.username = "admin";
                }
                return c;
            }

            // Probe open RTSP paths when auth is not required
            for (String path : COMMON_RTSP_PATHS) {
                String desc = rtspRequest(ip, port, "DESCRIBE", path, 700);
                if (desc != null && desc.contains("RTSP/1.0 200")) {
                    c.path = path;
                    if (path.endsWith("channel1")) c.hdPath = path.replace("channel1", "channel0");
                    else if (path.contains("subtype=1")) c.hdPath = path.replace("subtype=1", "subtype=0");
                    return c;
                }
                if (desc != null && desc.contains("401")) {
                    c.authRequired = true;
                    c.realm = extractRealm(desc);
                    c.path = path;
                    c.username = "admin";
                    return c;
                }
            }
            return c;
        }
        return null;
    }

    private static boolean isStreamActiveInGo2rtc(String streamName) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http://127.0.0.1:1984/api/streams?src=" + encode(streamName));
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(1000);
            conn.setReadTimeout(1200);
            if (conn.getResponseCode() != 200) return false;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
            String body = sb.toString();
            return body.contains("\"bytes_recv\":") && !body.contains("\"bytes_recv\":0");
        } catch (Exception e) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /**
     * Scans the LAN for ONVIF/RTSP cameras.
     * - If addNew=true: discovers and adds any newly found cameras (while preserving saved names/passwords).
     * - If addNew=false: only refreshes IPs for existing cameras that stopped responding.
     */
    public static int scanAndSync(Context ctx, boolean addNew) {
        List<Camera> existing = loadCameras(ctx);
        if (!addNew && !existing.isEmpty()) {
            boolean allOk = true;
            for (Camera c : existing) {
                if (!c.enabled) continue;
                boolean alive = isStreamActiveInGo2rtc(c.id) || isStreamActiveInGo2rtc(c.id + "_hd") || tcpOpen(c.ip, c.port, 1200);
                if (!alive) { allOk = false; break; }
            }
            if (allOk) return 0;
        }

        String subnet = getSubnetPrefix();
        Log.i(TAG, "Scanning " + subnet + ".0/24 (addNew=" + addNew + ")");
        Set<String> onvifHits = onvifMulticastDiscover();
        List<Camera> discovered = new ArrayList<>();

        ExecutorService pool = Executors.newFixedThreadPool(24);
        try {
            List<Callable<Camera>> tasks = new ArrayList<>();
            for (int i = 1; i <= 254; i++) {
                final String ip = subnet + "." + i;
                tasks.add(() -> probeRtspCamera(ip));
            }
            List<Future<Camera>> futures = pool.invokeAll(tasks, 15, TimeUnit.SECONDS);
            for (Future<Camera> f : futures) {
                try {
                    if (f.isDone() && !f.isCancelled()) {
                        Camera hit = f.get();
                        if (hit != null) discovered.add(hit);
                    }
                } catch (Exception ignored) {}
            }
        } catch (Exception e) {
            Log.w(TAG, "Scan error: " + e.getMessage());
        } finally {
            pool.shutdownNow();
        }
        Log.i(TAG, "Discovery complete: " + discovered.size() + " RTSP cameras, " + onvifHits.size() + " ONVIF replies");

        Map<String, Camera> byIp = new HashMap<>();
        Map<String, Camera> byRealm = new HashMap<>();
        for (Camera c : existing) {
            byIp.put(c.ip, c);
            if (c.realm != null && !c.realm.isEmpty()) byRealm.put(c.realm, c);
        }

        List<Camera> changedCams = new ArrayList<>();
        int updates = 0;

        for (Camera found : discovered) {
            Camera match = byIp.get(found.ip);
            if (match == null && !found.realm.isEmpty()) {
                match = byRealm.get(found.realm);
            }
            if (match != null) {
                if (!match.ip.equals(found.ip) || match.port != found.port) {
                    match.ip = found.ip;
                    match.port = found.port;
                    if (!found.realm.isEmpty()) match.realm = found.realm;
                    changedCams.add(match);
                    updates++;
                }
            } else if (addNew) {
                // Ensure unique ID
                String baseId = found.id;
                int suffix = 2;
                while (idExists(existing, found.id)) {
                    found.id = baseId + "_" + suffix++;
                }
                existing.add(found);
                changedCams.add(found);
                updates++;
            }
        }

        if (updates > 0) {
            saveCameras(ctx, existing);
            writeConfig(ctx);
            for (Camera c : changedCams) {
                hotReloadCamera(c);
            }
        }
        return updates;
    }

    private static boolean idExists(List<Camera> list, String id) {
        for (Camera c : list) if (c.id.equals(id)) return true;
        return false;
    }

    public static void writeConfig(Context ctx) {
        List<Camera> cams = loadCameras(ctx);
        StringBuilder sb = new StringBuilder();
        sb.append("api:\n");
        sb.append("  listen: \":1984\"\n");
        sb.append("  static_dir: \"www\"\n");
        sb.append("  origin: \"*\"\n\n");
        sb.append("rtsp:\n");
        sb.append("  listen: \":8554\"\n\n");
        sb.append("webrtc:\n");
        sb.append("  listen: \":8555\"\n\n");
        sb.append("streams:\n");

        boolean any = false;
        for (Camera c : cams) {
            if (!c.readyToStream()) continue;
            any = true;
            sb.append("  ").append(c.id).append(":\n");
            sb.append("    - ").append(c.buildRtspUrl(false)).append("\n");
            if (c.hdPath != null && !c.hdPath.isEmpty()) {
                sb.append("  ").append(c.id).append("_hd:\n");
                sb.append("    - ").append(c.buildRtspUrl(true)).append("\n");
            }
        }
        if (!any) {
            sb.append("  {}\n");
        }

        File cfg = new File(ctx.getFilesDir(), "go2rtc.yaml");
        try (FileWriter fw = new FileWriter(cfg, false)) {
            fw.write(sb.toString());
        } catch (Exception e) {
            Log.e(TAG, "Failed writing go2rtc.yaml: " + e.getMessage());
        }
    }

    public static void hotReloadCamera(Camera c) {
        if (c.readyToStream()) {
            apiCall("PUT", "http://127.0.0.1:1984/api/streams?name=" + encode(c.id) + "&src=" + encode(c.buildRtspUrl(false)));
            if (c.hdPath != null && !c.hdPath.isEmpty()) {
                apiCall("PUT", "http://127.0.0.1:1984/api/streams?name=" + encode(c.id + "_hd") + "&src=" + encode(c.buildRtspUrl(true)));
            }
        } else {
            apiCall("DELETE", "http://127.0.0.1:1984/api/streams?src=" + encode(c.id));
            apiCall("DELETE", "http://127.0.0.1:1984/api/streams?src=" + encode(c.id + "_hd"));
        }
    }

    private static String encode(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    private static void apiCall(String method, String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(2000);
            conn.setReadTimeout(2500);
            int code = conn.getResponseCode();
            Log.i(TAG, method + " " + urlStr + " -> " + code);
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()))) {
                while (br.readLine() != null) {}
            } catch (Exception ignored) {}
        } catch (Exception e) {
            Log.w(TAG, "API call failed: " + e.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
