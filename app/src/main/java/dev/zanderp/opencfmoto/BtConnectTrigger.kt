// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Alexandru <https://alexandru.rocks> and the OpenCfMoto contributors.
// Part of OpenCfMoto. Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat

/**
 * Optional: when a chosen bonded device ACL-connects (helmet remote, watch, …),
 * open [MainActivity] and start Connect with the saved bike QR.
 */
class BtConnectTrigger : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (ScooterStart.testing && intent.action == ScooterStart.TEST_ACTION) {
            if (intent.hasExtra("dashcam")) { DvrWifi.testAway = intent.getIntExtra("dashcam", 0); LogBus.log("[CAM] test: dashcam ${if (DvrWifi.testAway == 1) "away" else "back"}"); return }
            val d = ScooterStart.device(context) ?: return
            ScooterStart.testFolded = intent.getBooleanExtra("folded", false)
            LogBus.log("[BT-TRIG] ${d.second} connected (test)")
            arrived(context, d.first, d.second)
            return
        }
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
        // v2.2: every early return is logged ([BT-TRIG]) — "doesn't connect by itself" reports came with
        // logs that showed nothing at all, so we couldn't tell "not configured" from "wrong device"
        // from "broadcast never arrived".
        val device = deviceFrom(intent)
        val mac = try { device?.address } catch (_: SecurityException) {
            LogBus.log("[BT-TRIG] ACL connected but no Bluetooth permission to read the device")
            return
        }
        val name = try { device?.name } catch (_: SecurityException) { null }
        arrived(context, mac, name)
    }

    /**
     * The scooter is on again and the session is being mended in place. If the TFT isn't back in 50 s, start afresh, as
     * RidePasca 0.6.5 does (see NOTICE): what always works by hand is Stop and then Connect. Only with the scooter's
     * Bluetooth still there, and never over another app that the rider is using.
     */
    private fun checkBack(app: Context, mac: String?, name: String?) {
        if (mac == null || !ScooterStart.isOn(app) || ConnectionState.phase == Phase.STREAMING) return
        val turn = ++checkTurn
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            val p = ConnectionState.phase
            if (turn != checkTurn || !AndroidAutoService.isRunning || p == Phase.STREAMING || p == Phase.STOPPED || p == Phase.IDLE || DirectLink.moving) return@postDelayed
            val here = connectedNow(app, mac)
            if (!here || !DvrWifi.mayOpenWindow(app)) { LogBus.log("[BT-TRIG] the TFT isn't back after 50 s (${p.name.lowercase()}, scooter's Bluetooth ${if (here) "here" else "gone"}) — going on quietly"); return@postDelayed }
            LogBus.log("→ BT trigger: ${name ?: "scooter"} is on but the TFT isn't back after 50 s (${p.name.lowercase()}) — starting afresh")
            stuck = true
            launchConnect(app, "TFT not back")
        }, 50_000L)
    }

    /** Android has no public question for this; if it doesn't answer, no. */
    private fun connectedNow(ctx: Context, mac: String): Boolean = try {
        if (ScooterStart.testing) true else {
            val d = ctx.getSystemService(android.bluetooth.BluetoothManager::class.java).adapter.getRemoteDevice(mac)
            d.javaClass.getMethod("isConnected").invoke(d) as Boolean
        }
    } catch (_: Exception) { false }

    private fun arrived(context: Context, mac: String?, name: String?) {
        // Whether or not the start with the scooter is on: a session already waiting for the TFT can go on at once.
        val dash = (BikeMemory.lastQr(context) ?: SimulatorTarget.fakeQr(context))?.ssid
        val scooter = dash != null && ScooterStart.startsAtOnce(name, dash)
        // Off for more than three minutes: Android Auto has been put to sleep, and after a while nobody looks for the TFT any more.
        val asleep = scooter && AndroidAutoService.isRunning && (AndroidAutoService.isParked || ConnectionState.phase == Phase.ERROR)
        if (scooter && AndroidAutoService.isRunning && !(asleep && ScooterStart.isOn(context))) { BikeWifiP2p.searchAgain(); checkBack(context.applicationContext, mac, name) }
        var want = AppSettings.btTriggerMac(context)
        if (want == null && mac != null && !AppSettings.btTriggerChosen(context) && looksLikeSavedBike(context, mac, name)) {
            // v2.3: riders believe "connect on Bluetooth" is on but never picked the device (field log
            // 17 Oct: "no trigger device set" all day while the dash kept connecting). The dash's
            // Bluetooth carries the same name as its Wi-Fi (ZT…) / the QR's address: adopt it.
            LogBus.log("[BT-TRIG] ${name ?: "?"} ($mac) is the saved bike — using it as the Bluetooth trigger from now on")
            AppSettings.setBtTrigger(context, mac, name ?: BikeMemory.lastQr(context)?.ssid)
            want = mac
        }
        if (want == null || mac == null) {
            LogBus.logThrottled("bttrig-off", "[BT-TRIG] ${name ?: "?"} connected · no trigger device set", 10 * 60_000L)
            return
        }
        if (!isTrigger(mac, name, want, AppSettings.btTriggerName(context))) {
            // Watch, earbuds, passing cars… keep it to one line per device per 10 min.
            LogBus.logThrottled("bttrig-$mac", "[BT-TRIG] ${name ?: "?"} ($mac) connected · not the trigger (${AppSettings.btTriggerName(context)} $want) — ignored", 10 * 60_000L)
            return
        }
        LogBus.log("[BT-TRIG] trigger device ${name ?: "?"} ($mac) connected · AA service=${AndroidAutoService.isRunning}")
        if (AndroidAutoService.isOrphan) {
            LogBus.log("[BT-TRIG] Android Auto service is up but has no session (left over) — connecting normally")
        } else if (asleep) {
            // A stop at work or for dinner is the end of a ride: the same start as with the app closed, because only an app in
            // front can bring Android Auto and the microphone back with the phone locked. (Until 26 Dec 2026 the session was
            // woken up without looking for the TFT's Wi-Fi: after 40 minutes nothing would have come of it.)
            if (!ScooterStart.first()) { LogBus.log("[BT-TRIG] already starting — ignored"); return }
            LogBus.log("→ BT trigger: ${name ?: mac} connected — the scooter is on again after a long stop, starting Connect")
            val pending = goAsync()
            launchConnect(context.applicationContext, "scooter on again") { pending.finish() }
            return
        } else if (AndroidAutoService.isRunning) {
            // v2: within 20 min of switching off, the service is still up and parked — it used to
            // swallow the trigger here. The dash's Bluetooth means the bike is on: resume now.
            if (AndroidAutoService.isParked) {
                LogBus.log("→ BT trigger: $mac connected — bike back, resuming the parked session")
                AndroidAutoService.requestResume()
            } else LogBus.log("[BT-TRIG] session already running — nothing to do")
            return
        }
        val saved = BikeMemory.lastQr(context) ?: SimulatorTarget.fakeQr(context)
        if (saved == null) {
            LogBus.log("→ BT trigger $mac ignored — no saved bike")
            return
        }
        // Locked from the app a moment ago: this is the same parked bike, not a new ride.
        if (!LockHold.allowsAuto(context, LockHold.Trigger.BT_CONNECTED)) return
        if (ScooterStart.justStopped()) { LogBus.log("[BT-TRIG] the rider has just disconnected — ignored"); return }
        // The SR450X: its Bluetooth is up only with the ignition on, and its Wi-Fi can't be seen with the phone locked.
        if (ScooterStart.startsAtOnce(name, saved.ssid) && WifiGate.isWifiEnabled(context)) {
            if (!ScooterStart.first()) { LogBus.log("[BT-TRIG] already starting — ignored"); return }
            LogBus.log("→ BT trigger: ${name ?: mac} connected — the scooter is on, starting Connect")
            val pending = goAsync()
            launchConnect(context.applicationContext, "scooter on") { pending.finish() }
            return
        }
        // The dash's Bluetooth can be up with the bike off (and the phone may connect walking past).
        // Only the bike's Wi-Fi means "on": connect if it's visible, else watch for it for a few minutes.
        when (BikeWifi.isSsidInRange(context, saved.ssid)) {
            true -> {
                LogBus.log("→ BT trigger: $mac connected and the bike's Wi-Fi is up — starting Connect")
                val pending = goAsync()
                launchConnect(context.applicationContext, "BT trigger") { pending.finish() }
            }
            else -> {
                LogBus.log("→ BT trigger: $mac connected — bike Wi-Fi not seen yet, watching for it")
                if (!BikeWatchService.start(context, BikeWatchService.Mode.SHORT)) {
                    val pending = goAsync()
                    launchConnect(context.applicationContext, "BT trigger (no watch)") { pending.finish() }
                }
            }
        }
    }

    internal fun notifyTapToConnect(ctx: Context, launch: Intent) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, ctx.getString(R.string.bt_trigger_channel), NotificationManager.IMPORTANCE_HIGH),
                )
            }
            val pi = PendingIntent.getActivity(
                ctx, 4310, launch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val n = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_power)
                .setContentTitle(ctx.getString(R.string.bt_trigger_title, BikeMemory.lastBikeName(ctx) ?: ""))
                .setContentText(ctx.getString(R.string.bt_trigger_text))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setTimeoutAfter(5 * 60_000L)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
            nm.notify(NOTIF_ID, n)
        } catch (e: Exception) {
            LogBus.log("BT trigger notification failed: $e")
        }
    }

    /**
     * Manel's Zontes dash is bonded twice: classic Bluetooth DC:0D:30:85:10:66 (what actually connects)
     * and DD:0D:30:85:10:66 (same chip, other address — probably the BLE bond the official app made).
     * The picker saved the DD one, so the trigger never matched. Accept the same name, or the same
     * address apart from the first byte.
     */
    private fun isTrigger(mac: String, name: String?, wantMac: String, wantName: String?): Boolean {
        if (mac.equals(wantMac, ignoreCase = true)) return true
        if (!name.isNullOrBlank() && !wantName.isNullOrBlank() && name.trim().length >= 4 &&
            name.trim().equals(wantName.trim(), ignoreCase = true)) return true
        return mac.length == 17 && wantMac.length == 17 && mac.substring(3).equals(wantMac.substring(3), ignoreCase = true)
    }

    /** The dash of the saved bike: same name as its Wi-Fi, or the address in its QR (last 5 bytes). */
    private fun looksLikeSavedBike(ctx: Context, mac: String, name: String?): Boolean {
        val qr = BikeMemory.lastQr(ctx) ?: return false
        val n = name?.trim().orEmpty()
        if (n.isNotEmpty() && qr.ssid.isNotBlank() && n.equals(qr.ssid.trim(), ignoreCase = true)) return true
        val tail = qr.mac?.uppercase()?.replace(":", "")?.takeLast(10) ?: return false
        if (tail.length == 10 && mac.uppercase().replace(":", "").endsWith(tail)) return true
        return n.length >= 6 && DashClock.nameLooksLikeDash(n) && n.uppercase().endsWith(tail.takeLast(6))
    }

    private fun deviceFrom(intent: Intent): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }

    companion object {
        /**
         * Open the app and start Connect from the background: a "tap to connect" notification first
         * (in case Android blocks the launch), then — with "display over other apps" — a 1 px overlay
         * for a moment, because Android 15+ only lets an overlay holder start an activity from the
         * background while one of its overlay windows is visible.
         */
        fun launchConnect(ctx: Context, reason: String, done: () -> Unit = {}) {
            val app = ctx.applicationContext
            val launch = Intent(app, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                putExtra(MainActivity.EXTRA_BT_TRIGGER, true)
            }
            BtConnectTrigger().notifyTapToConnect(app, launch)
            if (!Settings.canDrawOverlays(app)) {
                LogBus.log("→ $reason: no \"display over other apps\" permission — tap the notification to connect")
                done(); return
            }
            val main = Handler(Looper.getMainLooper())
            val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val dot = View(app).apply { setBackgroundColor(Color.TRANSPARENT) }
            main.post {
                var added = false
                try {
                    wm.addView(dot, WindowManager.LayoutParams(
                        1, 1,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                        PixelFormat.TRANSLUCENT,
                    ).apply { gravity = Gravity.TOP or Gravity.START })
                    added = true
                } catch (e: Exception) {
                    LogBus.log("$reason overlay failed: $e")
                }
                main.postDelayed({
                    try { app.startActivity(launch) } catch (e: Exception) { LogBus.log("$reason launch failed: $e") }
                    main.postDelayed({
                        if (added) try { wm.removeView(dot) } catch (_: Exception) {}
                        done()
                    }, 2500)
                }, 400)
            }
        }

        private const val CHANNEL = "bike_detected"
        private const val NOTIF_NO_NET = 4377
        @Volatile private var checkTurn = 0
        @Volatile private var stuck = false
        fun takeStuck(): Boolean = stuck.also { stuck = false }

        fun clearNoInternet(ctx: Context) { try { (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_NO_NET) } catch (_: Exception) {} }

        /** The phone has joined the dashcam's Wi-Fi by itself: the Assistant and the maps are without Internet. Say it once per ride. */
        fun notifyNoInternet(ctx: Context) {
            try {
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.createNotificationChannel(NotificationChannel(CHANNEL, ctx.getString(R.string.bt_trigger_channel), NotificationManager.IMPORTANCE_HIGH))
                val pi = PendingIntent.getActivity(ctx, NOTIF_NO_NET, Intent(android.provider.Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                val text = "Il telefono è entrato da solo nel Wi-Fi della dashcam. Quando sei fermo tocca qui, apri quella rete e premi Dimentica: poi ci entra solo Plancia."
                nm.notify(NOTIF_NO_NET, NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_wifi)
                    .setContentTitle("«Ehi Google» è senza Internet").setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
                    .setContentIntent(pi).setAutoCancel(true).setOnlyAlertOnce(true).setPriority(NotificationCompat.PRIORITY_HIGH).build())
            } catch (e: Exception) { LogBus.log("no-Internet notification failed: $e") }
        }
        const val NOTIF_ID = 4310

        private const val NOTIF_WIFI_OFF = 4311

        /** The dash's Bluetooth is up but the phone's Wi-Fi is off: we can't reach the bike by ourselves. */
        fun notifyWifiOff(ctx: Context) {
            LogBus.log("[BT-TRIG] phone Wi-Fi is off — asking the rider to switch it on")
            try {
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (Build.VERSION.SDK_INT >= 26) {
                    nm.createNotificationChannel(
                        NotificationChannel(CHANNEL, ctx.getString(R.string.bt_trigger_channel), NotificationManager.IMPORTANCE_HIGH),
                    )
                }
                val panel = if (Build.VERSION.SDK_INT >= 29) Intent(android.provider.Settings.Panel.ACTION_WIFI)
                    else Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)
                val pi = PendingIntent.getActivity(
                    ctx, NOTIF_WIFI_OFF, panel.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                val n = NotificationCompat.Builder(ctx, CHANNEL)
                    .setSmallIcon(R.drawable.ic_wifi)
                    .setContentTitle(ctx.getString(R.string.bt_trigger_wifi_off_title, BikeMemory.lastBikeName(ctx) ?: ""))
                    .setContentText(ctx.getString(R.string.bt_trigger_wifi_off_text))
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setTimeoutAfter(5 * 60_000L)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .build()
                nm.notify(NOTIF_WIFI_OFF, n)
            } catch (e: Exception) {
                LogBus.log("Wi-Fi off notification failed: $e")
            }
        }

        fun clearWifiOffNotification(ctx: Context) {
            try {
                (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_WIFI_OFF)
            } catch (_: Exception) {}
        }

        /** Connect started / live: the "tap to connect" fallback is no longer needed. */
        fun clearNotification(ctx: Context) {
            try {
                (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID)
            } catch (_: Exception) {}
        }
    }
}
