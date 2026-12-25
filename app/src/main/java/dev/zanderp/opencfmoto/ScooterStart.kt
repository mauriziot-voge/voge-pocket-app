// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.os.SystemClock

/**
 * «Collega da solo quando accendi lo scooter»: one switch over [BtConnectTrigger]. The rider doesn't look for a Bluetooth
 * device in a list: the scooter's is recognised by its name (VOGE-…, the same as its Wi-Fi without «DIRECT-»).
 *
 * The TFT's Bluetooth is up only with the ignition on (logs of 22 and 23 Dec 2026), so its arrival is the start of a ride.
 * There is no point in waiting to see its Wi-Fi: with the phone locked Android doesn't show the list of the networks, and
 * a Wi-Fi Direct group can't be asked for in advance either.
 */
object ScooterStart {
    /** Test builds only: the rehearsal has no Bluetooth scooter, so it knocks with this action instead. */
    const val TEST_ACTION = "it.vogepocket.TEST_SCOOTER_ON"
    private const val TEST_NAME = "VOGE-PROVA"
    private const val AGAIN_MS = 15_000L
    private const val AFTER_STOP_MS = 60_000L
    @Volatile private var lastAt = 0L
    @Volatile private var stoppedAt = 0L

    /** Test builds only: a closed folding phone, whose main screen can't light up. */
    @Volatile var testFolded = false

    val testing: Boolean get() = BuildConfig.SIM_IP.isNotEmpty()

    /** The scooter among the devices paired with the phone (address, name), or null. */
    fun device(ctx: Context): Pair<String, String>? {
        if (testing) return "02:00:00:00:00:01" to TEST_NAME
        val all = BluetoothHelper.bondedDevices(ctx)
        val own = BikeMemory.lastQr(ctx)?.ssid.orEmpty().removePrefix("DIRECT-").trim()
        return all.firstOrNull { own.isNotEmpty() && it.second.trim().equals(own, ignoreCase = true) }
            ?: all.firstOrNull { HelmetMic.isScooter(it.second) }
    }

    fun isOn(ctx: Context): Boolean = AppSettings.btTriggerMac(ctx) != null

    /** False: the scooter isn't among the paired devices yet. */
    fun set(ctx: Context, on: Boolean): Boolean {
        val d = if (on) device(ctx) ?: return false else null
        AppSettings.setBtTrigger(ctx, d?.first, d?.second)
        AppSettings.setBtTriggerChosen(ctx)
        LogBus.log("[AUTO] start with the scooter: " + if (on) "on (${d?.second})" else "off")
        return true
    }

    /** [name]'s Bluetooth means «ignition on»: no need to look for the scooter's Wi-Fi first. A helmet or a watch doesn't. */
    fun startsAtOnce(name: String?, ssid: String): Boolean = when {
        testing -> name == TEST_NAME
        !BikeMemory.isDirect(ssid) || name.isNullOrBlank() -> false
        else -> HelmetMic.isScooter(name) || name.trim().equals(ssid.removePrefix("DIRECT-").trim(), ignoreCase = true)
    }

    /** The rider has just pressed Scollega: the scooter's Bluetooth coming and going must not undo it. */
    fun stoppedByHand() { stoppedAt = SystemClock.elapsedRealtime() }
    fun justStopped(): Boolean = stoppedAt != 0L && SystemClock.elapsedRealtime() - stoppedAt < AFTER_STOP_MS

    /** The two Bluetooth links of the same TFT (and their retries) arrive one after the other: one start is enough. */
    fun first(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (lastAt != 0L && now - lastAt < AGAIN_MS) return false
        lastAt = now
        return true
    }
}
