// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia (from RidePasca / RideScreen AA / OpenCfMoto). Free software under the GNU AGPL v3 or later.
// Added in December 2026 by the community «Possessori Voge Sfida SR450X Italia».
package dev.zanderp.opencfmoto

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import org.json.JSONObject

/**
 * The home of Plancia: our own screens (assets/tft, the same look as Plancia) on top of the engine.
 *
 * MainActivity's original layout stays inflated but hidden: Connect, permissions, QR scan and the status machine keep
 * living there, and this view drives them through [Actions]. The page only sees the JSON of [state] and the methods of
 * [Bridge]; it loads nothing from the network.
 */
class TftHome(private val a: AppCompatActivity, private val actions: Actions) {

    interface Actions {
        /** The engine's Connect button: connect when idle, stop when connecting or on the dash. */
        fun connect()
        fun scan()
        fun shareLog()
        /** Milliseconds during which a tap on Stop is still ignored (just after Connect). */
        fun stopLockedFor(): Long
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var ready = false
    private val web = WebView(a)
    private val onCamera: () -> Unit = { push() }
    private var pickPhoto: androidx.activity.result.ActivityResultLauncher<PickVisualMediaRequest>? = null

    /** The page being shown: from the first one, Back returns to Plancia. */
    @Volatile private var page = "home"

    private val back = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() { if (page == "home") TftLink.toPocket(a) else js("TftApp.back()") }
    }

    /** The plain panel shown over the lock screen instead of the page, or null. */
    private var cover: android.view.View? = null
    private var loaded = false

    /**
     * [covered]: started by the scooter with the phone locked. The page isn't even loaded: nobody looks at it, and its
     * animations compete with the pictures for the TFT just while the connection starts (25 Dec 2026 rehearsal: the
     * interface stood still for 4 to 6 seconds, and Android closed the app once).
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun attach(covered: Boolean = false) {
        val root = a.findViewById<ViewGroup>(android.R.id.content)
        for (i in 0 until root.childCount) root.getChildAt(i).visibility = android.view.View.GONE
        val frame = FrameLayout(a).apply { setBackgroundColor(GROUND) }
        web.apply {
            importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS   // no «save this login?» over the dashcam form
            setBackgroundColor(GROUND)
            overScrollMode = android.view.View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                cacheMode = WebSettings.LOAD_NO_CACHE
                textZoom = 100
            }
            webViewClient = Client()
            addJavascriptInterface(Bridge(), "TFT")
        }
        frame.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(frame, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        ViewCompat.setOnApplyWindowInsetsListener(frame) { v, insets ->
            val b = insets.getInsets(SafeInsets.BARS)
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(frame)
        a.onBackPressedDispatcher.addCallback(a, back)
        DvrLive.onChange = onCamera
        if (covered) cover() else load()
    }

    private fun load() {
        if (loaded) return
        loaded = true
        web.loadUrl(if (SetupActivity.hasSeen(a)) "https://$HOST/index.html" else "https://$HOST/index.html#avvio-prepara")
    }

    fun cover() {
        if (cover != null) return
        val frame = web.parent as? ViewGroup ?: return
        web.visibility = android.view.View.INVISIBLE
        web.onPause()
        cover = android.widget.TextView(a).apply {
            text = "Plancia\nCollegamento al TFT…"
            setTextColor(0xFFC4F03B.toInt()); textSize = 20f; gravity = android.view.Gravity.CENTER
            setLineSpacing(0f, 1.3f)
            setBackgroundColor(GROUND)
        }.also { frame.addView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) }
    }

    private var uncovering = false

    /**
     * The phone is open again: the page takes the panel's place. First Android gives this window the focus, then the page
     * is loaded: drawing it for the first time while the TFT is live can hold the interface for seconds on a slow phone, and
     * with the focus still waiting Android takes the app for frozen and closes it, TFT included (26 Dec 2026 rehearsal).
     */
    fun uncover() {
        if (cover == null || uncovering) return
        uncovering = true
        val t0 = android.os.SystemClock.elapsedRealtime()
        main.postDelayed(object : Runnable {
            override fun run() {
                val waited = android.os.SystemClock.elapsedRealtime() - t0
                val c = cover
                if (c == null || a.isFinishing || a.isDestroyed) { uncovering = false; return }
                // While the lock screen slides away Android can still call the phone locked: look again for a while.
                val locked = a.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
                val inFront = a.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
                val ready = !locked && inFront
                if (ready && (c.hasWindowFocus() || waited > 2_000)) { uncovering = false; showPage(c); return }
                // Locked again: the panel stays, and the next time this window comes to the front we are back here.
                if (waited > 4_000) { uncovering = false; return }
                main.postDelayed(this, 100)
            }
        }, 250)
    }

    private fun showPage(c: android.view.View) {
        cover = null
        (c.parent as? ViewGroup)?.removeView(c)
        web.visibility = android.view.View.VISIBLE
        load()
        if (a.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) web.onResume()
        push()
    }

    /** Send the current state to the page (any thread). */
    fun push() {
        main.post { if (ready && !a.isDestroyed) js("TftApp.state(" + JSONObject.quote(state().toString()) + ")") }
    }

    fun onResume() { if (cover == null) web.onResume(); DvrLive.onChange = onCamera; push() }
    fun onPause() { web.onPause(); micTest?.stop("page hidden"); micTest = null }

    /** «Prova il microfono»: the same capture Android Auto gets, only measured. */
    private var micTest: HelmetMic? = null
    /** How the last test ended, until the next one or until the page is left. */
    private var micLast: JSONObject? = null

    private fun micNow() = JSONObject().put("works", HelmetMic.works).put("voice", HelmetMic.voice).put("route", HelmetMic.route).put("device", HelmetMic.device)

    private fun endMicTest(reason: String) {
        val m = micTest ?: return
        val mine = m.isRunning
        micLast = if (mine) micNow() else null
        m.stop(reason); micTest = null
        push()
    }

    /**
     * The test ends by itself: while it runs it owns the intercom's voice channel, so «Ehi Google» can't be heard (23 Dec
     * 2026: a rider left it on for half a minute and called the Assistant in vain).
     */
    private fun watchMicTest(m: HelmetMic, started: Long, heardAt: Long) {
        main.postDelayed({
            if (micTest !== m) return@postDelayed
            val now = android.os.SystemClock.elapsedRealtime()
            val h = if (heardAt == 0L && HelmetMic.voice) now else heardAt
            if (!m.isRunning || (h > 0 && now - h > 4000) || now - started > 20_000) endMicTest("test over") else watchMicTest(m, started, h)
        }, 300)
    }

    fun destroy() {
        if (DvrLive.onChange === onCamera) DvrLive.onChange = null
        ready = false
        pickPhoto?.unregister(); pickPhoto = null
        (web.parent as? ViewGroup)?.removeView(web)
        web.destroy()
    }

    private fun js(code: String) { try { web.evaluateJavascript(code, null) } catch (_: Exception) {} }

    // ---------- state ----------

    private fun granted(p: String) = ContextCompat.checkSelfPermission(a, p) == PackageManager.PERMISSION_GRANTED

    private fun state(): JSONObject {
        val phase = ConnectionState.phase
        val detail = ConnectionState.detail
        return JSONObject()
            .put("version", BuildConfig.VERSION_NAME)
            .put("source", BuildConfig.SOURCE_URL)
            .put("phase", phase.name)
            .put("busy", phase.busy)
            .put("live", phase == Phase.STREAMING)
            .put("detail", if (phase == Phase.ERROR || phase.busy) detail else "")
            .put("aaFail", phase == Phase.ERROR && aaFailed(detail))
            .put("aaVideo", AaVideoBridge.aaDecoding || AaVideoBridge.aaSessionLive)
            .put("stopLock", actions.stopLockedFor())
            .put("saved", BikeMemory.hasSaved(a) || SimulatorTarget.ip(a) != null)
            .put("bike", BikeMemory.lastBikeName(a).orEmpty())
            .put("cam", DvrLive.shownName())
            .put("dvr", JSONObject().put("wifi", DvrWifi.state.name).put("ssid", DvrWifi.ssid(a)).put("saved", DvrWifi.configured(a))
                .put("why", DvrWifi.why).put("problem", DvrLive.problem).put("both", DvrBoth.known(a)).put("trying", DvrBoth.trying).put("on", DvrLive.enabled).put("top", DvrLive.insetTop(a)).put("mirror", DvrLive.rearMirror(a)).put("ask", !DvrLive.noticeOff(a)))
            .put("size", TftSize.get(a).id)
            .put("map", JSONObject().put("full", TftMap.fullFirst(a)).put("theme", NightPrefs.theme(a).name.lowercase()).put("dark", NightPrefs.isNightNow(a)))
            .put("panel", TftPanel.json(a)).put("hello", TftWelcome.json(a).put("bye", TftGoodbye.on(a)).put("voice", TftVoice.on(a))).put("arrived", a.intent?.getBooleanExtra(TftTheme.EXTRA_IN, false) == true).put("giro", RideCard.json(a).put("open", a.intent?.getBooleanExtra(RideCard.EXTRA_OPEN, false) == true))
            .put("wedged", AaVideoBridge.husWedged && !AaVideoBridge.aaDecoding)
            .put("noNet", DvrWifi.stealsInternet(a))
            .put("dashSilent", BikeLink.prober?.dashSilent == true)
            .put("mic", mic())
            .put("clock", TftClock.state(a))
            .put("aa", androidAuto())
            .put("perms", perms())
            .put("wifi", WifiGate.isWifiEnabled(a))
            .put("overlay", SetupHelper.canAutoResume(a))
            .put("battery", (a.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(a.packageName))
            .put("seen", SetupActivity.hasSeen(a))
            .put("sim", SimulatorTarget.ip(a) != null)
            .put("rival", rival().orEmpty())
            .put("auto", auto())
    }

    private fun auto(): JSONObject {
        val scooter = ScooterStart.device(a)
        val on = ScooterStart.isOn(a)
        return JSONObject().put("on", on).put("paired", scooter != null)
            .put("name", (if (on) AppSettings.btTriggerName(a) else scooter?.second).orEmpty())
    }

    private fun aaFailed(detail: String): Boolean =
        detail == a.getString(R.string.conn_detail_aa_not_started) ||
            detail == a.getString(R.string.conn_detail_aa_dropped) ||
            detail == a.getString(R.string.conn_detail_hus_wedged) ||
            detail.contains("head unit server", ignoreCase = true)

    /** The microphone Android Auto will hear: the helmet intercom when one is linked, else the phone's own. */
    private fun mic(): JSONObject {
        var name = ""
        try {
            val am = a.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val dev = HelmetMic.headset(am)
            if (dev != null) name = dev.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Bluetooth"
        } catch (_: Exception) {}
        return JSONObject().put("bt", name.isNotEmpty()).put("name", name).put("scooter", HelmetMic.isScooter(name))
            .put("testing", micTest?.isRunning == true).put("level", HelmetMic.level).put("works", HelmetMic.works).put("voice", HelmetMic.voice)
            .put("route", HelmetMic.route).put("device", HelmetMic.device).put("last", micLast ?: JSONObject.NULL)
            .put("intercom", IntercomVoice.wanted(a)).put("trouble", IntercomVoice.troubled(a)).put("command", HelmetMic.lastCommand)
    }

    private fun androidAuto(): JSONObject {
        var version = ""
        try { version = a.packageManager.getPackageInfo(SetupHelper.GEARHEAD_PACKAGE, 0).versionName.orEmpty() } catch (_: Exception) {}
        val n = version.split('.').mapNotNull { it.takeWhile(Char::isDigit).toIntOrNull() }
        val server = n.size >= 2 && (n[0] > 17 || (n[0] == 17 && n[1] >= 4))
        val short = version.split('.').take(2).joinToString(".").takeWhile { it.isDigit() || it == '.' }
        // Phones ship with a placeholder (version 1.x) that must be updated from the Play Store before it can do anything.
        val real = (n.firstOrNull() ?: 0) >= 3 || (BuildConfig.SIM_IP.isNotEmpty() && version.isNotEmpty())
        return JSONObject()
            .put("installed", real)
            .put("stub", version.isNotEmpty() && !real)
            .put("version", short)
            .put("server", server)
            .put("serverSeen", HeadUnitServer.lastKnown == true)
    }

    private fun perms(): JSONObject = JSONObject()
        .put("location", granted(Manifest.permission.ACCESS_FINE_LOCATION))
        .put("nearby", Build.VERSION.SDK_INT < Build.VERSION_CODES.S || granted(Manifest.permission.BLUETOOTH_CONNECT))
        .put("mic", granted(Manifest.permission.RECORD_AUDIO))
        .put("camera", granted(Manifest.permission.CAMERA))
        .put("notify", Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || granted(Manifest.permission.POST_NOTIFICATIONS))

    /** Another app that uses the same ports of the phone: only one of them can talk to the TFT. */
    private fun rival(): String? = try {
        a.packageManager.getApplicationInfo(OTHER_APP, 0).let { a.packageManager.getApplicationLabel(it).toString() }
    } catch (_: Exception) { RivalClient.firstLabel(a) }

    private fun missingPermissions(): List<String> = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION); add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) { add(Manifest.permission.BLUETOOTH_CONNECT); add(Manifest.permission.BLUETOOTH_SCAN) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) { add(Manifest.permission.NEARBY_WIFI_DEVICES); add(Manifest.permission.POST_NOTIFICATIONS) }
        add(Manifest.permission.RECORD_AUDIO); add(Manifest.permission.CAMERA)
    }.filterNot(::granted)

    /** Called by MainActivity after any permission answer. */
    fun onPermissions(requestCode: Int) {
        push()
        if (requestCode != REQ_ALL) return
        // Refused for good: Android will not ask again, only its settings page can change it.
        val stuck = missingPermissions().filter { it != Manifest.permission.ACCESS_COARSE_LOCATION && !ActivityCompat.shouldShowRequestPermissionRationale(a, it) }
        if (stuck.isNotEmpty()) {
            toast("Apri «Autorizzazioni» e consenti le voci che mancano.")
            appSettings()
        }
    }

    /** A theme opens its own page; any other picture becomes the background, as if it had been chosen from the gallery. */
    private fun arrived(uri: android.net.Uri) = TftTheme.read(a, uri, { t -> ui { js("TftApp.theme($t)") } }) {
        val faces = TftLook.openPhoto(a.applicationContext, uri)
        ui { if (faces != null) js("TftApp.photo(true,$faces)") else toast("Non riesco a leggere questa immagine.") }
    }

    // ---------- page ----------

    private inner class Client : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
            val path = request.url.path.orEmpty().trimStart('/').ifEmpty { "index.html" }
            // The rider's own picture, for the page that places it: it never leaves the phone.
            if (request.url.host == HOST && (path == "foto-nuova.jpg" || path == "foto.jpg")) TftLook.photoFile(a, path == "foto-nuova.jpg")?.let {
                try { return WebResourceResponse("image/jpeg", null, it.inputStream()) } catch (_: Exception) {}
            }
            // «Temi da scambiare»: the background in use, without instruments, and the one that has arrived.
            if (request.url.host == HOST && (path == "sfondo.jpg" || path == "tema.jpg")) (if (path == "sfondo.jpg") TftLook.finished(a) else TftTheme.photo(a).takeIf { it.isFile })?.let {
                try { return WebResourceResponse("image/jpeg", null, it.inputStream()) } catch (_: Exception) {}
            }
            // «Cartolina del giro»: the map's sheets already fetched, and the rider's photos.
            if (request.url.host == HOST && path.startsWith("mappa/")) RideMap.file(a, path.removePrefix("mappa/"))?.let {
                try { return WebResourceResponse("application/octet-stream", null, it.inputStream()) } catch (_: Exception) {}
            }
            if (request.url.host == HOST && path.startsWith("giro/")) Regex("giro/([a-z0-9]+)-([0-9])\\.jpg").matchEntire(path)?.let { m ->
                RideCard.photo(a, m.groupValues[1], m.groupValues[2].toInt())?.takeIf { it.isFile }?.let { try { return WebResourceResponse("image/jpeg", null, it.inputStream()) } catch (_: Exception) {} }
            }
            if (request.url.host == HOST && !path.contains("..")) try {
                val stream = a.assets.open("tft/$path")
                val type = when (path.substringAfterLast('.')) {
                    "html" -> "text/html"; "css" -> "text/css"; "js" -> "text/javascript"; "svg" -> "image/svg+xml"
                    "webp" -> "image/webp"; "png" -> "image/png"; "woff2" -> "font/woff2"; else -> "text/plain"
                }
                return WebResourceResponse(type, if (type.startsWith("text/") || type == "image/svg+xml") "utf-8" else null, stream)
            } catch (_: Exception) {}
            return WebResourceResponse("text/plain", "utf-8", 404, "Not found", emptyMap(), "".byteInputStream())
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (request.url.host == HOST) return false
            open(Intent(Intent.ACTION_VIEW, request.url))
            return true
        }

        override fun onPageFinished(view: WebView, url: String) { ready = true; push() }

        override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
            // The page died (low memory): the link to the dash lives in the service, so just rebuild the screen.
            ready = false
            LogBus.log("[HOME] page process gone (crash=${detail.didCrash()}) — recreating the screen")
            if (!a.isFinishing) a.recreate()
            return true
        }
    }

    /** What the page may ask for. All calls arrive on a WebView thread. */
    inner class Bridge {
        @JavascriptInterface fun get(): String = try { state().toString() } catch (e: Exception) { "{}" }

        @JavascriptInterface fun page(name: String) { page = name }

        @JavascriptInterface fun exit() = ui { TftLink.toPocket(a) }

        @JavascriptInterface fun connect() = ui { SetupActivity.markSeen(a); actions.connect() }

        @JavascriptInterface fun scan() = ui { SetupActivity.markSeen(a); actions.scan() }

        @JavascriptInterface fun seen() = ui { SetupActivity.markSeen(a); push() }

        /** on, off, aa, front, rear, both, inset-front, inset-rear. False: the dashcam's Wi-Fi has to be set up first. */
        @JavascriptInterface fun camera(which: String): Boolean {
            if (which != "aa" && which != "off" && DvrWifi.needsSetup(a)) return false
            ui {
                if (which == "aa") { DvrLive.stop(); DvrPlayback.stop() }
                else if (which == "off") { DvrLive.switchOff(); DvrPlayback.stop() }
                else if (!(if (which == "on") DvrLive.switchOn(a) else DvrLive.showNamed(a, which))) toast("La dashcam si vede sul TFT solo con Android Auto collegato.")
                push()
            }
            return true
        }

        @JavascriptInterface fun dvrNearby(): String = org.json.JSONArray(DvrWifi.nearby(a)).toString()

        @JavascriptInterface fun dvrSave(ssid: String, pwd: String): Boolean {
            val s = ssid.trim()
            if (s.isEmpty() || s.toByteArray().size > 32 || (pwd.isNotEmpty() && (pwd.length < 8 || pwd.length > 63))) return false
            if (pwd.isEmpty() && DvrWifi.locked(a, s)) return false
            DvrWifi.save(a, s, pwd); push()
            return true
        }

        @JavascriptInterface fun dvrNeedsSetup(): Boolean = DvrWifi.needsSetup(a)

        /** The dashcam's Wi-Fi, joined by hand, taken over by the app: the phone gets its mobile data back. */
        @JavascriptInterface fun dvrTakeOver() = ui {
            val was = DvrLive.shownName(); DvrLive.stop()
            Thread { val ok = DvrWifi.takeOver(a); ui { if (was != "aa") DvrLive.showNamed(a, was); if (!ok) toast("Non ci sono riuscito: resta il collegamento fatto a mano."); push() } }.start()
            push()
        }

        @JavascriptInterface fun dvrForget() = ui { DvrLive.stop(); DvrWifi.forget(a); push() }

        /** Try again whether the dashcam sends both cameras at once. */
        @JavascriptInterface fun dvrRetry() = ui {
            if (DvrBoth.trying) return@ui
            DvrLive.stop(); DvrBoth.ask(a)
            if (DvrLive.available()) main.postDelayed({ DvrLive.showNamed(a, "both"); push() }, 1500) else toast("Collega prima il TFT.")
            push()
        }

        /** The rider has read the notice before the live view and goes on; [never]: he doesn't want to see it again. */
        @JavascriptInterface fun camNotice(never: String) = ui {
            LogBus.log("[CAM] notice accepted: only with the scooter standing still" + if (never == "true") " · don't ask again" else "")
            if (never == "true") DvrLive.setNoticeOff(a, true)
            push()
        }

        @JavascriptInterface fun camMirror(on: String) = ui { DvrLive.setRearMirror(a, on == "true"); push() }

        @JavascriptInterface fun camAsk(on: String) = ui { DvrLive.setNoticeOff(a, on != "true"); push() }

        /** «Grandezza di Android Auto». With the TFT connected Android Auto starts again, for a few seconds. */
        @JavascriptInterface fun aaSize(id: String) = ui {
            val s = TftSize.entries.firstOrNull { it.id == id } ?: return@ui
            if (s == TftSize.get(a)) return@ui
            TftSize.set(a, s)
            if (ConnectionState.phase == Phase.STREAMING) a.startActivity(Intent(a, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(MainActivity.EXTRA_RECONNECT, true))
            push()
        }

        /** auto, day, night: at once, also with the TFT connected. */
        @JavascriptInterface fun mapTheme(id: String) = ui {
            val t = MapTheme.entries.firstOrNull { it.name.equals(id, ignoreCase = true) } ?: return@ui
            NightPrefs.setTheme(a, t); LogBus.log("[MAP] colours: ${t.name.lowercase()}")
            AaVideoBridge.nightSink?.invoke(NightPrefs.isNightNow(a)); push()
        }

        @JavascriptInterface fun mapFull(on: String) = ui { TftMap.setFullFirst(a, on == "true"); push() }

        @JavascriptInterface fun mapNow() = ui { if (!TftMap.open("the rider asked")) toast("Prima collega il TFT.") }

        /** «Il tuo quadro»: one of [TftPanel.Face]. */
        @JavascriptInterface fun panel(id: String) = ui {
            TftPanel.choose(a, id); push()
            if (TftPanel.face(a).needsPosition) askPosition()
        }

        /** Box [i] of the screen in use shows [id]. The page passes everything as text. */
        @JavascriptInterface fun panelCell(i: String, id: String) = ui { TftPanel.setCell(a, i.toIntOrNull() ?: return@ui, id); push() }

        /** Colours, boxes and background: see [TftLook.set]. */
        @JavascriptInterface fun look(what: String, value: String) = ui { TftLook.set(a, what, value); push() }

        /** The rider's own picture behind «Solo strumenti», from Android's own picker: no permission needed. */
        @JavascriptInterface fun lookPhoto() = ui {
            pickPhoto?.unregister()
            pickPhoto = a.activityResultRegistry.register("tft-photo", ActivityResultContracts.PickVisualMedia()) { uri ->
                if (uri != null) Thread { val faces = TftLook.openPhoto(a.applicationContext, uri); ui { if (faces != null) js("TftApp.photo(true,$faces)") else toast("Non riesco a leggere questa foto.") } }.start()
            }.also { it.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        }

        /** The background as the page has cut it: a JPEG in base64, and how it was placed. False: it couldn't be saved. */
        @JavascriptInterface fun lookPhotoSave(jpeg: String, edit: String, fresh: String): Boolean {
            val ok = try { TftLook.savePhoto(a.applicationContext, android.util.Base64.decode(jpeg, android.util.Base64.DEFAULT), edit, fresh == "true") } catch (_: IllegalArgumentException) { false }
            push()
            return ok
        }

        /** «Temi da scambiare»: the theme in use, for the page that draws its picture; then the picture, to the group or («save») in the gallery. */
        @JavascriptInterface fun themeOwn(): String = TftTheme.own(a).toString()
        @JavascriptInterface fun themeOut(jpeg: String, how: String): Boolean {
            val b = try { android.util.Base64.decode(jpeg, android.util.Base64.DEFAULT) } catch (_: IllegalArgumentException) { return false }
            if (how == "save") return RideCard.toGallery(a, b, "tema")
            ui { try { RideCard.share(a, b, "Plancia_tema", "Manda il tema") } catch (e: Exception) { LogBus.log("[TEMA] not shared: $e"); toast("Non riesco a mandarlo.") } }
            return true
        }

        /** What another app has shared to Plancia: a theme, or a photo for the background. */
        @JavascriptInterface fun arrivedOpen() = ui { a.intent?.removeExtra(TftTheme.EXTRA_IN); val f = TftTheme.inbox(a); if (f.isFile) arrived(android.net.Uri.fromFile(f)) }
        /** The same, from Android's picker. */
        @JavascriptInterface fun themePick() = ui {
            pickPhoto?.unregister()
            pickPhoto = a.activityResultRegistry.register("tft-theme", ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) arrived(uri) }
                .also { it.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        }
        @JavascriptInterface fun themeUse(json: String): Boolean { val ok = try { TftTheme.use(a.applicationContext, JSONObject(json)) } catch (e: Exception) { LogBus.log("[TEMA] $e"); false }; push(); return ok }
        @JavascriptInterface fun themeUndo() = ui { TftTheme.undo(a); push() }
        @JavascriptInterface fun themeSettled() = ui { TftTheme.settled(a); push() }

        /** «Plancia ti parla». */
        @JavascriptInterface fun voice(on: String) = ui { TftVoice.setOn(a, on == "true"); push() }
        @JavascriptInterface fun voiceNow(end: String) = ui { TftVoice.listen(a, end == "true") { problem -> ui { if (problem != null) toast(problem); js("TftApp.said()") } } }

        /** «Svolta grande»: Android Auto says the next turn only to who asks for it when it connects, so it starts again for a few seconds. */
        @JavascriptInterface fun turns(on: String) = ui {
            if ((on == "true") == NavFeed.arrowOn) return@ui
            NavFeed.setArrow(a, on == "true"); LogBus.log("[PANEL] big turn: $on")
            if (ConnectionState.phase == Phase.STREAMING) a.startActivity(Intent(a, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(MainActivity.EXTRA_RECONNECT, true))
            push()
        }

        /** «Cartolina del giro»: keeps the route of the ride, only while it is on. */
        @JavascriptInterface fun rideCard(on: String) = ui { RideCard.setOn(a, on == "true"); push(); if (on == "true") askPosition() }

        /** The rides that have a card, and one of them with its line (not on the main thread). */
        @JavascriptInterface fun giroRides(): String = RideCard.rides(a).toString()
        @JavascriptInterface fun giro(id: String): String = try { RideCard.data(a, id) } catch (e: Exception) { LogBus.log("[GIRO] $e"); "{}" }

        /** The map's sheets, as a JSON list of «z/x/y»: the page is called back with how many are missing. */
        @JavascriptInterface fun giroTiles(ask: String, keys: String) {
            val list = try { org.json.JSONArray(keys).let { j -> (0 until j.length()).map { j.getString(it) } } } catch (_: Exception) { emptyList() }
            val n = ask.toIntOrNull() ?: return
            RideMap.fetch(a, list) { missing -> ui { js("Giro.sheets($n,$missing)") } }
        }

        /** The style and the shape of the last card: the next one starts from there. */
        @JavascriptInterface fun giroStyle(): String = RideCard.style(a)
        @JavascriptInterface fun giroSetStyle(json: String) = RideCard.setStyle(a, json)

        @JavascriptInterface fun giroEdit(id: String, edit: String, mine: String) = RideCard.edit(a, id, edit, mine == "true")

        @JavascriptInterface fun giroDelete(id: String) { if (id != RideCard.NOW) RideCard.delete(a, id); push() }

        /** Up to three photos of the ride, from Android's own picker. */
        @JavascriptInterface fun giroPhotos(id: String) = ui {
            pickPhoto?.unregister()
            pickPhoto = a.activityResultRegistry.register("giro-photo", ActivityResultContracts.PickMultipleVisualMedia(RideCard.PHOTOS)) { uris ->
                if (uris.isNotEmpty()) Thread { val ok = RideCard.photos(a.applicationContext, id, uris); ui { if (!ok) toast("Non riesco a leggere una delle foto."); js("Giro.photos()") } }.start()
            }.also { it.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        }
        @JavascriptInterface fun giroNoPhotos(id: String) { RideCard.photos(a, id, emptyList()) }

        /** The finished card, a JPEG in base64: to the friends, or («save») in the gallery. */
        @JavascriptInterface fun giroOut(jpeg: String, how: String): Boolean {
            val b = try { android.util.Base64.decode(jpeg, android.util.Base64.DEFAULT) } catch (_: IllegalArgumentException) { return false }
            if (how == "save") return RideCard.toGallery(a, b)
            ui { try { RideCard.share(a, b) } catch (e: Exception) { LogBus.log("[GIRO] not shared: $e"); toast("Non riesco a mandarla.") } }
            return true
        }

        /** The notification has done its job: the page is showing the card. */
        @JavascriptInterface fun rideCardSeen() = ui { a.intent?.removeExtra(RideCard.EXTRA_OPEN) }

        /** The service reminder by kilometres is set in Plancia's own Deadline. */
        @JavascriptInterface fun service() = ui { TftLink.toPocket(a, "deadline") }

        /** «Il film del giro» is made in Plancia's own page, where the dashcam's archive is. */
        @JavascriptInterface fun film() = ui { TftLink.toPocket(a, "film") }

        @JavascriptInterface fun panelAlways() = ui { BackgroundLocationAsk.ask(a) }

        @JavascriptInterface fun panelZero() = ui { RideMeter.zero(a); push() }

        @JavascriptInterface fun hello(on: String) = ui { TftWelcome.setOn(a, on == "true"); push() }

        @JavascriptInterface fun helloName(name: String) = ui { TftWelcome.setName(a, name); push() }

        @JavascriptInterface fun helloNow() = ui { if (!TftWelcome.preview(a)) toast("Prima collega il TFT, senza la dashcam.") }

        /** The goodbye when the rider disconnects. */
        @JavascriptInterface fun bye(on: String) = ui { TftGoodbye.setOn(a, on == "true"); TftPanel.refresh(a); push() }

        @JavascriptInterface fun byeNow() = ui { if (!TftGoodbye.preview(a)) toast("Prima collega il TFT.") }

        @JavascriptInterface fun insetTop(v: String) = ui { DvrLive.setInsetTop(a, v == "true"); push() }

        @JavascriptInterface fun clockWay(id: String) = ui { TftClock.choose(a, id); push() }

        @JavascriptInterface fun clockResult(good: String) = ui { TftClock.result(a, good == "true"); push() }

        /** «Collega da solo quando accendi lo scooter». False: its Bluetooth isn't paired with the phone, or can't be read yet. */
        @JavascriptInterface fun autoScooter(on: String): Boolean {
            val done = ScooterStart.set(a, on == "true")
            ui { push() }
            return done
        }

        @JavascriptInterface fun intercomMic(on: String) = ui { IntercomVoice.set(a, on == "true"); push() }

        @JavascriptInterface fun micTest(on: String) = ui {
            micTest?.stop("test"); micTest = null; micLast = null
            if (on == "true") {
                if (!granted(Manifest.permission.RECORD_AUDIO)) { ActivityCompat.requestPermissions(a, arrayOf(Manifest.permission.RECORD_AUDIO), REQ_ALL); return@ui }
                if (HelmetMic.active) { toast("Il microfono è già in uso dall'Assistente."); return@ui }
                val m = HelmetMic(a)
                if (m.start()) { micTest = m; watchMicTest(m, android.os.SystemClock.elapsedRealtime(), 0L) } else toast("Il microfono non si apre: controlla i permessi.")
            }
            push()
        }

        @JavascriptInterface fun open(what: String) = ui {
            when (what) {
                "pad" -> HudViewActivity.start(a, openControls = true)
                "clips" -> a.startActivity(Intent(a, DvrClipsActivity::class.java))
                "aa" -> HeadUnitServer.openSettings(a)
                "aaStore" -> store()
                "app" -> appSettings()
                "overlay" -> open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.fromParts("package", a.packageName, null)))
                "bluetooth" -> open(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                "wifi" -> open(Intent(Settings.ACTION_WIFI_SETTINGS))
                "wifiPanel" -> open(Intent(Settings.Panel.ACTION_WIFI))
                "bikes" -> GarageActivity.start(a)
                "remote" -> section(SettingsSection.HANDLEBAR)
                "connection" -> section(SettingsSection.CONNECTION)
                "display" -> section(SettingsSection.DISPLAY)
                "rival" -> open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", OTHER_APP, null)))
            }
        }

        @JavascriptInterface fun permissions() = ui {
            val missing = missingPermissions()
            if (missing.isEmpty()) push() else ActivityCompat.requestPermissions(a, missing.toTypedArray(), REQ_ALL)
        }

        @JavascriptInterface fun shareLog() = ui { actions.shareLog() }

        @JavascriptInterface fun link(url: String) = ui { if (url.startsWith("https://")) open(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    /**
     * The kilometres are counted with the GPS, and the scooter starts the app with the phone in a pocket: Android then gives the
     * position only to who may always read it. Asked once, with the reason, when it is needed.
     */
    private fun askPosition() {
        if (granted(Manifest.permission.ACCESS_FINE_LOCATION)) BackgroundLocationAsk.maybeAsk(a)
        else ActivityCompat.requestPermissions(a, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQ_ALL)
    }

    private fun ui(block: () -> Unit) {
        main.post { if (!a.isFinishing && !a.isDestroyed) try { block() } catch (e: Exception) { LogBus.log("[HOME] action failed: $e") } }
    }

    private fun section(s: SettingsSection) {
        val target = if (s.host == SettingsHost.SETUP) SetupActivity::class.java else ControlsActivity::class.java
        a.startActivity(Intent(a, target).putExtra(SettingsSection.EXTRA, s.key))
    }

    private fun store() {
        try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${SetupHelper.GEARHEAD_PACKAGE}"))) }
        catch (_: Exception) { open(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=${SetupHelper.GEARHEAD_PACKAGE}"))) }
    }

    private fun appSettings() = open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", a.packageName, null)))

    private fun open(intent: Intent) {
        try { a.startActivity(intent) } catch (_: Exception) { toast("Non riesco ad aprire questa pagina su questo telefono.") }
    }

    private fun toast(text: String) = Toast.makeText(a, text, Toast.LENGTH_LONG).show()

    companion object {
        private const val HOST = "tft.vogepocket.invalid"   // not Plancia's own: each page keeps its storage
        private const val REQ_ALL = 4711
        /** RidePasca: the open source app this one derives from, often installed side by side. */
        const val OTHER_APP = "app.ridepasca"
        private val GROUND = Color.rgb(0x0A, 0x0E, 0x0D)
    }
}
