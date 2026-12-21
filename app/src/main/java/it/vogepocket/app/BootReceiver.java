// SPDX-License-Identifier: AGPL-3.0-or-later
package it.vogepocket.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Restores the parking timer alarms after the phone restarts. */
public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) { TimerAlarm.reschedule(context); DeadlineAlarm.afterBoot(context); }
    }
}
