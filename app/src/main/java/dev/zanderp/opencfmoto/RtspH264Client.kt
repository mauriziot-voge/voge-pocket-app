// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.util.Base64
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.SocketFactory

/**
 * Minimal RTSP client for one H.264 video track, RTP interleaved over the RTSP TCP connection
 * (no UDP: the DVR answers it, and one socket is easy to bind to the DVR's Wi-Fi network).
 *
 * Written for the Voge DVR (AIT "Video streaming by the AIT Streamer", rtsp://192.72.1.1:554/liveRTSP/v1),
 * whose Session header is "ID; timeout = 60" (spaces) — a format stricter parsers refuse.
 *
 * [run] blocks until [close] or an error; access units (Annex-B, start codes included) go to [onAccessUnit].
 */
class RtspH264Client(
    private val url: String,
    private val socketFactory: SocketFactory,
    private val log: (String) -> Unit,
) {
    /** [kind]: "h264", "jpeg", or "" when there is no video track we can show. */
    class Sdp(val control: String?, val sps: ByteArray?, val pps: ByteArray?, val kind: String = "h264")

    @Volatile private var socket: Socket? = null
    @Volatile private var closed = false
    private var cseq = 0
    private var kind = "h264"
    private var session: String? = null
    private lateinit var out: OutputStream
    private lateinit var input: DataInputStream

    /** Called once after DESCRIBE with the SPS/PPS from the SDP (may be null: then they come in-band). */
    var onSdp: ((Sdp) -> Unit)? = null
    /** One complete access unit (Annex-B) and its RTP timestamp in microseconds. */
    var onAccessUnit: ((ByteArray, Long) -> Unit)? = null
    /** Pictures that arrived with pieces missing and weren't passed on, so far. */
    @Volatile var torn = 0; private set

    /** Only ask what the stream is: its [Sdp], or null when the path does not exist (or does not answer in [timeoutMs]). */
    fun describe(timeoutMs: Int = 2000): Sdp? {
        val u = java.net.URI(url)
        val s = socketFactory.createSocket()
        socket = s
        return try {
            s.connect(InetSocketAddress(u.host, if (u.port > 0) u.port else 554), timeoutMs)
            s.soTimeout = timeoutMs
            out = s.getOutputStream(); input = DataInputStream(BufferedInputStream(s.getInputStream()))
            val d = request("DESCRIBE", url, "Accept: application/sdp\r\n")
            if (d.status == 200) parseSdp(d.body) else null
        } catch (_: Exception) { null } finally { try { s.close() } catch (_: Exception) {} }
    }

    fun close() {
        closed = true
        try { socket?.close() } catch (_: Exception) {}
    }

    fun run() {
        val u = java.net.URI(url)
        val host = u.host
        val port = if (u.port > 0) u.port else 554
        val s = socketFactory.createSocket()
        socket = s
        if (closed) { s.close(); return }
        s.tcpNoDelay = true
        s.connect(InetSocketAddress(host, port), 5000)
        s.soTimeout = 8000
        out = s.getOutputStream()
        input = DataInputStream(BufferedInputStream(s.getInputStream(), 64 * 1024))
        try {
            request("OPTIONS", url)
            val desc = request("DESCRIBE", url, "Accept: application/sdp\r\n")
            if (desc.status != 200) throw IllegalStateException("DESCRIBE ${desc.status}")
            val base = desc.headers["content-base"]?.trim() ?: url
            val sdp = parseSdp(desc.body)
            kind = sdp.kind
            onSdp?.invoke(sdp)
            val trackUrl = resolveControl(base, sdp.control)
            val setup = request("SETUP", trackUrl, "Transport: RTP/AVP/TCP;unicast;interleaved=0-1\r\n")
            if (setup.status != 200) throw IllegalStateException("SETUP ${setup.status}")
            session = setup.headers["session"]?.substringBefore(';')?.trim()
            val timeoutS = setup.headers["session"]?.substringAfter("timeout", "")?.filter { it.isDigit() }?.toIntOrNull() ?: 60
            val play = request("PLAY", base, "Range: npt=0.000-\r\n")
            if (play.status != 200) throw IllegalStateException("PLAY ${play.status}")
            log("[CAM] RTSP playing $trackUrl (session timeout ${timeoutS}s)")
            s.soTimeout = 3000   // 25 pictures a second: three seconds of silence are a dashcam that has stopped, not a slow one
            readLoop(base, (timeoutS * 1000L / 3).coerceIn(5_000L, 30_000L))
        } finally {
            if (!closed) try { sendOnly("TEARDOWN", url) } catch (_: Exception) {}
            try { s.close() } catch (_: Exception) {}
        }
    }

    private class Response(val status: Int, val headers: Map<String, String>, val body: String)

    private fun sendOnly(method: String, target: String, extra: String = "") {
        cseq++
        val sb = StringBuilder("$method $target RTSP/1.0\r\nCSeq: $cseq\r\nUser-Agent: Plancia\r\n")
        session?.let { sb.append("Session: $it\r\n") }
        sb.append(extra).append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        out.flush()
    }

    private fun request(method: String, target: String, extra: String = ""): Response {
        sendOnly(method, target, extra)
        while (true) {
            val first = input.readUnsignedByte()
            if (first == '$'.code) { skipInterleaved(); continue }
            return readResponse(first)
        }
    }

    private fun readLine(firstByte: Int = -1): String {
        val b = ByteArrayOutputStream()
        if (firstByte >= 0) b.write(firstByte)
        while (true) {
            val c = input.readUnsignedByte()
            if (c == '\n'.code) break
            if (c != '\r'.code) b.write(c)
            if (b.size() > 8192) throw IllegalStateException("RTSP line too long")
        }
        return b.toString(Charsets.ISO_8859_1.name())
    }

    private fun readResponse(firstByte: Int): Response {
        val status = readLine(firstByte)
        if (!status.startsWith("RTSP/")) throw IllegalStateException("not RTSP: ${status.take(60)}")
        val code = status.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
        val headers = HashMap<String, String>()
        while (true) {
            val line = readLine()
            if (line.isEmpty()) break
            val i = line.indexOf(':')
            if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
        }
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        val body = if (len > 0) ByteArray(len).also { input.readFully(it) }.toString(Charsets.ISO_8859_1) else ""
        return Response(code, headers, body)
    }

    private fun skipInterleaved() {
        input.readUnsignedByte()
        val len = input.readUnsignedShort()
        input.skipBytes(len)
    }

    private fun readLoop(base: String, keepAliveMs: Long) {
        var lastKeepAlive = System.currentTimeMillis()
        val h264 = H264Depacketizer(onTorn = { torn++ }) { au, ts -> onAccessUnit?.invoke(au, ts) }
        val jpeg = JpegDepacketizer { pic, ts -> onAccessUnit?.invoke(pic, ts) }
        var buf = ByteArray(2048)
        while (!closed) {
            val now = System.currentTimeMillis()
            if (now - lastKeepAlive >= keepAliveMs) {
                sendOnly("GET_PARAMETER", base)   // its reply is read (and ignored) below
                lastKeepAlive = now
            }
            val first = input.readUnsignedByte()
            if (first != '$'.code) { readResponse(first); continue }
            val channel = input.readUnsignedByte()
            val len = input.readUnsignedShort()
            if (len > buf.size) buf = ByteArray(len)
            input.readFully(buf, 0, len)
            if (channel == 0) { if (kind == "jpeg") jpeg.onRtp(buf, len) else h264.onRtp(buf, len) }
        }
    }

    companion object {
        fun resolveControl(base: String, control: String?): String {
            if (control.isNullOrBlank() || control == "*") return base
            if (control.startsWith("rtsp://", ignoreCase = true)) return control
            return if (base.endsWith("/")) base + control else "$base/$control"
        }

        /** First H.264 video track: its a=control and the SPS/PPS from sprop-parameter-sets. */
        fun parseSdp(sdp: String): Sdp {
            var inVideo = false
            var control: String? = null
            var sps: ByteArray? = null
            var pps: ByteArray? = null
            var kind = ""
            for (raw in sdp.lines()) {
                val line = raw.trim()
                if (line.startsWith("m=")) { if (inVideo && control != null) break; inVideo = line.startsWith("m=video"); if (inVideo && line.trim().split(' ').drop(3).contains("26")) kind = "jpeg" }
                if (!inVideo) continue
                if (line.startsWith("a=rtpmap:")) { if (line.contains("H264", true)) kind = "h264" else if (line.contains("JPEG", true)) kind = "jpeg" }
                if (line.startsWith("a=control:")) control = line.removePrefix("a=control:").trim()
                val sp = Regex("sprop-parameter-sets=([^;\\s]+)").find(line)?.groupValues?.get(1)
                if (sp != null) {
                    val parts = sp.split(',').mapNotNull { p -> try { Base64.decode(p, Base64.DEFAULT) } catch (_: Exception) { null } }
                    sps = parts.firstOrNull { it.isNotEmpty() && (it[0].toInt() and 0x1f) == 7 }
                    pps = parts.firstOrNull { it.isNotEmpty() && (it[0].toInt() and 0x1f) == 8 }
                }
            }
            return Sdp(control, sps, pps, kind)
        }
    }
}

/**
 * RTP (RFC 6184) → H.264 access units. Handles single NAL, STAP-A and FU-A, which is what the DVR
 * sends. An access unit ends at the RTP marker bit or when the timestamp changes; a lost FU-A
 * fragment drops that NAL, and with it the whole picture unless a slice of its keyframe is there: half a picture teaches the
 * decoder nothing, and on 29 December 2026 ten minutes of them slowed the map down and in the end stopped the decoder.
 */
class H264Depacketizer(private val onTorn: () -> Unit = {}, private val emit: (ByteArray, Long) -> Unit) {
    /** Something of the picture being put together is missing. */
    private var tornNow = false
    private var hasKey = false
    // The stream's own description doesn't change during a ride: one that differs is a damaged packet (it asked the decoder
    // for a picture of 144 x 60), unless it keeps saying the same thing.
    private var sps: ByteArray? = null
    private var odd: ByteArray? = null
    private var oddSeen = 0

    private fun nal(b: ByteArray, from: Int, n: Int) {
        if (n <= 0) return
        when (b[from].toInt() and 0x1f) {
            5 -> hasKey = true
            7 -> {
                val s = b.copyOfRange(from, from + n); val known = sps
                if (known == null) sps = s
                else if (!s.contentEquals(known)) {
                    if (odd?.contentEquals(s) == true) oddSeen++ else { odd = s; oddSeen = 1 }
                    if (oddSeen < 3) { tornNow = true; return }
                    sps = s; oddSeen = 0
                }
            }
        }
        startCode(); au.write(b, from, n)
    }

    private val au = ByteArrayOutputStream(256 * 1024)
    private var auTs = -1L
    private val fu = ByteArrayOutputStream(256 * 1024)
    private var fuOk = false
    private var lastSeq = -1
    private var tsBase = -1L

    private fun startCode() { au.write(0); au.write(0); au.write(0); au.write(1) }

    private fun flush() {
        if (tornNow && !hasKey) onTorn()
        else if (au.size() > 0 && auTs >= 0) {
            if (tsBase < 0) tsBase = auTs
            val us = ((auTs - tsBase) and 0xffffffffL) * 1000L / 90L   // 90 kHz clock
            emit(au.toByteArray(), us)
        }
        au.reset(); tornNow = false; hasKey = false
    }

    fun onRtp(p: ByteArray, len: Int) {
        if (len < 12 || (p[0].toInt() and 0xc0) != 0x80) return
        val cc = p[0].toInt() and 0x0f
        val ext = (p[0].toInt() and 0x10) != 0
        val pad = (p[0].toInt() and 0x20) != 0
        val marker = (p[1].toInt() and 0x80) != 0
        val seq = ((p[2].toInt() and 0xff) shl 8) or (p[3].toInt() and 0xff)
        val ts = ((p[4].toLong() and 0xff) shl 24) or ((p[5].toLong() and 0xff) shl 16) or
            ((p[6].toLong() and 0xff) shl 8) or (p[7].toLong() and 0xff)
        var off = 12 + cc * 4
        var end = len
        if (ext) {
            if (off + 4 > len) return
            val extLen = ((p[off + 2].toInt() and 0xff) shl 8) or (p[off + 3].toInt() and 0xff)
            off += 4 + extLen * 4
        }
        if (pad) end -= (p[len - 1].toInt() and 0xff)
        if (off >= end) return
        val gap = lastSeq >= 0 && seq != ((lastSeq + 1) and 0xffff)
        lastSeq = seq
        // A lost packet: a FU in progress is no good any more, and neither is a picture that hadn't been completed.
        if (gap) { if (ts == auTs || fuOk || au.size() > 0) tornNow = true; fuOk = false }
        if (auTs >= 0 && ts != auTs) flush()
        auTs = ts
        val type = p[off].toInt() and 0x1f
        when (type) {
            in 1..23 -> nal(p, off, end - off)
            24 -> {   // STAP-A
                var i = off + 1
                while (i + 2 <= end) {
                    val n = ((p[i].toInt() and 0xff) shl 8) or (p[i + 1].toInt() and 0xff)
                    i += 2
                    if (n <= 0 || i + n > end) break
                    nal(p, i, n)
                    i += n
                }
            }
            28 -> {   // FU-A
                if (off + 2 > end) return
                val fuHeader = p[off + 1].toInt()
                val start = (fuHeader and 0x80) != 0
                val stop = (fuHeader and 0x40) != 0
                if (start) {
                    fu.reset()
                    fu.write((p[off].toInt() and 0xe0) or (fuHeader and 0x1f))
                    fuOk = true
                }
                if (fuOk) fu.write(p, off + 2, end - off - 2) else tornNow = true
                if (stop && fuOk) {
                    val whole = fu.toByteArray(); nal(whole, 0, whole.size)
                    fu.reset(); fuOk = false
                }
            }
        }
        if (marker) flush()
    }
}
