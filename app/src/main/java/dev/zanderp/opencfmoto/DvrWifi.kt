// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.SystemClock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Joins the dashcam's own Wi-Fi from inside the app, next to the Wi-Fi Direct link to the dash: name and password are
 * typed once and stay on this phone (never in backups or in the shared report). Android asks to confirm the network the
 * first time only. The network belongs to this app alone: the phone keeps its mobile data for maps and music.
 */
object DvrWifi {
    enum class State { IDLE, JOINING, READY, FAILED }
    private const val JOIN_MS = 14_000L
    private const val WINDOW_MS = 30_000L
    /** On top of [JOIN_MS], when the phone has seen the dashcam while we were asking: it is about to join it. */
    private const val MORE_MS = 9_000L
    private const val FRESH_MS = 6_500L

    @Volatile var state = State.IDLE
        private set(v) { if (field != v) { field = v; try { DvrLive.onChange?.invoke() } catch (_: Exception) {} } }
    /** Set while our own request holds the dashcam's network. */
    @Volatile var network: Network? = null
        private set
    private var callback: ConnectivityManager.NetworkCallback? = null

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("dvr_wifi", Context.MODE_PRIVATE)
    fun ssid(ctx: Context) = prefs(ctx).getString("ssid", null).orEmpty()
    /** Rehearsals only, where there is no Wi-Fi of a dashcam: 1 = it has gone away, 2 = it is there again. */
    @Volatile var testAway = 0
    fun configured(ctx: Context) = testAway != 0 || (ssid(ctx).isNotEmpty() && prefs(ctx).contains("pwd"))

    fun save(ctx: Context, ssid: String, pwd: String) {
        prefs(ctx).edit().putString("ssid", ssid).putString("pwd", pwd).remove("bssid").apply()
        release(ctx)
        LogBus.log("[CAM] dashcam Wi-Fi saved (${if (pwd.isEmpty()) "open" else "with password"})")
    }

    /** The phone sees this network now, and it wants a password. False also when it isn't in sight: then nobody knows. */
    fun locked(ctx: Context, ssid: String): Boolean = testAway == 0 &&
        seen(wifi(ctx), ssid)?.capabilities.orEmpty().let { c -> listOf("WPA", "WEP", "PSK", "SAE").any { it in c } }

    /** An empty password saved for a network that wants one: up to 4.0 it was asked for as an open one, and never joined. */
    private fun passwordMissing(ctx: Context) = prefs(ctx).getString("pwd", "").isNullOrEmpty() && locked(ctx, ssid(ctx))

    fun forget(ctx: Context) {
        release(ctx); prefs(ctx).edit().clear().apply()
        if (Build.VERSION.SDK_INT >= 30) try { (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).let { it.removeNetworkSuggestions(it.networkSuggestions) } } catch (_: Exception) {}
    }

    /** The real dashcam (not a rehearsal on a computer), no network towards it, and nothing saved to join it. */
    fun needsSetup(ctx: Context): Boolean =
        DvrLive.host(ctx) == DvrLive.DEFAULT_HOST && !configured(ctx) && DvrLive.findNetwork(ctx, DvrLive.DEFAULT_HOST, quiet = true) == null

    /** Wi-Fi names around, strongest first, without the dash's own network: to pick the dashcam instead of typing it. */
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun nearby(ctx: Context): List<String> = try {
        val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        try { wm.startScan() } catch (_: Exception) {}
        val dash = BikeMemory.lastQr(ctx)?.ssid
        wm.scanResults.sortedByDescending { it.level }.mapNotNull { it.SSID?.takeIf { s -> s.isNotBlank() && s != dash && !s.startsWith("DIRECT-") } }.distinct()
            // Dashcams first: they are the ones with these words in the name.
            .sortedByDescending { s -> listOf("voge", "dvr", "cam", "carcam", "loncin").any { s.contains(it, ignoreCase = true) } }.take(12)
    } catch (_: Exception) { emptyList() }

    /**
     * The phone was joined to the dashcam by hand: its name is the right one. Kept when there was none, so that only the
     * password is missing, and when the one that was saved has never led to a dashcam (2 Jan 2027: a rider had written his
     * home's, and went on being told that the dashcam wasn't there).
     */
    @Suppress("DEPRECATION")
    fun learnName(ctx: Context) {
        val had = ssid(ctx)
        if (had.isNotEmpty() && prefs(ctx).getString("good", null) == had) return
        try {
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val s = wm.connectionInfo?.ssid?.trim('"')
            if (s.isNullOrBlank() || s == "<unknown ssid>" || s.startsWith("DIRECT-") || s == had) return
            prefs(ctx).edit().putString("ssid", s).apply()
            if (had.isNotEmpty()) { why = ""; LogBus.log("[CAM] the phone is in the dashcam's Wi-Fi under another name than the one saved: corrected") }
        } catch (_: Exception) {}
    }

    /** Why the last join failed: "", "notfound", "pwd", "refused". */
    @Volatile var why = ""; private set
    @Volatile private var waiter: CountDownLatch? = null
    /** The app's own page is in front: no window of Android over it. */
    val front: Boolean get() = AppVisibility.onTop

    /**
     * A request for a Wi-Fi that Android doesn't see at once opens its window «Ricerca dispositivi…» over whatever app is
     * open, and stays there (27 Dec 2026: over the chat he was writing in, with the scooter off). So a request is made only
     * over our own page, or with the screen off, when there is nobody to disturb. The same rule holds for [BikeWifi].
     */
    fun mayOpenWindow(ctx: Context): Boolean = AppVisibility.inForeground || !screenOn(ctx)
    fun screenOn(ctx: Context): Boolean = try { (ctx.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isInteractive } catch (_: Exception) { true }

    /** How well the phone hears the dashcam now, for the report: signal and speed of the link. */
    fun radio(ctx: Context): String {
        val n = DvrLive.findNetwork(ctx, DvrLive.DEFAULT_HOST, quiet = true) ?: return "?"
        val caps = ctx.getSystemService(ConnectivityManager::class.java)?.getNetworkCapabilities(n) ?: return "?"
        val i = caps.transportInfo as? android.net.wifi.WifiInfo
        return if (i != null && i.rssi > -127) "${i.rssi} dBm ${i.linkSpeed} Mbps" else if (caps.signalStrength != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED) "${caps.signalStrength} dBm" else "?"
    }

    /** What the phone sees of the dashcam's network right now (its own scan list). */
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun seen(wm: WifiManager, ssid: String): ScanResult? = try { wm.scanResults.filter { it.SSID == ssid }.maxByOrNull { it.timestamp } } catch (_: Exception) { null }
    private fun ageMs(r: ScanResult) = SystemClock.elapsedRealtime() - r.timestamp / 1000
    private fun wifi(ctx: Context) = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    /**
     * The rule found on 23 Dec 2026 on a Galaxy Z Flip7, in twenty attempts: Android acts on our request only if the
     * dashcam's network is in a recent list, and while the dash is connected the phone renews no list, whatever one asks.
     * Fresh: joined in one second. Not fresh: never. How recent: in his logs up to 30 Dec, five out of five up to 6 s, none
     * out of five from 8 s on.
     */
    fun fresh(ctx: Context): Boolean = testAway == 0 && seen(wifi(ctx), ssid(ctx))?.let { ageMs(it) < FRESH_MS } == true

    /** Asks the phone to renew its list of networks. Android allows four of these every two minutes. */
    @Suppress("DEPRECATION")
    fun look(ctx: Context): Boolean = try { wifi(ctx).startScan() } catch (_: Exception) { false }

    /** Age of the newest entry in the phone's list of networks. */
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun listAgeMs(ctx: Context): Long = try { wifi(ctx).scanResults.minOfOrNull { ageMs(it) } ?: Long.MAX_VALUE } catch (_: Exception) { Long.MAX_VALUE }

    /** For the report: how the dashcam's network looks to the phone now. */
    fun sight(ctx: Context): String = describe(wifi(ctx), ssid(ctx))

    @Suppress("DEPRECATION")
    private fun describe(wm: WifiManager, ssid: String): String {
        val all = try { wm.scanResults } catch (_: Exception) { emptyList<ScanResult>() }
        val r = seen(wm, ssid) ?: return "not in the phone's list (${all.size} networks, newest ${all.minOfOrNull { ageMs(it) } ?: -1} ms old)"
        return "${r.frequency} MHz, ${r.level} dBm, ${r.capabilities}, seen ${ageMs(r)} ms ago (${all.size} networks)"
    }

    /**
     * Blocking: the network that reaches [host]. Null means "use the default one" (rehearsals only). Whatever way the
     * dashcam's Wi-Fi comes up, ours or the rider's own hand, it is taken as soon as it is there.
     * @throws IllegalStateException when the dashcam's Wi-Fi can't be joined.
     */
    fun ensure(ctx: Context, host: String, wanted: () -> Boolean = { true }): Network? {
        if (host != DvrLive.DEFAULT_HOST) return DvrLive.findNetwork(ctx, host, quiet = true)
        DvrLive.findNetwork(ctx, host, quiet = true)?.let { if (it != network) learnName(ctx); state = State.READY; return it }
        if (!configured(ctx)) { state = State.FAILED; throw IllegalStateException("dashcam Wi-Fi not set up") }
        // Never at the dash's expense: with it on the phone's own Wi-Fi, this request would throw it off.
        if (DirectLink.occupied()) { state = State.IDLE; throw IllegalStateException("the phone's own Wi-Fi is busy with the dash") }
        val t0 = SystemClock.elapsedRealtime()
        if (!join(ctx, wanted)) throw IllegalStateException("dashcam Wi-Fi not joined after ${(SystemClock.elapsedRealtime() - t0) / 1000}s ${why.ifEmpty { "(no reason given)" }}")
        return DvrLive.findNetwork(ctx, host, quiet = true) ?: network
    }

    /** Blocking: takes the dashcam's network for this app alone. True when it is there. */
    @Suppress("DEPRECATION")
    fun join(ctx: Context, wanted: () -> Boolean = { true }): Boolean {
        val host = DvrLive.DEFAULT_HOST
        if (DvrLive.findNetwork(ctx, host, quiet = true) != null) { state = State.READY; return true }
        if (!configured(ctx)) return false
        release(ctx); why = ""; state = State.JOINING
        AndroidAutoService.easeWifi(true)
        val n = try {
            if (!fresh(ctx)) try { LogBus.log("[CAM] asking the phone to look around: ${wifi(ctx).startScan()}") } catch (_: Exception) {}
            // Another app is open: only a network that is in sight, because for that one no window opens.
            val t0 = SystemClock.elapsedRealtime()
            while (!fresh(ctx) && !mayOpenWindow(ctx) && wanted() && SystemClock.elapsedRealtime() - t0 < 8_000L) Thread.sleep(250)
            if (!fresh(ctx) && !mayOpenWindow(ctx)) { why = "notfound"; LogBus.log("[CAM] not in sight and another app is open: no search window over it"); null }
            else ask(ctx, host, wanted, byHandToo = true)
        } catch (e: Exception) { LogBus.log("[CAM] dashcam Wi-Fi: $e"); null } finally { AndroidAutoService.easeWifi(false) }
        if (n == null) { release(ctx); state = State.FAILED; return false }
        // The address arrives a moment after the association.
        var there: Boolean? = null
        for (k in 0 until 20) { there = dashcamOn(ctx, n); if (there != null) break; Thread.sleep(150) }
        if (there == false && !answers(n)) {
            // The name and the password are right, and so the phone goes in: but it is somebody's router, not the dashcam.
            why = "wrong"; LogBus.log("[CAM] this isn't the dashcam's Wi-Fi: the dashcam isn't on it")
            release(ctx); state = State.FAILED
            return false
        }
        if (there == true) prefs(ctx).edit().putString("good", ssid(ctx)).apply()
        state = State.READY
        return true
    }

    /** The name or the password has to be looked at by the rider: asking again leads nowhere. */
    val needsRider: Boolean get() = why == "pwd" || why == "refused" || why == "wrong"

    /** Whether [n] gives addresses next to the dashcam's own. Null: it hasn't given any yet. */
    private fun dashcamOn(ctx: Context, n: Network): Boolean? = try {
        val own = ctx.getSystemService(ConnectivityManager::class.java)?.getLinkProperties(n)?.linkAddresses.orEmpty().filter { it.address is java.net.Inet4Address }
        val dvr = java.net.InetAddress.getByName(DvrLive.DEFAULT_HOST) as java.net.Inet4Address
        if (own.isEmpty()) null else own.any { DvrLive.sameSubnet(it.address as java.net.Inet4Address, dvr, it.prefixLength) }
    } catch (_: Exception) { null }

    /** The last word before saying that a network is the wrong one. */
    private fun answers(n: Network): Boolean = try {
        n.socketFactory.createSocket().use { it.connect(java.net.InetSocketAddress(DvrLive.DEFAULT_HOST, 80), 2_500); true }
    } catch (_: Exception) { false }

    /**
     * The phone was joined by hand and lost its Internet to the dashcam's Wi-Fi: ask for the same network for this app
     * alone, so that Android gives the phone its mobile data back. True when it worked.
     */
    fun takeOver(ctx: Context): Boolean {
        if (!configured(ctx) || DirectLink.occupied()) return false
        release(ctx); why = ""
        state = State.JOINING
        LogBus.log("[CAM] taking the dashcam's Wi-Fi over from the phone, to give it its Internet back")
        val n = try { ask(ctx, DvrLive.DEFAULT_HOST, { true }, byHandToo = false) } catch (e: Exception) { LogBus.log("[CAM] dashcam Wi-Fi: $e"); null }
        Thread.sleep(1500)
        LogBus.log("[CAM] taken over: ${n != null} · the phone's Internet is ${if (stealsInternet(ctx)) "still the dashcam's Wi-Fi" else "free"}")
        if (n == null) { release(ctx); state = State.IDLE } else state = State.READY
        return n != null
    }

    @SuppressLint("MissingPermission")
    private fun ask(ctx: Context, host: String, wanted: () -> Boolean, byHandToo: Boolean): Network? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        val wm = wifi(ctx)
        val ssid = ssid(ctx); val pwd = prefs(ctx).getString("pwd", "").orEmpty()
        // The networks suggested by 0.3.6 and 0.3.7: that way asked the rider for a permission and led nowhere.
        if (Build.VERSION.SDK_INT >= 30) try { wm.networkSuggestions.let { if (it.isNotEmpty()) wm.removeNetworkSuggestions(it) } } catch (_: Exception) {}
        LogBus.log("[CAM] joining the dashcam's Wi-Fi: ${describe(wm, ssid)}")
        if (passwordMissing(ctx)) { why = "pwd"; LogBus.log("[CAM] this network wants a password and none was saved"); return null }
        val reasons: Any? = if (Build.VERSION.SDK_INT >= 34) WifiManager.LocalOnlyConnectionFailureListener { _, r ->
            why = when (r) { 2 -> "pwd"; 4 -> "notfound"; 6 -> "refused"; else -> why }
            LogBus.log("[CAM] Android says why: ${when (r) { 1 -> "association failed"; 2 -> "wrong password"; 3 -> "no address"; 4 -> "network not found"; 5 -> "no answer"; 6 -> "refused by the rider"; else -> "unknown ($r)" }}")
        }.also { try { wm.addLocalOnlyConnectionFailureListener(Runnable::run, it) } catch (e: Exception) { LogBus.log("[CAM] no reasons: $e") } } else null
        val done = CountDownLatch(1); waiter = done
        var got: Network? = null
        try {
            val spec = WifiNetworkSpecifier.Builder().setSsid(ssid).apply { if (pwd.isNotEmpty()) setWpa2Passphrase(pwd) }.build()
            val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(spec).build()
            val t0 = SystemClock.elapsedRealtime()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(n: Network) { got = n; network = n; LogBus.log("[CAM] dashcam Wi-Fi joined in ${SystemClock.elapsedRealtime() - t0} ms"); done.countDown() }
                override fun onUnavailable() { LogBus.log("[CAM] dashcam Wi-Fi not joined: Android gave up after ${SystemClock.elapsedRealtime() - t0} ms"); done.countDown() }
                override fun onLost(n: Network) { if (network == n) { network = null; state = State.IDLE; LogBus.log("[CAM] dashcam Wi-Fi lost") } }
            }
            callback = cb
            cm.requestNetwork(req, cb, WINDOW_MS.toInt())
            var hand: Network? = null
            var shownSince = 0L
            // Longer only while Android's window is open, waiting for the rider.
            fun limit() = when {
                !front -> WINDOW_MS + 1_000L
                seen(wm, ssid)?.let { ageMs(it) < SystemClock.elapsedRealtime() - t0 } == true -> JOIN_MS + MORE_MS
                else -> JOIN_MS
            }
            while (wanted() && callback === cb && SystemClock.elapsedRealtime() - t0 < limit()) {
                if (done.await(200, TimeUnit.MILLISECONDS)) break
                // Asked for with the screen off or over another app: as soon as it can be seen, a window that isn't gone at once is closed.
                if (!mayOpenWindow(ctx)) {
                    if (shownSince == 0L) shownSince = SystemClock.elapsedRealtime()
                    else if (SystemClock.elapsedRealtime() - shownSince > 3_000L) { LogBus.log("[CAM] the phone is in use: closing Android's window"); break }
                }
                if (byHandToo) {
                    hand = DvrLive.findNetwork(ctx, host, quiet = true)
                    // Nearly always it is the network we have asked for: it has its address a moment before Android tells us. Taken
                    // for one joined by hand it was let go at once, and the dashcam was lost again (30 Dec 2026, twice in a row).
                    if (hand != null) { done.await(3, TimeUnit.SECONDS); break }
                }
            }
            got?.let { return it }
            if (hand != null) { LogBus.log("[CAM] the phone was joined by hand meanwhile"); release(ctx); learnName(ctx); return hand }
            LogBus.log("[CAM] not joined after ${SystemClock.elapsedRealtime() - t0} ms: ${describe(wm, ssid)}")
            if (why.isEmpty() && seen(wm, ssid)?.let { ageMs(it) < 60_000 } != true) why = "notfound"
            return null
        } finally {
            waiter = null
            if (Build.VERSION.SDK_INT >= 34 && reasons != null) try { wm.removeLocalOnlyConnectionFailureListener(reasons as WifiManager.LocalOnlyConnectionFailureListener) } catch (_: Exception) {}
        }
    }

    // ---------- the phone's own Internet ----------

    private var watcher: ConnectivityManager.NetworkCallback? = null
    @Volatile private var lastNet = ""

    /**
     * The phone joined the dashcam's Wi-Fi by hand and uses it as its Internet, which that Wi-Fi does not have: the
     * Assistant then says "can't connect to Gemini" and the maps stay without data (seen on 23 Dec 2026). When this app
     * joins it, the network is ours alone and the phone stays on mobile data.
     */
    fun stealsInternet(ctx: Context): Boolean {
        try {
            val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
            val n = cm.activeNetwork ?: return false
            if (n == network || cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) return false
            val dvr = java.net.InetAddress.getByName(DvrLive.DEFAULT_HOST) as java.net.Inet4Address
            return cm.getLinkProperties(n)?.linkAddresses.orEmpty().any { la ->
                val own = la.address as? java.net.Inet4Address
                own != null && DvrLive.sameSubnet(own, dvr, la.prefixLength)
            }
        } catch (_: Exception) { return false }
    }

    /** While projecting: write down which network is the phone's Internet, each time it changes. */
    @Synchronized fun watch(ctx: Context) {
        if (watcher != null) return
        val app = ctx.applicationContext
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) { if (stealsInternet(app)) learnName(app); note(
                (if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) "Wi-Fi" else if (c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) "mobile data" else "other") +
                    (if (c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) ", works" else ", NOT working") +
                    if (stealsInternet(app)) " — it is the dashcam's Wi-Fi: no Assistant, no map data" else "") }
            override fun onLost(n: Network) = note("none")
        }
        try { cm.registerDefaultNetworkCallback(cb); watcher = cb } catch (e: Exception) { LogBus.log("[NET] can't watch the phone's Internet: $e") }
    }

    private fun note(what: String) {
        if (what == lastNet) return
        lastNet = what
        LogBus.log("[NET] the phone's Internet: $what")
        try { BikeLink.context?.let { if (what.contains("dashcam")) BtConnectTrigger.notifyNoInternet(it) else BtConnectTrigger.clearNoInternet(it) } } catch (_: Exception) {}
        try { DvrLive.onChange?.invoke() } catch (_: Exception) {}
    }

    @Synchronized fun unwatch(ctx: Context) {
        val cb = watcher ?: return
        watcher = null; lastNet = ""
        try { ctx.applicationContext.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) } catch (_: Exception) {}
    }

    @Synchronized fun release(ctx: Context) {
        val cb = callback
        callback = null; network = null
        waiter?.countDown()                                  // whoever is waiting for it stops at once
        if (cb != null) try { ctx.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) } catch (_: Exception) {}
        if (state != State.FAILED) state = State.IDLE
    }
}
