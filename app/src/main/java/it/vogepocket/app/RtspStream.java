// SPDX-License-Identifier: AGPL-3.0-or-later
// Adapted from RtspH264Client in RidePasca v0.6.3 / OpenCfMoto. See NOTICE.
package it.vogepocket.app;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.SocketFactory;

final class RtspStream implements AutoCloseable {
    private static final Pattern PARAMETER_SETS = Pattern.compile("sprop-parameter-sets=([^;\\s]+)");
    private static final Pattern SESSION_TIMEOUT = Pattern.compile("timeout\\s*=\\s*(\\d{1,5})");

    interface Video extends RtpAvc.Receiver {
        void onParameters(byte[] sps, byte[] pps) throws IOException;
    }

    private final URI address;
    private final SocketFactory socketFactory;
    private volatile Socket socket;
    private volatile boolean closed;
    private DataInputStream input;
    private OutputStream output;
    private String session;
    private int sequence;

    RtspStream(URI address, SocketFactory sockets) {
        this.address = address;
        this.socketFactory = sockets;
    }

    void play(Video receiver) throws IOException {
        try (Socket connection = socketFactory.createSocket()) {
            socket = connection;
            if (closed) return;
            connection.setTcpNoDelay(true);
            connection.connect(new InetSocketAddress(address.getHost(), port(address)), 5000);
            connection.setSoTimeout(8000);
            input = new DataInputStream(new BufferedInputStream(connection.getInputStream(), 64 * 1024));
            output = connection.getOutputStream();
            try {
                start(receiver);
            } finally {
                if (!closed && session != null) {
                    try { send("TEARDOWN", address, ""); }
                    catch (IOException ignored) { }
                }
            }
        } finally {
            socket = null;
        }
    }

    private void start(Video receiver) throws IOException {
        request("OPTIONS", address, "");
        Reply description = request("DESCRIBE", address, "Accept: application/sdp\r\n");
        requireOk(description, "Anteprima");
        Track track = parseTrack(description.body);
        receiver.onParameters(track.sps, track.pps);

        URI base = safeTarget(description.headers.get("content-base"), address);
        URI control = track.control == null || track.control.equals("*") ? base : controlUri(base, track.control);
        Reply setup = request("SETUP", control, "Transport: RTP/AVP/TCP;unicast;interleaved=0-1\r\n");
        requireOk(setup, "Collegamento video");
        String header = setup.headers.getOrDefault("session", "");
        session = header.split(";", 2)[0].trim();
        if (session.isEmpty()) throw new IOException("Sessione video del DVR assente.");
        Matcher timeout = SESSION_TIMEOUT.matcher(header);
        long interval = timeout.find() ? Integer.parseInt(timeout.group(1)) * 1000L / 3 : 20000;
        Reply playing = request("PLAY", base, "Range: npt=0.000-\r\n");
        requireOk(playing, "Diretta");
        readVideo(base, TimeUnit.MILLISECONDS.toNanos(Math.max(5000, Math.min(30000, interval))), receiver);
    }

    private void readVideo(URI base, long interval, Video receiver) throws IOException {
        RtpAvc decoder = new RtpAvc(receiver);
        long lastKeepAlive = System.nanoTime();
        byte[] packet = new byte[65535];
        while (!closed) {
            CameraDvr.checkCancelled();
            if (System.nanoTime() - lastKeepAlive >= interval) {
                send("GET_PARAMETER", base, "");
                lastKeepAlive = System.nanoTime();
            }
            int first = input.readUnsignedByte();
            if (first == '$') {
                int channel = input.readUnsignedByte();
                int length = input.readUnsignedShort();
                input.readFully(packet, 0, length);
                if (channel == 0) decoder.packet(packet, length);
            } else {
                readReply(first);
            }
        }
    }

    private Reply request(String method, URI target, String headers) throws IOException {
        send(method, target, headers);
        while (true) {
            int first = input.readUnsignedByte();
            if (first != '$') return readReply(first);
            input.readUnsignedByte();
            int length = input.readUnsignedShort();
            input.readFully(new byte[length]);
        }
    }

    private void send(String method, URI target, String headers) throws IOException {
        String sessionHeader = session == null ? "" : "Session: " + session + "\r\n";
        String message = method + " " + target.toASCIIString() + " RTSP/1.0\r\nCSeq: " + (++sequence)
                + "\r\nUser-Agent: VogePocketDashcam\r\n" + sessionHeader + headers + "\r\n";
        output.write(message.getBytes(StandardCharsets.US_ASCII));
        output.flush();
    }

    private Reply readReply(int first) throws IOException {
        String[] status = readLine(first).split(" +", 3);
        if (status.length < 2 || !status[0].startsWith("RTSP/")) throw new IOException("Risposta DVR non valida.");
        Map<String, String> headers = new HashMap<>();
        for (int i = 0; i < 64; i++) {
            String header = readLine(-1);
            if (header.isEmpty()) {
                try {
                    int length = Integer.parseInt(headers.getOrDefault("content-length", "0"));
                    if (length < 0 || length > 65536) throw new IOException("Risposta video troppo grande.");
                    byte[] content = new byte[length];
                    input.readFully(content);
                    return new Reply(Integer.parseInt(status[1]), headers,
                            new String(content, StandardCharsets.ISO_8859_1));
                } catch (NumberFormatException invalid) {
                    throw new IOException("Risposta RTSP non riconosciuta.", invalid);
                }
            }
            int colon = header.indexOf(':');
            if (colon > 0) headers.put(header.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                    header.substring(colon + 1).trim());
        }
        throw new IOException("Intestazioni RTSP troppo lunghe.");
    }

    private String readLine(int first) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        if (first >= 0) line.write(first);
        while (line.size() < 8192) {
            int value = input.readUnsignedByte();
            if (value == '\n') return new String(line.toByteArray(), StandardCharsets.ISO_8859_1);
            if (value != '\r') line.write(value);
        }
        throw new IOException("Riga RTSP troppo lunga.");
    }

    private URI controlUri(URI base, String control) {
        if (control.startsWith("rtsp://")) return safeTarget(control, base);
        String root = base.toASCIIString();
        return safeTarget(root + (root.endsWith("/") ? "" : "/") + control, base);
    }

    private URI safeTarget(String candidate, URI fallback) {
        if (candidate == null) return fallback;
        try {
            URI uri = URI.create(candidate);
            if ("rtsp".equalsIgnoreCase(uri.getScheme()) && address.getHost().equalsIgnoreCase(uri.getHost())
                    && port(uri) == port(address) && uri.getUserInfo() == null) return uri;
        } catch (IllegalArgumentException ignored) { }
        return fallback;
    }

    private static int port(URI uri) {
        return uri.getPort() < 0 ? 554 : uri.getPort();
    }

    private static void requireOk(Reply reply, String operation) throws IOException {
        if (reply.status != 200) throw new IOException(operation + " · risposta DVR " + reply.status);
    }

    private static Track parseTrack(String description) throws IOException {
        boolean video = false;
        Track track = null;
        for (String row : description.split("\\r?\\n")) {
            String line = row.trim();
            if (line.startsWith("m=")) {
                if (video) break;
                video = line.startsWith("m=video ");
                if (video) track = new Track();
            }
            if (!video) continue;
            if (line.startsWith("a=control:")) track.control = line.substring("a=control:".length()).trim();
            Matcher parameters = PARAMETER_SETS.matcher(line);
            if (parameters.find()) {
                for (String value : parameters.group(1).split(",")) {
                    try {
                        byte[] nal = Base64.getDecoder().decode(value);
                        int type = nal.length == 0 ? 0 : nal[0] & 0x1f;
                        if (type == 7) track.sps = nal;
                        if (type == 8) track.pps = nal;
                    } catch (IllegalArgumentException ignored) { }
                }
            }
        }
        if (track == null) throw new IOException("Il DVR non ha annunciato una traccia video.");
        return track;
    }

    @Override public void close() {
        closed = true;
        Socket current = socket;
        if (current != null) {
            try { current.close(); }
            catch (IOException ignored) { }
        }
    }

    private static final class Track {
        String control;
        byte[] sps;
        byte[] pps;
    }

    private static final class Reply {
        final int status;
        final Map<String, String> headers;
        final String body;

        Reply(int status, Map<String, String> headers, String body) {
            this.status = status;
            this.headers = headers;
            this.body = body;
        }
    }
}
