// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Voge Pocket TFT, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.net.Network
import java.net.InetSocketAddress
import javax.net.SocketFactory

/** Questions to the dashcam: its live settings and which live streams it has. The answers also go in the report. */
object DvrStreams {
    private fun cgi(net: Network?, host: String, query: String): String? = try {
        (net?.socketFactory ?: SocketFactory.getDefault()).createSocket().use { s ->
            s.connect(InetSocketAddress(host, 80), 2500); s.soTimeout = 2500
            s.getOutputStream().apply { write("GET /cgi-bin/Config.cgi?$query HTTP/1.0\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1)); flush() }
            val t = s.getInputStream().readBytes().toString(Charsets.ISO_8859_1)
            if (t.substringBefore("\r\n").contains(" 200")) t.substringAfter("\r\n\r\n", "") else null
        }
    } catch (_: Exception) { null }

    /** One property, or null when the dashcam does not know it. */
    fun value(net: Network?, host: String, property: String): String? =
        cgi(net, host, "action=get&property=$property")?.lines()?.firstOrNull { it.startsWith("$property=") }?.substringAfter('=')?.trim()

    fun set(net: Network?, host: String, property: String, value: String): Boolean {
        val r = cgi(net, host, "action=set&property=$property&value=$value")?.trim()
        LogBus.log("[CAM] set $property=$value → ${r?.replace('\n', ' ')?.take(80) ?: "no answer"}")
        return r != null && r.lines().firstOrNull()?.trim() == "0"
    }

    /** The live streams that really exist (path, "h264" or "jpeg"), the likeliest second cameras first. */
    fun explore(net: Network?, host: String, names: List<String>): List<Pair<String, String>> {
        val f = net?.socketFactory ?: SocketFactory.getDefault()
        val found = names.mapNotNull { p -> RtspH264Client("rtsp://$host:554/liveRTSP/$p", f) { }.describe(1500)?.kind?.takeIf { it.isNotEmpty() }?.let { p to it } }
        return found.sortedBy { if (it.second == "h264") 0 else 1 }
    }

    private fun flat(s: String?) = s?.trim()?.replace("\r", "")?.replace('\n', ' ') ?: "no answer"
}
