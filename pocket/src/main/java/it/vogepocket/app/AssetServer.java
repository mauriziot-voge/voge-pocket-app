// SPDX-License-Identifier: AGPL-3.0-or-later
package it.vogepocket.app;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.res.AssetFileDescriptor;
import android.net.Network;
import android.net.Uri;
import android.provider.MediaStore;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Serves https://app.vogepocket.invalid/ : the bundled interface (assets/www), the user's saved
 * videos (/media/ID, with byte ranges) and, while connected, clips streamed from the dashcam (/dvr/SD/...).
 */
final class AssetServer {
    private static final Pattern RANGE = Pattern.compile("bytes=(\\d*)-(\\d*)");
    private static final Pattern DVR_PATH = Pattern.compile("/SD/(?:[A-Za-z0-9_-]+/){1,6}[A-Za-z0-9_-]+\\.MP4", Pattern.CASE_INSENSITIVE);
    private final MainActivity activity;

    AssetServer(MainActivity activity) {
        this.activity = activity;
    }

    WebResourceResponse handle(WebResourceRequest request) {
        String path = request.getUrl().getPath();
        if (path == null || path.isEmpty() || path.equals("/")) path = "/index.html";
        try {
            if (path.startsWith("/media/")) return media(path.substring(7), request.getRequestHeaders());
            if (path.startsWith("/part/")) return part(path.substring(5), request.getUrl());
            if (path.startsWith("/dvr/")) return dvr(path.substring(4), request.getRequestHeaders());
            if (path.endsWith("/")) path += "index.html";
            if (path.contains("..")) return status(404, "Not found");
            InputStream in = activity.getAssets().open("www" + path);
            WebResourceResponse response = new WebResourceResponse(mime(path), mime(path).startsWith("text/") ? "utf-8" : null, in);
            Map<String, String> headers = new HashMap<>();
            headers.put("Cache-Control", "no-cache");
            headers.put("X-Content-Type-Options", "nosniff");
            response.setResponseHeaders(headers);
            return response;
        } catch (IOException e) {
            return status(404, "Not found");
        }
    }

    private static WebResourceResponse status(int code, String reason) {
        WebResourceResponse response = new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(reason.getBytes(StandardCharsets.UTF_8)));
        response.setStatusCodeAndReasonPhrase(code, reason);
        return response;
    }

    static String mime(String path) {
        String p = path.toLowerCase(Locale.ROOT);
        if (p.endsWith(".html")) return "text/html";
        if (p.endsWith(".js")) return "text/javascript";
        if (p.endsWith(".css")) return "text/css";
        if (p.endsWith(".json")) return "application/json";
        if (p.endsWith(".webp")) return "image/webp";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".jpg") || p.endsWith(".jpeg")) return "image/jpeg";
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".woff2")) return "font/woff2";
        if (p.endsWith(".txt")) return "text/plain";
        if (p.endsWith(".mp4")) return "video/mp4";
        if (p.endsWith(".m4a")) return "audio/mp4";
        return "application/octet-stream";
    }

    // ---------- saved files, with byte ranges for the video player ----------
    private WebResourceResponse media(String id, Map<String, String> headers) {
        long number;
        try { number = Long.parseLong(Uri.decode(id)); } catch (NumberFormatException e) { return status(404, "Not found"); }
        ContentResolver resolver = activity.getContentResolver();
        Uri uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, number);
        try {
            AssetFileDescriptor fd = resolver.openAssetFileDescriptor(uri, "r");
            if (fd == null) return status(404, "Not found");
            long length = fd.getLength();
            if (length < 0) length = fd.getParcelFileDescriptor().getStatSize();
            String type = resolver.getType(uri);
            InputStream in = fd.createInputStream();
            return ranged(in, length, type == null ? "video/mp4" : type, header(headers, "Range"));
        } catch (Exception e) {
            return status(404, "Not found");
        }
    }

    private static String header(Map<String, String> headers, String name) {
        if (headers == null) return null;
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) return entry.getValue();
        }
        return null;
    }

    private static WebResourceResponse ranged(InputStream in, long length, String type, String range) throws IOException {
        long start = 0, end = length - 1;
        boolean partial = false;
        if (range != null && length > 0) {
            Matcher m = RANGE.matcher(range.trim());
            if (m.matches()) {
                if (!m.group(1).isEmpty()) {
                    start = Long.parseLong(m.group(1));
                    if (!m.group(2).isEmpty()) end = Math.min(length - 1, Long.parseLong(m.group(2)));
                } else if (!m.group(2).isEmpty()) {
                    start = Math.max(0, length - Long.parseLong(m.group(2)));
                }
                partial = true;
            }
        }
        if (start > end || start >= length) { in.close(); return status(416, "Range Not Satisfiable"); }
        long skipped = 0;
        while (skipped < start) {
            long n = in.skip(start - skipped);
            if (n <= 0) break;
            skipped += n;
        }
        InputStream body = new Limited(in, end - start + 1);
        Map<String, String> out = new HashMap<>();
        out.put("Accept-Ranges", "bytes");
        out.put("Content-Length", String.valueOf(end - start + 1));
        out.put("Cache-Control", "no-store");
        if (partial) out.put("Content-Range", "bytes " + start + "-" + end + "/" + length);
        return new WebResourceResponse(type, null, partial ? 206 : 200, partial ? "Partial Content" : "OK", out, body);
    }

    private static final class Limited extends FilterInputStream {
        private long left;
        Limited(InputStream in, long left) { super(in); this.left = left; }
        @Override public int read() throws IOException {
            if (left <= 0) return -1;
            int b = super.read();
            if (b >= 0) left--;
            return b;
        }
        @Override public int read(byte[] buffer, int offset, int count) throws IOException {
            if (left <= 0) return -1;
            int n = super.read(buffer, offset, (int) Math.min(count, left));
            if (n > 0) left -= n;
            return n;
        }
    }

    // ---------- community library (Google Drive, read-only listing) ----------
    static boolean isDriveList(WebResourceRequest request) {
        Uri url = request.getUrl();
        return "GET".equalsIgnoreCase(request.getMethod()) && "https".equals(url.getScheme())
                && "www.googleapis.com".equals(url.getHost()) && "/drive/v3/files".equals(url.getPath());
    }

    WebResourceResponse drive(WebResourceRequest request) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(request.getUrl().toString()).openConnection();
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(15000);
            connection.setRequestProperty("Referer", "https://voge-pocket-sr450x.netlify.app/");
            connection.setRequestProperty("Accept", "application/json");
            int code = connection.getResponseCode();
            InputStream body = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
            if (body == null) body = new ByteArrayInputStream(new byte[0]);
            Map<String, String> out = new HashMap<>();
            out.put("Access-Control-Allow-Origin", "https://" + MainActivity.HOST);
            out.put("Cache-Control", "no-store");
            String reason = connection.getResponseMessage();
            return new WebResourceResponse("application/json", "utf-8", code, reason == null || reason.isEmpty() ? "OK" : reason, out, body);
        } catch (IOException e) {
            if (connection != null) connection.disconnect();
            return null;
        }
    }

    // ---------- a few seconds of a clip, for «Il film del giro» ----------
    /**
     * /part/SD/….MP4?from=&to= : those bytes as a whole answer. Asked in the address and not with a Range header, because the
     * WebView applies that header by itself to what the app answers, and would skip them twice. X-Total: the size of the clip.
     */
    private WebResourceResponse part(String path, Uri address) {
        if (!DVR_PATH.matcher(path).matches()) return status(404, "Not found");
        HttpURLConnection connection = null;
        try {
            long from = Long.parseLong(address.getQueryParameter("from")), to = Long.parseLong(address.getQueryParameter("to"));
            if (from < 0 || to < from || to - from > 8L * 1024 * 1024) return status(400, "Bad Request");
            connection = activity.dashcam.part(path, from, to);
            int code = connection.getResponseCode();
            if (code == 404) { connection.disconnect(); return status(404, "Not found"); }
            if (code != 200 && code != 206) { connection.disconnect(); return status(502, "Bad Gateway"); }
            InputStream body = connection.getInputStream();
            long total = -1;
            if (code == 206) {
                String range = connection.getHeaderField("Content-Range");
                int slash = range == null ? -1 : range.lastIndexOf('/');
                if (slash > 0) try { total = Long.parseLong(range.substring(slash + 1).trim()); } catch (NumberFormatException ignored) { }
            } else {
                total = connection.getContentLengthLong();                          // it doesn't know how to give a part: skip to it
                for (long left = from; left > 0; ) { long n = body.skip(left); if (n <= 0) break; left -= n; }
            }
            Map<String, String> out = new HashMap<>();
            out.put("Cache-Control", "no-store");
            out.put("X-Total", String.valueOf(total));
            return new WebResourceResponse("application/octet-stream", null, 200, "OK", out, new Limited(body, to - from + 1));
        } catch (IOException | RuntimeException e) {
            if (connection != null) connection.disconnect();
            return status(503, "Service Unavailable");
        }
    }

    // ---------- clips streamed from the dashcam ----------
    private WebResourceResponse dvr(String path, Map<String, String> headers) {
        if (!DVR_PATH.matcher(path).matches()) return status(404, "Not found");
        try {
            Network network = activity.dashcam.network();
            HttpURLConnection connection = (HttpURLConnection) network.openConnection(new URL("http://" + CameraDvr.HOST + path), Proxy.NO_PROXY);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(15000);
            connection.setRequestProperty("Accept-Encoding", "identity");
            String range = header(headers, "Range");
            if (range != null) connection.setRequestProperty("Range", range);
            int code = connection.getResponseCode();
            if (code != 200 && code != 206) { connection.disconnect(); return status(502, "Dashcam " + code); }
            Map<String, String> out = new HashMap<>();
            out.put("Accept-Ranges", "bytes");
            out.put("Cache-Control", "no-store");
            String length = connection.getHeaderField("Content-Length");
            if (length != null) out.put("Content-Length", length);
            String contentRange = connection.getHeaderField("Content-Range");
            if (contentRange != null) out.put("Content-Range", contentRange);
            return new WebResourceResponse("video/mp4", null, code, code == 206 ? "Partial Content" : "OK", out, connection.getInputStream());
        } catch (IOException e) {
            return status(503, "Dashcam non raggiungibile");
        }
    }
}
