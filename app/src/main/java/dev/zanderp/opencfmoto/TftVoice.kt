// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import it.vogepocket.app.Odometer
import java.util.Calendar
import java.util.Locale

/**
 * «Plancia ti parla»: two sentences in the helmet, one at the start and one at the end, and silence in between. The voice is
 * the phone's own. Off until the rider asks for it, and only when the sound goes to a Bluetooth device: a phone that talks
 * by itself in a pocket is of no use to anybody.
 */
object TftVoice {
    private const val PREFS = "tft_voice"
    /** After the greeting on the TFT, and then as long as the forecast needs, but no longer than this. */
    private const val AFTER_MS = 5_200L
    private const val PATIENCE_MS = 14_000L
    /** A connection that comes back within this time isn't a new start. */
    private const val AGAIN_MS = 20 * 60_000L
    /** The TFT has gone off without «Scollega»: if it was only a hiccup, it is back by now. */
    private const val OFF_MS = 9_000L

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var startedAt = 0L
    @Volatile private var toEnd = false
    private var goodbye: Runnable? = null

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun on(ctx: Context) = prefs(ctx).getBoolean("on", false)
    fun setOn(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("on", on).apply(); LogBus.log("[VOCE] ${if (on) "on" else "off"}")
        if (on && ConnectionState.phase == Phase.STREAMING) { startedAt = SystemClock.elapsedRealtime(); toEnd = true }
        TftPanel.refresh(ctx)
    }

    /** The dash is ready for pictures. */
    fun onDashReady(ctx: Context) {
        val app = ctx.applicationContext
        main.post { goodbye?.let { main.removeCallbacks(it) }; goodbye = null }
        if (!on(app)) return
        toEnd = true
        val now = SystemClock.elapsedRealtime()
        if (startedAt > 0 && now - startedAt < AGAIN_MS) return
        startedAt = now
        TftSky.now(app)
        main.postDelayed({ hello(app, now) }, AFTER_MS)
    }

    private fun hello(app: Context, since: Long) {
        if (ConnectionState.phase != Phase.STREAMING) return
        if (TftSky.now(app) == null && SystemClock.elapsedRealtime() - since < PATIENCE_MS) { main.postDelayed({ hello(app, since) }, 1_000L); return }
        say(app, start(app), force = false)
    }

    /** The rider has pressed «Scollega»: said together with the goodbye on the TFT. */
    fun onGoodbye(ctx: Context) { if (on(ctx) && toEnd) { toEnd = false; startedAt = 0L; say(ctx.applicationContext, end(ctx), force = false) } }

    /** The TFT is off. [still]: the scooter wasn't moving, so it is the key and not the link. */
    fun onOff(ctx: Context, still: Boolean) {
        if (!on(ctx) || !toEnd || !still) return
        val app = ctx.applicationContext
        val r = Runnable { goodbye = null; if (ConnectionState.phase != Phase.STREAMING && !ConnectionState.phase.busy && RideMeter.savedKm(app) >= 1) onGoodbye(app) }
        main.post { goodbye?.let { main.removeCallbacks(it) }; goodbye = r; main.postDelayed(r, OFF_MS) }
    }

    private fun start(ctx: Context): String {
        val sky = TftSky.now(ctx); val now = Calendar.getInstance()
        fun hm(at: Long) = Calendar.getInstance().apply { timeInMillis = at }.let { it.get(Calendar.HOUR_OF_DAY) to it.get(Calendar.MINUTE) }
        val wet = sky != null && sky.icon in setOf(TftSky.Icon.RAIN, TftSky.Icon.STORM)
        val worst = sky?.let { TftSky.next(it).maxByOrNull { h -> h.rain } }
        val here = RideMeter.here ?: RideExtras.lastLocation(ctx, 6 * 3_600_000L)
        val sun = here?.let { Sun.next(it.latitude, it.longitude, System.currentTimeMillis()) }?.takeIf { it.first - System.currentTimeMillis() < (if (it.second) 5 else 2) * 3_600_000L }
        val service = try { Odometer.toService(ctx).takeIf { !it.isNaN() }?.let { Math.round(it).toInt() } } catch (_: Exception) { null }
        return TftWords.hello(TftWelcome.name(ctx), now.get(Calendar.HOUR_OF_DAY), sky?.temp, worst?.let { it.rain to hm(it.at).first }, wet, sun?.let { val (h, m) = hm(it.first); Triple(h, m, it.second) }, DashPhone.battery(ctx), service)
    }

    private fun end(ctx: Context) = TftWords.bye(TftWelcome.name(ctx), RideMeter.savedKm(ctx), RideMeter.savedMs(ctx), RideCard.bends(ctx))

    /** «Ascolta»: from the phone too. [done] gets what went wrong, or null. */
    fun listen(ctx: Context, atEnd: Boolean, done: (String?) -> Unit) {
        val app = ctx.applicationContext
        if (!atEnd && TftSky.now(app) == null) { main.postDelayed({ say(app, start(app), true, done) }, 2_500L); return }
        say(app, if (atEnd) end(app).let { if (RideMeter.savedKm(app) >= 1) it else TftWords.bye(TftWelcome.name(app), 48.2, 4_200_000L, 112) } else start(app), true, done)
    }

    private fun toBluetooth(audio: AudioManager): Boolean = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || (android.os.Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
    }

    private fun say(app: Context, text: String, force: Boolean, done: (String?) -> Unit = {}) {
        val audio = app.getSystemService(AudioManager::class.java) ?: return
        if (!force && !toBluetooth(audio)) { LogBus.log("[VOCE] no Bluetooth sound: nothing said"); return }
        if (audio.mode != AudioManager.MODE_NORMAL) { LogBus.log("[VOCE] on the phone: nothing said"); done("C'è una chiamata in corso."); return }
        main.post { Speaker(app, audio, text, done).start() }
    }

    /** One sentence, then everything is put away. Main thread. */
    private class Speaker(private val app: Context, private val audio: AudioManager, private val text: String, private val done: (String?) -> Unit) {
        private val guidance = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(guidance).setOnAudioFocusChangeListener { }.build()
        private var tts: TextToSpeech? = null
        private var over = false
        private val late = Runnable { end("La voce del telefono non risponde.") }

        fun start() {
            main.postDelayed(late, 40_000L)
            tts = TextToSpeech(app) { ok -> main.post { if (ok == TextToSpeech.SUCCESS) speak() else end("Su questo telefono manca la voce: installa «Riconoscimento e sintesi vocale di Google».") } }
        }

        private fun speak() {
            val t = tts ?: return
            if (t.setLanguage(Locale.ITALIAN) < TextToSpeech.LANG_AVAILABLE) { end("Manca la voce italiana: scaricala dalle impostazioni di sintesi vocale del telefono."); return }
            t.setAudioAttributes(guidance); t.setSpeechRate(0.98f)
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { if (id == LAST) main.post { end(null) } }
                @Deprecated("Deprecated in Java") override fun onError(id: String?) { main.post { end("La voce del telefono non ha funzionato.") } }
                override fun onError(id: String?, code: Int) { main.post { end("La voce del telefono non ha funzionato.") } }
            })
            audio.requestAudioFocus(focus)
            // the intercom needs a moment to open: without it the first word is lost
            t.playSilentUtterance(700L, TextToSpeech.QUEUE_FLUSH, "wait")
            if (t.speak(text, TextToSpeech.QUEUE_ADD, null, LAST) != TextToSpeech.SUCCESS) { end("La voce del telefono non ha funzionato."); return }
            LogBus.log("[VOCE] said, ${text.length} letters")
        }

        private fun end(problem: String?) {
            if (over) return
            over = true; main.removeCallbacks(late)
            if (problem != null) LogBus.log("[VOCE] $problem")
            try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {}
            tts = null
            audio.abandonAudioFocusRequest(focus); done(problem)
        }
    }

    private const val LAST = "say"
}
