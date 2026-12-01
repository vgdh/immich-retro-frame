package com.vitaly.immichframe;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import javax.net.ssl.HttpsURLConnection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Minimal Immich REST client: albums, random asset ids, preview JPEG bytes.
 * Verified against Immich 3.4.2 (filter object) with a fallback to the flat
 * body used by 1.x servers.
 */
public class Immich {

    public static class Album {
        public final String id;
        public final String name;
        public final int count;

        Album(String id, String name, int count) {
            this.id = id;
            this.name = name;
            this.count = count;
        }

        public String toString() {
            return name + "  (" + count + ")";
        }
    }

    /** HTTP status failure, message is short and safe to show on screen. */
    public static class Http extends IOException {
        public final int code;

        Http(int code, String body) {
            super(code == 0 ? body : "HTTP " + code + (body == null || body.length() == 0
                    ? "" : " " + cut(body, 140)));
            this.code = code;
        }
    }

    private static String cut(String s, int n) {
        s = s.replace('\n', ' ').replace('\r', ' ').trim();
        return s.length() <= n ? s : s.substring(0, n) + "...";
    }

    private final String base;
    private final String key;

    public Immich(String server, String key) throws MalformedURLException {
        String b = server == null ? "" : server.trim();
        while (b.endsWith("/")) {
            b = b.substring(0, b.length() - 1);
        }
        if (!b.startsWith("http://") && !b.startsWith("https://")) {
            b = "http://" + b;
        }
        this.base = b;
        this.key = key == null ? "" : key.trim();
        new URL(this.base); // fail fast on a malformed address
    }

    public String getBase() {
        return base;
    }

    private HttpURLConnection open(String path, String method) throws IOException {
        URL u = new URL(base + path);
        HttpURLConnection c = (HttpURLConnection) u.openConnection();
        if ("https".equals(u.getProtocol())) {
            // 4.2 has no ISRG Root X1 and negotiates TLS 1.0 by default; both are handled there.
            Tls.apply((HttpsURLConnection) c);
        }
        c.setRequestMethod(method);
        c.setConnectTimeout(8000);
        c.setReadTimeout(25000);
        c.setUseCaches(false);
        c.setInstanceFollowRedirects(false);
        // Android 4.x keeps idle sockets in a pool while Node/Immich drops them after ~5 s,
        // so a reused connection is already dead -> EOFException on read. One fresh socket
        // per request costs nothing on a LAN and removes the whole failure class.
        c.setRequestProperty("Connection", "close");
        c.setRequestProperty("x-api-key", key);
        c.setRequestProperty("User-Agent", "ImmichFrame/1.0");
        return c;
    }

    private static String slurpString(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            bo.write(buf, 0, n);
        }
        in.close();
        return bo.toString("UTF-8");
    }

    private static byte[] slurpBytes(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            bo.write(buf, 0, n);
        }
        in.close();
        return bo.toByteArray();
    }

    /**
     * getResponseCode(), except that a 401 without a WWW-Authenticate header makes
     * Android 4.x throw "No authentication challenges found" instead of returning 401;
     * that is just a rejected API key, so report it as one.
     */
    static int status(HttpURLConnection c) throws IOException {
        try {
            return c.getResponseCode();
        } catch (IOException e) {
            String m = e.getMessage() == null ? "" : e.getMessage();
            if (m.indexOf("authentication challenges") >= 0) {
                c.disconnect();
                throw new Http(401, "no challenge");
            }
            throw e;
        }
    }

    private String readText(HttpURLConnection c) throws IOException {
        int code = status(c);
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String body = "";
        if (in != null) {
            try {
                body = slurpString(in);
            } catch (IOException e) {
                // Android 4.x often fails reading an error stream; keep the status code.
                body = "";
            }
        }
        c.disconnect();
        if (code >= 400) {
            throw new Http(code, body);
        }
        return body;
    }

    public String get(String path) throws IOException {
        HttpURLConnection c = open(path, "GET");
        c.setRequestProperty("Accept", "application/json");
        return readText(c);
    }

    public String post(String path, String json) throws IOException {
        HttpURLConnection c = open(path, "POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("Accept", "application/json");
        byte[] payload = json.getBytes("UTF-8");
        c.setFixedLengthStreamingMode(payload.length);
        OutputStream out = c.getOutputStream();
        out.write(payload);
        out.flush();
        out.close();
        return readText(c);
    }

    /** GET /api/server/ping -> "pong" */
    public String ping() throws IOException {
        return get("/api/server/ping");
    }

    /** GET /api/albums, sorted by name. */
    public List<Album> albums() throws IOException {
        List<Album> out = new ArrayList<Album>();
        try {
            JSONArray arr = new JSONArray(get("/api/albums"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                out.add(new Album(o.optString("id"), o.optString("albumName", "album"),
                        o.optInt("assetCount", 0)));
            }
        } catch (org.json.JSONException e) {
            throw new IOException("bad album list: " + e.getMessage());
        }
        Collections.sort(out, new Comparator<Album>() {
            public int compare(Album a, Album b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        return out;
    }

    private static JSONArray items(String body) throws IOException {
        try {
            String t = body.trim();
            if (t.startsWith("[")) {
                return new JSONArray(t);
            }
            JSONObject o = new JSONObject(t);
            JSONArray a = o.optJSONArray("assets");
            if (a != null) {
                return a;
            }
            a = o.optJSONArray("items");
            return a == null ? new JSONArray() : a;
        } catch (Exception e) {
            throw new IOException("unexpected response: " + cut(body, 100));
        }
    }

    /** One random candidate: id, on-screen size (0 when omitted) and what it is called. */
    public static final class Asset {
        public final String id;
        public final int w;
        public final int h;
        public final String name;
        public final String when;

        Asset(String id, int w, int h, String name, String when) {
            this.id = id;
            this.w = w;
            this.h = h;
            this.name = name == null || name.length() == 0
                    ? (id.length() > 8 ? id.substring(0, 8) : id) : name;
            this.when = when == null ? "" : when;
        }

        public boolean sized() {
            return w > 0 && h > 0;
        }

        /** "IMG_1234.jpg  2019-07-28 05:58" - enough to find the photo in Immich. */
        public String label() {
            return when.length() == 0 ? name : name + "   " + when;
        }
    }

    /**
     * POST /api/search/random -> random image candidates with their display size.
     * Immich 3.x wants filters inside "filter"; 1.x used flat keys, hence the retry.
     * exifImageWidth/Height are the sensor dimensions, so EXIF orientation 5-8 means
     * they have to be swapped to match what the preview actually looks like.
     */
    public List<Asset> random(int size, String albumId) throws IOException {
        String filter = albumId == null || albumId.length() == 0
                ? "{\"type\":{\"eq\":\"IMAGE\"}}"
                : "{\"type\":{\"eq\":\"IMAGE\"},\"albumIds\":{\"any\":[\"" + albumId + "\"]}}";
        String modern = "{\"size\":" + size + ",\"withExif\":true,\"filter\":" + filter + "}";
        String body;
        try {
            body = post("/api/search/random", modern);
        } catch (Http e) {
            String flat = albumId == null || albumId.length() == 0
                    ? "{\"size\":" + size + ",\"withExif\":true,\"type\":\"IMAGE\"}"
                    : "{\"size\":" + size + ",\"withExif\":true,\"type\":\"IMAGE\",\"albumIds\":[\"" + albumId + "\"]}";
            body = post("/api/search/random", flat);
        }
        JSONArray arr = items(body);
        List<Asset> out = new ArrayList<Asset>();
        try {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                String id = o.getString("id");
                JSONObject ex = o.optJSONObject("exifInfo");
                int w = ex == null ? 0 : ex.optInt("exifImageWidth", 0);
                int h = ex == null ? 0 : ex.optInt("exifImageHeight", 0);
                if (w > 0 && h > 0 && isRotated(ex.optString("orientation", ""))) {
                    int t = w;
                    w = h;
                    h = t;
                }
                // localDateTime is "2019-07-28T05:58:07" - the capture time the user saw.
                String local = o.optString("localDateTime", "");
                String when = local.length() >= 16
                        ? local.substring(0, 10) + " " + local.substring(11, 16) : local;
                out.add(new Asset(id, w, h, o.optString("originalFileName", ""), when));
            }
        } catch (org.json.JSONException e) {
            throw new IOException("bad random response: " + e.getMessage());
        }
        return out;
    }

    /** EXIF orientations 5-8 store a rotated image, so width and height swap. */
    private static boolean isRotated(String orientation) {
        try {
            int o = Integer.parseInt(orientation.trim());
            return o >= 5 && o <= 8;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** GET /api/assets/{id}/thumbnail?size=preview -> JPEG bytes (1440px long side on 3.4.2). */
    public byte[] preview(String id) throws IOException {
        HttpURLConnection c = open("/api/assets/" + id + "/thumbnail?size=preview", "GET");
        int code = status(c);
        String ct = c.getContentType();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        byte[] bytes = in == null ? new byte[0] : slurpBytes(in);
        c.disconnect();
        if (code >= 400) {
            throw new Http(code, "thumbnail");
        }
        if (bytes.length == 0) {
            throw new Http(0, "empty thumbnail");
        }
        if (ct != null && ct.toLowerCase().indexOf("json") >= 0) {
            throw new Http(0, "server returned json instead of an image");
        }
        return bytes;
    }
}
