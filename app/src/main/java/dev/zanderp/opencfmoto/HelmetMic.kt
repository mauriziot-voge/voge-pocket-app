// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Voge Pocket TFT, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import kotlin.concurrent.thread

/**
 * The rider's voice, 16 kHz mono, from the first microphone that really delivers sound.
 *
 * On the first ride with the SR450X (22 Dec 2026, Galaxy Z Flip7, Android 17, Android Auto 18.2) the Assistant opened but
 * heard nothing for its whole 10 s: Android said "Bluetooth headset", then "phone mic", and the samples were silent. Which
 * route works depends on the phone and on the intercom, so nothing is taken for granted here: each [Route] is opened in
 * turn, its samples are measured, and a route that stays at digital silence is left for the next one. The one that worked
 * is remembered, so the following command starts there straight away.
 *
 * Second ride (23 Dec 2026, morning): the command was understood, but from the phone's own microphone. While the Assistant
 * holds the phone's audio mode (Android 17: "assistant conversation") Android ignores our choice of voice device.
 * Third ride (same day, 0.3.3): we took the audio mode ourselves to get the intercom, and the Assistant closed at once,
 * seven times out of seven. So, while the Assistant is listening:
 *  - the audio mode is never touched ([Route.HEADSET_CALL] is for the test only);
 *  - whatever Android gives us is sent from the first moment, the phone's own microphone too;
 *  - the intercom can be asked for in another way, [IntercomVoice], only if the rider switched it on.
 */
class HelmetMic(private val ctx: Context, private val onAudio: ((ShortArray, Int) -> Unit)? = null) {

    enum class Route(val label: String, val patienceMs: Long) {
        /** The intercom as a headset, the usual way. Its voice channel can take over a second to open. */
        HEADSET("interfono", 1500),
        /** The same intercom, opened like a phone call: some phones only connect the voice channel this way. */
        HEADSET_CALL("interfono (come in chiamata)", 1500),
        /** The phone's own microphone: better than silence, and it tells the phone's fault from the intercom's. */
        PHONE("telefono", 900),
    }

    companion object {
        const val RATE = 16000
        private const val CHUNK = RATE / 50                 // 20 ms
        /**
         * Only exact zeros are silence. A good intercom mutes itself between two sentences: the Cardo of 23 Dec stays at
         * 2 out of 32767 while the rider is quiet, and that must not look like a dead microphone.
         */
        private const val SILENCE = 0
        /** The intercom is really connected but still at zero: wait for the rider to speak before giving up on it. */
        private const val QUIET_INTERCOM_MS = 4000L
        private const val PREFS = "helmet_mic"

        /** Android Auto (or the test) is recording: nobody else should touch audio focus or volume meanwhile. */
        @Volatile var active = false
            private set
        @Volatile private var closedAt = 0L
        /** Also true for a moment after closing: the Assistant is answering. */
        fun busy() = active || SystemClock.elapsedRealtime() - closedAt < 2500

        // For the test page.
        @Volatile var level = 0; private set
        @Volatile var route = ""; private set
        @Volatile var device = ""; private set
        @Volatile var works = false; private set
        /** A voice was heard since the microphone opened, not just its background noise. */
        @Volatile var voice = false; private set
        /** Where the Assistant last heard a voice from: "telefono" or the intercom's name. */
        @Volatile var lastCommand = ""; private set
        /** The one that is open now: a new one (the Assistant during the test) takes its place. */
        @Volatile private var current: HelmetMic? = null
        private const val VOICE_PEAK = 700

        /** The headsets that can carry a voice. The scooter also shows up as one, but the helmet is what we want. */
        fun headset(am: AudioManager): AudioDeviceInfo? = try {
            val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) am.availableCommunicationDevices
                else am.getDevices(AudioManager.GET_DEVICES_INPUTS).toList()
            list.filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET) }
                .minByOrNull { if (isScooter(it.productName?.toString())) 1 else 0 }
        } catch (_: Exception) { null }

        fun isScooter(name: String?) = name?.startsWith("VOGE", ignoreCase = true) == true
    }

    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    @Volatile private var running = false
    val isRunning: Boolean get() = running
    private var worker: Thread? = null
    private var modeSet = false
    private var commSet = false
    /** The Assistant is listening (not the rider's test). */
    private val assistant = onAudio != null
    private var openedAt = 0L
    /** The intercom's voice channel was asked for through [IntercomVoice]. */
    private var viaCall = false

    /** False when the microphone can't be opened at all (permission, or every route refused). */
    fun start(): Boolean {
        if (running) return true
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            LogBus.log("[MIC] no RECORD_AUDIO permission — voice won't work. Grant it in the app.")
            return false
        }
        current?.takeIf { it !== this }?.stop("another one opens")
        val bt = headset(am)
        val name = bt?.productName?.toString().orEmpty()
        val order = order(name, bt != null).let { o -> if (assistant || am.mode != AudioManager.MODE_NORMAL) o - Route.HEADSET_CALL else o }
        viaCall = bt != null && assistant && IntercomVoice.wanted(ctx) && IntercomVoice.open(ctx, name)
        LogBus.log("[MIC] headset: ${if (bt == null) "none" else "$name (type ${bt.type})"} · audio mode ${am.mode} · routes: ${order.joinToString { it.name }}")
        var i = 0
        var rec: AudioRecord? = null
        while (i < order.size) { rec = open(order[i], bt); if (rec != null) break; i++ }
        val first = rec ?: run { close(null); return false }
        current = this; running = true; active = true; works = false; voice = false; level = 0; openedAt = SystemClock.elapsedRealtime()
        worker = thread(name = "helmet-mic", isDaemon = true) { pump(first, order, i, bt, name) }
        return true
    }

    fun stop(reason: String) {
        if (!running) return
        running = false
        try { worker?.join(400) } catch (_: InterruptedException) {}
        worker = null
        if (current === this) current = null
        // Closed almost at once with the intercom's way on: that is how the Assistant reacts when it is disturbed.
        if (viaCall && SystemClock.elapsedRealtime() - openedAt < IntercomVoice.TOO_SHORT_MS) IntercomVoice.gaveTrouble(ctx)
        active = false; closedAt = SystemClock.elapsedRealtime(); level = 0
        LogBus.log("[MIC] stopped ($reason)")
    }

    private fun order(name: String, headset: Boolean): List<Route> {
        if (!headset) return listOf(Route.PHONE)
        val best = prefs.getString("best:$name", null)?.let { b -> Route.entries.firstOrNull { it.name == b } }
        // The phone's microphone is only a last resort: in a pocket it is useless, so the intercom is always tried again.
        val base = listOf(Route.HEADSET, Route.HEADSET_CALL, Route.PHONE)
        return if (best == null || best == Route.PHONE) base else listOf(best) + (base - best)
    }

    @SuppressLint("MissingPermission")
    private fun open(r: Route, bt: AudioDeviceInfo?): AudioRecord? {
        try {
            when (r) {
                Route.PHONE -> { mode(false); comm(null) }
                Route.HEADSET -> { mode(false); if (viaCall) comm(null) else comm(bt) }
                Route.HEADSET_CALL -> { mode(true); comm(bt) }
            }
            val source = if (r == Route.HEADSET_CALL) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
            val size = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(CHUNK * 2 * 8)
            val b = AudioRecord.Builder().setAudioSource(source)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                .setBufferSizeInBytes(size)
            // Two apps recording at once: Android gives silence to the one it considers less important. This says it is us.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) b.setPrivacySensitive(true)
            val rec = b.build()
            if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); LogBus.log("[MIC] ${r.name}: did not open"); return null }
            val want = when (r) {
                Route.PHONE -> am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                else -> am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == bt?.type }
            }
            if (want != null) rec.preferredDevice = want
            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) { rec.release(); LogBus.log("[MIC] ${r.name}: refused to record"); return null }
            return rec
        } catch (e: Exception) { LogBus.log("[MIC] ${r.name}: $e"); return null }
    }

    private fun pump(first: AudioRecord, order: List<Route>, start: Int, bt: AudioDeviceInfo?, name: String) {
        var rec: AudioRecord? = first
        var i = start
        var since = SystemClock.elapsedRealtime()
        var real = 0; var heard = false; var quiet = 0L
        var peak = 0; var n = 0
        var handed = false
        val buf = ShortArray(CHUNK)
        route = order[i].label; device = ""
        try {
            while (running) {
                val r = rec ?: break
                val got = try { r.read(buf, 0, buf.size) } catch (_: Exception) { -1 }
                if (got <= 0) { if (!running) break; Thread.sleep(20); quiet += 20 } else {
                    var p = 0
                    for (k in 0 until got) { val a = if (buf[k] < 0) -buf[k].toInt() else buf[k].toInt(); if (a > p) p = a }
                    if (p > peak) peak = p
                    if (p > VOICE_PEAK) voice = true
                    level = ((level * 3 + minOf(100, p / 90)) / 4)
                    if (p > SILENCE) { real++; quiet = 0 } else quiet += 20
                    if (viaCall && !handed && IntercomVoice.ready()) {
                        handed = true
                        am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == bt?.type }?.let { r.preferredDevice = it }
                        LogBus.log("[MIC] intercom's voice channel open after ${SystemClock.elapsedRealtime() - since} ms — asking for its microphone (now ${input(r)}, mode ${am.mode})")
                    }
                    try { onAudio?.invoke(buf, got) } catch (e: Exception) { LogBus.log("[MIC] send failed: $e"); break }
                }
                if (real >= 5) works = true
                // The intercom is there but Android gives us the phone's microphone: good enough to be understood.
                val standIn = bt != null && order[i] != Route.PHONE && r.routedDevice.let { it == null || it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                if (!heard && real >= 5) {
                    heard = true
                    LogBus.log("[MIC] ${order[i].name} delivers sound after ${SystemClock.elapsedRealtime() - since} ms (${input(r)}) · mode ${am.mode}")
                    if (bt != null && !standIn && order[i] != Route.PHONE) prefs.edit().putString("best:$name", order[i].name).apply()
                }
                if (++n % 50 == 0) {                        // once a second
                    device = r.routedDevice?.let { if (it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC) "telefono" else it.productName?.toString() }.orEmpty()
                    if (assistant && voice && device.isNotEmpty()) lastCommand = device
                    LogBus.log("[MIC] ${order[i].name} · ${input(r)} · peak $peak · silenced=${r.activeRecordingConfiguration?.isClientSilenced ?: "?"} · mode ${am.mode}")
                    peak = 0
                }
                // Silent from the beginning: this route is mute. (Once it has worked, pauses are just the rider being quiet.)
                val linked = bt != null && order[i] != Route.PHONE && !standIn && r.activeRecordingConfiguration?.isClientSilenced != true
                val mute = !heard && quiet >= if (linked) QUIET_INTERCOM_MS else order[i].patienceMs
                if (mute) {
                    LogBus.log("[MIC] ${order[i].name}: only silence for " +
                        "${SystemClock.elapsedRealtime() - since} ms (${input(r)}, silenced=${r.activeRecordingConfiguration?.isClientSilenced ?: "?"}, mode ${am.mode}, voice device ${voiceDevice()})${others()}")
                    val left = (i + 1 until order.size).toList()
                    var next: AudioRecord? = null
                    var j = i
                    if (left.isNotEmpty()) {
                        try { r.stop() } catch (_: Exception) {}
                        try { r.release() } catch (_: Exception) {}
                        rec = null
                        for (k in left) { j = k; next = open(order[k], bt); if (next != null) break }
                    }
                    if (next == null) {
                        if (rec == null) { LogBus.log("[MIC] no other microphone to try"); break }
                        quiet = Long.MIN_VALUE / 2           // last one: stay on it
                    } else {
                        rec = next; i = j; since = SystemClock.elapsedRealtime(); quiet = 0; real = 0
                        route = order[i].label
                        LogBus.log("[MIC] → trying ${order[i].name}")
                    }
                }
            }
        } catch (_: InterruptedException) {
        } finally { close(rec) }
    }

    private fun input(r: AudioRecord): String = r.routedDevice?.let { "${it.productName}, type ${it.type}" } ?: "input unknown"

    private fun voiceDevice(): String = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) am.communicationDevice?.let { "${it.productName}, type ${it.type}" } ?: "none" else "?"
    } catch (_: Exception) { "?" }

    /** Who else is recording right now: explains a "silenced=true". */
    private fun others(): String = try {
        am.activeRecordingConfigurations.joinToString(prefix = " · recording now: ") { "source ${it.clientAudioSource} on type ${it.audioDevice?.type} silenced=${it.isClientSilenced}" }
    } catch (_: Exception) { "" }

    private fun mode(call: Boolean) {
        if (call == modeSet) return
        try { am.mode = if (call) AudioManager.MODE_IN_COMMUNICATION else AudioManager.MODE_NORMAL; modeSet = call } catch (e: Exception) { LogBus.log("[MIC] audio mode: $e") }
    }

    private fun comm(d: AudioDeviceInfo?) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (d == null) { if (commSet) am.clearCommunicationDevice(); commSet = false }
                else { val ok = am.setCommunicationDevice(d); commSet = true; if (!ok) LogBus.log("[MIC] the intercom refused the voice channel") }
            } else @Suppress("DEPRECATION") {
                if (d == null) { if (commSet) { am.isBluetoothScoOn = false; am.stopBluetoothSco() }; commSet = false }
                else { am.startBluetoothSco(); am.isBluetoothScoOn = true; commSet = true }
            }
        } catch (e: Exception) { LogBus.log("[MIC] intercom routing: $e") }
    }

    private fun close(rec: AudioRecord?) {
        try { rec?.stop() } catch (_: Exception) {}
        try { rec?.release() } catch (_: Exception) {}
        if (viaCall) IntercomVoice.close()
        mode(false); comm(null)
    }
}
