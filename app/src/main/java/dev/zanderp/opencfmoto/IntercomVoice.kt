// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Voge Pocket TFT, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context

/**
 * The intercom's voice channel while the Assistant is listening, without touching the phone's audio mode: Bluetooth's own
 * "voice recognition" request, the one a headset uses to call an assistant. Off until the rider switches it on, and off
 * again by itself if the Assistant closes: the phone's microphone stays the safe way.
 */
@SuppressLint("MissingPermission")
object IntercomVoice {
    /** An Assistant closed sooner than this did not listen to anybody. */
    const val TOO_SHORT_MS = 2_000L

    @Volatile private var headset: BluetoothHeadset? = null
    @Volatile private var device: BluetoothDevice? = null

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("helmet_mic", Context.MODE_PRIVATE)
    fun wanted(ctx: Context) = prefs(ctx).getBoolean("intercom", false)
    /** It was on and the Assistant closed: switched off, and the page says so. */
    fun troubled(ctx: Context) = prefs(ctx).getBoolean("intercom_trouble", false)

    fun set(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("intercom", on).putBoolean("intercom_trouble", false).apply()
        LogBus.log("[MIC] intercom's microphone for the Assistant: ${if (on) "on (trial)" else "off"}")
        if (on) prepare(ctx)
    }

    fun gaveTrouble(ctx: Context) {
        prefs(ctx).edit().putBoolean("intercom", false).putBoolean("intercom_trouble", true).apply()
        LogBus.log("[MIC] the Assistant closed at once with the intercom's microphone — switched off, back to the phone's")
    }

    /** Bluetooth hands over its headset service a moment after being asked: so, before it is needed. */
    fun prepare(ctx: Context) {
        if (headset != null || !wanted(ctx)) return
        val app = ctx.applicationContext
        try {
            app.getSystemService(BluetoothManager::class.java)?.adapter?.getProfileProxy(app, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) { headset = proxy as? BluetoothHeadset }
                override fun onServiceDisconnected(profile: Int) { headset = null }
            }, BluetoothProfile.HEADSET)
        } catch (e: Exception) { LogBus.log("[MIC] headset service: $e") }
    }

    /** True when the request went out; the channel itself takes a second: see [ready]. */
    fun open(ctx: Context, name: String): Boolean {
        val h = headset ?: run { prepare(ctx); LogBus.log("[MIC] headset service not ready yet — the phone's microphone this time"); return false }
        return try {
            val d = h.connectedDevices.firstOrNull { it.name == name } ?: run { LogBus.log("[MIC] '$name' is not among the connected headsets"); return false }
            val ok = h.isAudioConnected(d) || h.startVoiceRecognition(d)
            LogBus.log("[MIC] intercom's voice channel ${if (ok) "asked for" else "refused"} (without touching the audio mode)")
            if (ok) device = d
            ok
        } catch (e: Exception) { LogBus.log("[MIC] intercom's voice channel: $e"); false }
    }

    fun ready(): Boolean = try { device?.let { headset?.isAudioConnected(it) } == true } catch (_: Exception) { false }

    fun close() {
        val d = device ?: return
        device = null
        try { headset?.stopVoiceRecognition(d) } catch (e: Exception) { LogBus.log("[MIC] closing the intercom's voice channel: $e") }
    }
}
