// SPDX-License-Identifier: AGPL-3.0-or-later
// DVR protocol adapted from RidePasca v0.6.3 / OpenCfMoto. See NOTICE and LICENSE.
package it.vogepocket.app;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class CameraDvr {
    static final String HOST = "192.72.1.1";
    static final String LIVE_URL = "rtsp://" + HOST + ":554/liveRTSP/v1";
    private static final String CGI = "/cgi-bin/Config.cgi";
    private static final int PAGE_SIZE = 16;
    private static final int MAX_PAGES = 60;
    private static final int MAX_CATALOG_BYTES = 512 * 1024;
    private static final Pattern FILE = Pattern.compile("<file>(.*?)</file>", Pattern.DOTALL);
    private static final Pattern VALID_PATH = Pattern.compile(
            "/SD/(?:[A-Za-z0-9_-]+/){1,6}[A-Za-z0-9_-]+\\.MP4", Pattern.CASE_INSENSITIVE);
    private static final Pattern SECONDS = Pattern.compile("\\btime=\"([0-9.]+)\"");
    private static final Pattern FRONT_SUFFIX = Pattern.compile("F(\\.MP4)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern FRONT_DIRECTORY = Pattern.compile("/F/", Pattern.CASE_INSENSITIVE);

    enum Camera {
        FRONT("front", "Anteriore"), REAR("rear", "Posteriore");

        final String value;
        final String label;

        Camera(String value, String label) {
            this.value = value;
            this.label = label;
        }
    }

    enum Folder {
        NORMAL("Normali", "DCIM", "Normal"), EVENT("Eventi", "Event");

        final String label;
        final String[] properties;

        Folder(String label, String... properties) {
            this.label = label;
            this.properties = properties;
        }
    }

    interface HttpConnection {
        HttpURLConnection open(URL url) throws IOException;
    }

    interface Progress {
        void onBytes(long copied, long expected);
    }

    static final class Clip {
        private final String path;
        final String time;
        final double seconds;
        final long size;

        private Clip(String path, String time, double seconds, long size) {
            this.path = path;
            this.time = time;
            this.seconds = seconds;
            this.size = size;
        }

        String path(Camera camera) {
            if (camera == Camera.FRONT) return path;
            return FRONT_SUFFIX.matcher(FRONT_DIRECTORY.matcher(path).replaceFirst("/R/")).replaceFirst("R$1");
        }

        String name(Camera camera) {
            String chosen = path(camera);
            return chosen.substring(chosen.lastIndexOf('/') + 1);
        }
    }

    private final URI origin;
    private final HttpConnection connection;

    CameraDvr(URI origin, HttpConnection connection) {
        this.origin = origin;
        this.connection = connection;
    }

    void choose(Camera camera) throws IOException {
        String path = CGI + "?action=set&property=Camera.Preview.Source.1.Camid&value=" + camera.value;
        HttpURLConnection request = open(path);
        try {
            requireOk(request, "Cambio camera");
            try (InputStream body = request.getInputStream()) {
                String first = readSmall(body, 64 * 1024).split("\\R", 2)[0].trim();
                if (first.matches("-?\\d+") && !first.equals("0")) {
                    throw new IOException("La dashcam ha rifiutato il cambio camera.");
                }
            }
        } finally {
            request.disconnect();
        }
    }

    /** What the dashcam's own clock says, "yyyy-MM-dd HH:mm:ss", or "" if it won't tell. Only reads. */
    String clock() throws InterruptedIOException {
        HttpURLConnection request = null;
        try {
            request = open(CGI + "?action=get&property=Camera.Preview.MJPEG.TimeStamp.*");
            if (request.getResponseCode() != HttpURLConnection.HTTP_OK) return "";
            String text;
            try (InputStream body = request.getInputStream()) { text = readSmall(body, 8 * 1024); }
            int[] parts = new int[6];
            String[] names = {"year", "month", "day", "hour", "minute", "second"};
            for (int i = 0; i < 6; i++) {
                Matcher m = Pattern.compile("TimeStamp\\." + names[i] + "\\s*=\\s*(\\d{1,4})", Pattern.CASE_INSENSITIVE).matcher(text);
                if (!m.find()) return "";
                parts[i] = Integer.parseInt(m.group(1));
            }
            if (parts[0] < 100) parts[0] += 2000;
            return String.format(Locale.ROOT, "%04d-%02d-%02d %02d:%02d:%02d", parts[0], parts[1], parts[2], parts[3], parts[4], parts[5]);
        } catch (InterruptedIOException stopped) {
            if (Thread.currentThread().isInterrupted()) throw stopped;
            return "";
        } catch (IOException | RuntimeException silent) {
            return "";
        } finally {
            if (request != null) request.disconnect();
        }
    }

    List<Clip> list(Folder folder) throws IOException {
        for (String property : folder.properties) {
            LinkedHashMap<String, Clip> found = new LinkedHashMap<>();
            int offset = 0;
            boolean supported = true;
            for (int page = 0; page < MAX_PAGES; page++) {
                String path = CGI + "?action=dir&property=" + property + "&format=all&count="
                        + PAGE_SIZE + "&from=" + offset;
                HttpURLConnection request = open(path);
                Catalog batch;
                try {
                    if (request.getResponseCode() == HttpURLConnection.HTTP_NOT_FOUND) {
                        supported = page > 0;
                        break;
                    }
                    requireOk(request, "Elenco " + folder.label.toLowerCase(Locale.ROOT));
                    try (InputStream body = request.getInputStream()) {
                        batch = parse(readSmall(body, MAX_CATALOG_BYTES));
                    }
                } finally {
                    request.disconnect();
                }
                int before = found.size();
                for (Clip clip : batch.clips) found.putIfAbsent(clip.path, clip);
                if (batch.rows < PAGE_SIZE || found.size() == before) break;
                offset += batch.rows;
            }
            if (supported) {
                List<Clip> result = new ArrayList<>(found.values());
                result.sort(Comparator.comparing((Clip clip) -> clip.time).reversed());
                return result;
            }
        }
        throw new IOException("Il DVR non ha restituito l’elenco " + folder.label.toLowerCase(Locale.ROOT) + ".");
    }

    void copy(Clip clip, Camera camera, OutputStream destination, Progress progress) throws IOException {
        String path = clip.path(camera);
        if (!VALID_PATH.matcher(path).matches()) throw new IOException("Percorso del filmato non valido.");
        HttpURLConnection request = open(path);
        try {
            requireOk(request, "Download");
            long expected = request.getContentLengthLong();
            if (expected < 0 && camera == Camera.FRONT && clip.size > 0) expected = clip.size;
            progress.onBytes(0, expected);
            long copied = 0;
            try (InputStream body = request.getInputStream()) {
                byte[] header = readPrefix(body, 12);
                if (header.length < 12 || !isVideoHeader(header)) {
                    throw new IOException("La dashcam non ha restituito un filmato MP4.");
                }
                destination.write(header);
                copied = header.length;
                byte[] buffer = new byte[128 * 1024];
                int count;
                while ((count = body.read(buffer)) != -1) {
                    checkCancelled();
                    destination.write(buffer, 0, count);
                    copied += count;
                    progress.onBytes(copied, expected);
                }
            }
            if (expected > 0 && copied != expected) throw new IOException("Copia del filmato incompleta.");
        } finally {
            request.disconnect();
        }
    }

    private HttpURLConnection open(String path) throws IOException {
        checkCancelled();
        HttpURLConnection request = connection.open(origin.resolve(path).toURL());
        request.setInstanceFollowRedirects(false);
        request.setConnectTimeout(5000);
        request.setReadTimeout(12000);
        request.setRequestProperty("Connection", "close");
        request.setRequestProperty("Accept-Encoding", "identity");
        return request;
    }

    private static void requireOk(HttpURLConnection request, String operation) throws IOException {
        int status = request.getResponseCode();
        if (status != HttpURLConnection.HTTP_OK) throw new IOException(operation + " · risposta DVR " + status);
    }

    private static boolean isVideoHeader(byte[] firstBytes) {
        String box = new String(firstBytes, 4, 4, StandardCharsets.US_ASCII);
        return box.equals("ftyp") || box.equals("moov") || box.equals("mdat") || box.equals("free");
    }

    private static byte[] readPrefix(InputStream stream, int count) throws IOException {
        byte[] prefix = new byte[count];
        int total = 0;
        while (total < count) {
            checkCancelled();
            int read = stream.read(prefix, total, count - total);
            if (read < 0) break;
            total += read;
        }
        return total == count ? prefix : java.util.Arrays.copyOf(prefix, total);
    }

    private static String readSmall(InputStream stream, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] bytes = new byte[4096];
        int count;
        while ((count = stream.read(bytes)) != -1) {
            checkCancelled();
            if (out.size() + count > limit) throw new IOException("Risposta DVR troppo grande.");
            out.write(bytes, 0, count);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static Catalog parse(String xml) throws IOException {
        Matcher members = FILE.matcher(xml);
        List<Clip> clips = new ArrayList<>();
        int rows = 0;
        while (members.find()) {
            rows++;
            String member = members.group(1);
            String path = field(member, "name");
            if (!VALID_PATH.matcher(path).matches()) continue;
            Matcher duration = SECONDS.matcher(member);
            double seconds = duration.find() ? decimal(duration.group(1)) : 0;
            clips.add(new Clip(path, field(member, "time"), seconds, integer(field(member, "size"))));
        }
        if (rows == 0 && !xml.contains("<amount")) {
            throw new IOException("La dashcam non ha restituito un elenco riconoscibile.");
        }
        return new Catalog(rows, clips);
    }

    private static String field(String block, String tag) {
        Matcher matcher = Pattern.compile("<" + tag + ">(.*?)</" + tag + ">", Pattern.DOTALL).matcher(block);
        return matcher.find() ? matcher.group(1).trim() : "";
    }

    private static double decimal(String chars) {
        try { return Double.parseDouble(chars); }
        catch (NumberFormatException ignored) { return 0; }
    }

    private static long integer(String chars) {
        try { return Long.parseLong(chars); }
        catch (NumberFormatException ignored) { return 0; }
    }

    static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Operazione interrotta.");
    }

    private static final class Catalog {
        final int rows;
        final List<Clip> clips;

        Catalog(int rows, List<Clip> clips) {
            this.rows = rows;
            this.clips = clips;
        }
    }
}
