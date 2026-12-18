package com.skkim84.fieldlog;

import android.content.ContentValues;
import android.content.Context;
import android.content.res.AssetManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.provider.MediaStore;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 앱 안에서만 도는 작은 HTTP 서버.
 * 페이지(WebView)가 같은 출처에서 사진·영상 파일을 쓰고 읽고 지울 수 있게 해 준다.
 *   GET  /                 → assets/index.html (앱 모드 표시를 넣어서)
 *   GET  /p?key=K          → 파일 (Range 지원: 영상 넘겨 보기)
 *   POST /api/file?key=K&mime=M  → 본문을 내부 저장소 파일로
 *   DEL  /api/file?key=K
 *   GET  /api/keys         → 저장된 키 목록
 *   GET/POST /api/meta     → 메모·폴더 메타 JSON 파일
 *   GET  /api/info         → 사용량·남은 공간
 *   POST /api/export?name=N → 폰 다운로드 폴더로 저장
 */
public class FileServer {
    private static final String TAG = "FLServer";
    private static final Map<String, String> MIME = new HashMap<>();

    static {
        MIME.put("jpg", "image/jpeg");
        MIME.put("png", "image/png");
        MIME.put("webp", "image/webp");
        MIME.put("mp4", "video/mp4");
        MIME.put("mov", "video/quicktime");
        MIME.put("webm", "video/webm");
        MIME.put("ogv", "video/ogg");
        MIME.put("3gp", "video/3gpp");
        MIME.put("zip", "application/zip");
        MIME.put("bin", "application/octet-stream");
    }

    private final Context ctx;
    private final File photosDir;
    private final File metaFile;
    private final File manifestFile;
    private final AssetManager assets;
    private final Object lock = new Object();
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private JSONObject manifest = new JSONObject();
    private byte[] pageHtml;
    private ServerSocket server;
    private volatile boolean running;

    FileServer(Context c) {
        ctx = c.getApplicationContext();
        photosDir = new File(ctx.getFilesDir(), "photos");
        if (!photosDir.exists()) photosDir.mkdirs();
        metaFile = new File(ctx.getFilesDir(), "meta.json");
        manifestFile = new File(ctx.getFilesDir(), "files.json");
        assets = ctx.getAssets();
        loadManifest();
    }

    int start() throws IOException {
        try {
            ServerSocket s1 = new ServerSocket();
            s1.setReuseAddress(true);
            s1.bind(new java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), 8731), 50);
            server = s1;
        } catch (IOException e) {
            server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        }
        running = true;
        Thread t = new Thread(() -> {
            while (running) {
                try {
                    Socket s = server.accept();
                    pool.execute(() -> handle(s));
                } catch (IOException e) {
                    if (running) Log.w(TAG, "accept", e);
                }
            }
        }, "fl-server");
        t.setDaemon(true);
        t.start();
        return server.getLocalPort();
    }

    void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (IOException ignored) { }
        pool.shutdownNow();
    }

    /* ---------- manifest ---------- */

    private void loadManifest() {
        try {
            if (manifestFile.exists()) {
                byte[] b = readAll(manifestFile);
                manifest = new JSONObject(new String(b, StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            Log.w(TAG, "manifest load", e);
            manifest = new JSONObject();
        }
    }

    private void saveManifest() {
        synchronized (lock) {
            try {
                File tmp = new File(ctx.getFilesDir(), "files.json.tmp");
                try (FileOutputStream fo = new FileOutputStream(tmp)) {
                    fo.write(manifest.toString().getBytes(StandardCharsets.UTF_8));
                }
                if (manifestFile.exists() && !manifestFile.delete()) Log.w(TAG, "manifest delete");
                if (!tmp.renameTo(manifestFile)) {
                    try (FileOutputStream fo = new FileOutputStream(manifestFile)) {
                        fo.write(manifest.toString().getBytes(StandardCharsets.UTF_8));
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "manifest save", e);
            }
        }
    }

    private static String safe(String key) {
        StringBuilder sb = new StringBuilder();
        for (char ch : key.toCharArray()) {
            if (Character.isLetterOrDigit(ch) || ch == '-' || ch == '_') sb.append(ch);
            else sb.append('_');
        }
        return sb.toString();
    }

    private static String extFor(String mime) {
        String m = mime == null ? "" : mime.split(";")[0].trim().toLowerCase(Locale.ROOT);
        switch (m) {
            case "image/jpeg": return "jpg";
            case "image/png": return "png";
            case "image/webp": return "webp";
            case "video/mp4": return "mp4";
            case "video/quicktime": return "mov";
            case "video/webm": return "webm";
            case "video/ogg": return "ogv";
            case "video/3gpp": return "3gp";
            case "application/zip": return "zip";
            default: return "bin";
        }
    }

    private static String mimeForName(String name) {
        int i = name.lastIndexOf('.');
        String e = i >= 0 ? name.substring(i + 1).toLowerCase(Locale.ROOT) : "bin";
        String m = MIME.get(e);
        return m == null ? "application/octet-stream" : m;
    }

    /* ---------- request handling ---------- */

    private void handle(Socket sock) {
        try (Socket s = sock) {
            s.setSoTimeout(60000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = new BufferedOutputStream(s.getOutputStream());
            String reqLine = readLine(in);
            if (reqLine == null || reqLine.isEmpty()) return;
            String[] parts = reqLine.split(" ");
            if (parts.length < 2) return;
            boolean head = "HEAD".equals(parts[0]);
            String target = parts[1];
            Map<String, String> headers = new HashMap<>();
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int i = line.indexOf(':');
                if (i > 0) headers.put(line.substring(0, i).trim().toLowerCase(Locale.ROOT), line.substring(i + 1).trim());
            }
            int q = target.indexOf('?');
            String path = q < 0 ? target : target.substring(0, q);
            Map<String, String> qs = parseQuery(q < 0 ? "" : target.substring(q + 1));
            route(parts[0], path, qs, headers, in, out, head);
            out.flush();
        } catch (Exception e) {
            Log.w(TAG, "request", e);
        }
    }

    private void route(String method, String path, Map<String, String> qs, Map<String, String> headers,
                       InputStream in, OutputStream out, boolean head) throws Exception {
        if ("GET".equals(method) || "HEAD".equals(method)) {
            if (path.equals("/") || path.equals("/index.html")) {
                sendBytes(out, 200, "text/html; charset=utf-8", page(), head);
                return;
            }
            if (path.equals("/p") || path.equals("/api/file")) {
                String key = qs.containsKey("key") ? qs.get("key") : "";
                serveFile(out, key, headers.get("range"), head);
                return;
            }
            if (path.equals("/api/keys")) {
                JSONArray arr = new JSONArray();
                synchronized (lock) {
                    java.util.Iterator<String> it = manifest.keys();
                    while (it.hasNext()) arr.put(it.next());
                }
                sendBytes(out, 200, "application/json; charset=utf-8", arr.toString().getBytes(StandardCharsets.UTF_8), head);
                return;
            }
            if (path.equals("/api/meta")) {
                if (metaFile.exists()) sendBytes(out, 200, "application/json; charset=utf-8", readAll(metaFile), head);
                else sendText(out, 200, "{}");
                return;
            }
            if (path.equals("/api/info")) {
                sendJson(out, 200, info(), null);
                return;
            }
        }
        if ("POST".equals(method)) {
            int len = 0;
            try { len = Integer.parseInt(headers.containsKey("content-length") ? headers.get("content-length") : "0"); }
            catch (Exception ignored) { }
            if (path.equals("/api/file")) {
                String key = qs.containsKey("key") ? qs.get("key") : "";
                String mime = qs.containsKey("mime") ? qs.get("mime") : "application/octet-stream";
                if (key.isEmpty()) { sendJson(out, 400, new JSONObject().put("ok", false), null); return; }
                long written = putFile(key, mime, in, len);
                sendJson(out, 200, new JSONObject().put("ok", true).put("size", written), null);
                return;
            }
            if (path.equals("/api/meta")) {
                byte[] body = readN(in, len);
                postMeta(body);
                sendJson(out, 200, new JSONObject().put("ok", true), null);
                return;
            }
            if (path.equals("/api/export")) {
                String name = qs.containsKey("name") ? qs.get("name") : "현장기록.zip";
                name = name.replace("/", "_").replace("\\", "_");
                File tmp = File.createTempFile("export", ".tmp", ctx.getCacheDir());
                try (FileOutputStream fo = new FileOutputStream(tmp)) { copyN(in, fo, len); }
                String where = export(name, tmp);
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                sendJson(out, 200, new JSONObject().put("ok", where != null).put("path", where == null ? "" : where), null);
                return;
            }
        }
        if ("DELETE".equals(method) && path.equals("/api/file")) {
            String key = qs.containsKey("key") ? qs.get("key") : "";
            deleteFile(key);
            sendJson(out, 200, new JSONObject().put("ok", true), null);
            return;
        }
        sendJson(out, 404, new JSONObject().put("ok", false), null);
    }

    private byte[] page() throws IOException {
        if (pageHtml == null) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            try (InputStream is = assets.open("index.html")) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
            }
            String html = new String(bo.toByteArray(), StandardCharsets.UTF_8);
            html = html.replaceFirst("</head>", "<meta name=\"fl-native\" content=\"1\">\n</head>");
            pageHtml = html.getBytes(StandardCharsets.UTF_8);
        }
        return pageHtml;
    }

    /* ---------- files ---------- */

    private long putFile(String key, String mime, InputStream in, int len) throws Exception {
        String fname = safe(key) + "." + extFor(mime);
        File tmp = new File(photosDir, fname + ".part");
        try (FileOutputStream fo = new FileOutputStream(tmp)) { copyN(in, fo, len); }
        File dst = new File(photosDir, fname);
        //noinspection ResultOfMethodCallIgnored
        if (dst.exists()) dst.delete();
        if (!tmp.renameTo(dst)) {
            try (FileOutputStream fo = new FileOutputStream(dst); FileInputStream fi = new FileInputStream(tmp)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = fi.read(buf)) > 0) fo.write(buf, 0, n);
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
        long written = dst.length();
        synchronized (lock) {
            JSONObject old = manifest.optJSONObject(key);
            if (old != null) {
                String of = old.optString("f", "");
                if (!of.isEmpty() && !of.equals(fname)) {
                    //noinspection ResultOfMethodCallIgnored
                    new File(photosDir, of).delete();
                }
            }
            manifest.put(key, new JSONObject().put("f", fname).put("m", mime).put("s", written));
        }
        saveManifest();
        return written;
    }

    private void deleteFile(String key) {
        synchronized (lock) {
            JSONObject e = manifest.optJSONObject(key);
            if (e != null) {
                String f = e.optString("f", "");
                if (!f.isEmpty()) {
                    //noinspection ResultOfMethodCallIgnored
                    new File(photosDir, f).delete();
                }
                manifest.remove(key);
            }
        }
        saveManifest();
    }

    private void serveFile(OutputStream out, String key, String range, boolean head) throws Exception {
        JSONObject e;
        synchronized (lock) { e = manifest.optJSONObject(key); }
        if (e == null) { sendJson(out, 404, new JSONObject().put("ok", false), null); return; }
        File f = new File(photosDir, e.optString("f", ""));
        if (!f.exists()) { sendJson(out, 404, new JSONObject().put("ok", false), null); return; }
        String mime = e.optString("m", "application/octet-stream");
        long total = f.length();
        long start = 0, end = total - 1;
        boolean partial = false;
        if (range != null && range.startsWith("bytes=")) {
            try {
                String r = range.substring(6).trim();
                int dash = r.indexOf('-');
                if (dash == 0) {
                    long suffix = Long.parseLong(r.substring(1));
                    start = Math.max(0, total - suffix);
                } else {
                    start = Long.parseLong(r.substring(0, dash));
                    if (dash < r.length() - 1) end = Long.parseLong(r.substring(dash + 1));
                }
                partial = true;
                if (start > end || start >= total) { sendBytes(out, 416, "text/plain", new byte[0], head); return; }
                end = Math.min(end, total - 1);
            } catch (Exception ex) {
                start = 0; end = total - 1; partial = false;
            }
        }
        long clen = end - start + 1;
        StringBuilder h = new StringBuilder();
        h.append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
        h.append("Content-Type: ").append(mime).append("\r\n");
        h.append("Content-Length: ").append(clen).append("\r\n");
        h.append("Accept-Ranges: bytes\r\nCache-Control: no-store\r\nConnection: close\r\n");
        if (partial) h.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(total).append("\r\n");
        h.append("\r\n");
        out.write(h.toString().getBytes(StandardCharsets.UTF_8));
        if (head) return;
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            raf.seek(start);
            byte[] buf = new byte[65536];
            long remain = clen;
            while (remain > 0) {
                int n = raf.read(buf, 0, (int) Math.min(buf.length, remain));
                if (n <= 0) break;
                out.write(buf, 0, n);
                remain -= n;
            }
        }
    }

    private void postMeta(byte[] body) throws IOException {
        String text = new String(body, StandardCharsets.UTF_8).trim();
        if (text.isEmpty()) return;
        boolean incomingEmpty = text.equals("{}");
        boolean existing = metaFile.exists() && metaFile.length() > 2;
        if (incomingEmpty && existing) return;   // 앱 저장소가 비었다고 기존 메타를 지우지 않는다
        File tmp = new File(ctx.getFilesDir(), "meta.json.tmp");
        try (FileOutputStream fo = new FileOutputStream(tmp)) { fo.write(body); }
        //noinspection ResultOfMethodCallIgnored
        if (metaFile.exists()) metaFile.delete();
        if (!tmp.renameTo(metaFile)) {
            try (FileOutputStream fo = new FileOutputStream(metaFile)) { fo.write(body); }
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    private JSONObject info() {
        long bytes = 0;
        int files = 0;
        File[] list = photosDir.listFiles();
        if (list != null) {
            for (File f : list) {
                if (f.isFile()) { bytes += f.length(); files++; }
            }
        }
        long free = 0, total = 0;
        try {
            StatFs st = new StatFs(ctx.getFilesDir().getAbsolutePath());
            free = st.getAvailableBytes();
            total = st.getTotalBytes();
        } catch (Exception ignored) { }
        try {
            return new JSONObject().put("bytes", bytes).put("files", files).put("free", free).put("total", total);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    /** ZIP 같은 파일을 폰의 다운로드 폴더에 남긴다. (앱 데이터를 지워도 남는 자리) */
    private String export(String name, File src) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, mimeForName(name));
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri uri = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri != null) {
                    try (OutputStream os = ctx.getContentResolver().openOutputStream(uri);
                         InputStream is = new FileInputStream(src)) {
                        if (os != null) {
                            byte[] buf = new byte[65536];
                            int n;
                            while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
                            return "Download/" + name;
                        }
                    }
                }
            }
            File dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (dir == null) return null;
            if (!dir.exists()) dir.mkdirs();
            File dst = new File(dir, name);
            try (FileOutputStream fo = new FileOutputStream(dst);
                 InputStream is = new FileInputStream(src)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = is.read(buf)) > 0) fo.write(buf, 0, n);
            }
            return dst.getAbsolutePath();
        } catch (Exception e) {
            Log.w(TAG, "export", e);
            return null;
        }
    }

    /* ---------- small helpers ---------- */

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') bo.write(c);
            if (bo.size() > 16384) break;
        }
        if (c == -1 && bo.size() == 0) return null;
        return new String(bo.toByteArray(), StandardCharsets.UTF_8);
    }

    private static Map<String, String> parseQuery(String q) {
        Map<String, String> m = new HashMap<>();
        if (q == null || q.isEmpty()) return m;
        for (String pair : q.split("&")) {
            int i = pair.indexOf('=');
            try {
                String k = i < 0 ? pair : pair.substring(0, i);
                String v = i < 0 ? "" : pair.substring(i + 1);
                m.put(URLDecoder.decode(k, "UTF-8"), URLDecoder.decode(v, "UTF-8"));
            } catch (Exception ignored) { }
        }
        return m;
    }

    private static void copyN(InputStream in, OutputStream out, int len) throws IOException {
        byte[] buf = new byte[65536];
        int remain = len;
        while (remain > 0) {
            int n = in.read(buf, 0, Math.min(buf.length, remain));
            if (n <= 0) break;
            out.write(buf, 0, n);
            remain -= n;
        }
    }

    private static byte[] readN(InputStream in, int len) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream(Math.max(16, len));
        byte[] buf = new byte[65536];
        int remain = len;
        while (remain > 0) {
            int n = in.read(buf, 0, Math.min(buf.length, remain));
            if (n <= 0) break;
            bo.write(buf, 0, n);
            remain -= n;
        }
        return bo.toByteArray();
    }

    private static byte[] readAll(File f) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream((int) Math.max(16, f.length()));
        try (FileInputStream fi = new FileInputStream(f)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = fi.read(buf)) > 0) bo.write(buf, 0, n);
        }
        return bo.toByteArray();
    }

    private static void sendText(OutputStream out, int code, String body) throws IOException {
        sendBytes(out, code, "application/json; charset=utf-8", body.getBytes(StandardCharsets.UTF_8), false);
    }

    private static void sendBytes(OutputStream out, int code, String mime, byte[] body, boolean head) throws IOException {
        String status = code == 200 ? "200 OK" : code == 206 ? "206 Partial Content"
                : code == 404 ? "404 Not Found" : code == 400 ? "400 Bad Request" : code + " Error";
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(status).append("\r\n");
        h.append("Content-Type: ").append(mime).append("\r\n");
        h.append("Content-Length: ").append(body.length).append("\r\n");
        h.append("Cache-Control: no-store\r\nConnection: close\r\n\r\n");
        out.write(h.toString().getBytes(StandardCharsets.UTF_8));
        if (!head) out.write(body);
    }

    private static void sendJson(OutputStream out, int code, JSONObject obj, JSONArray unused) throws IOException {
        sendBytes(out, code, "application/json; charset=utf-8", obj.toString().getBytes(StandardCharsets.UTF_8), false);
    }
}
