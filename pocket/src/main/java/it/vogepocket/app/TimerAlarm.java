// SPDX-License-Identifier: AGPL-3.0-or-later
package it.vogepocket.app;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.os.Build;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Parking timer: countdown notification, warning 10 minutes before the end and an alert at the end. */
public final class TimerAlarm extends BroadcastReceiver {
    private static final String PREFS = "timer";
    private static final String CH_LIVE = "timer_live";
    private static final String CH_ALERT = "timer_alert";
    private static final int NOTE_LIVE = 41;
    private static final int NOTE_ALERT = 42;
    static final String WARN = "it.vogepocket.app.TIMER_WARN";
    static final String END = "it.vogepocket.app.TIMER_END";
    static final String EXTEND = "it.vogepocket.app.TIMER_EXTEND";
    static final String STOP = "it.vogepocket.app.TIMER_STOP";

    static void createChannels(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        NotificationChannel live = new NotificationChannel(CH_LIVE, "Sosta in corso", NotificationManager.IMPORTANCE_LOW);
        live.setDescription("Conto alla rovescia del timer parcheggio");
        live.setShowBadge(false);
        NotificationChannel alert = new NotificationChannel(CH_ALERT, "Avvisi del timer", NotificationManager.IMPORTANCE_HIGH);
        alert.setDescription("Avviso 10 minuti prima e alla fine della sosta");
        alert.enableVibration(true);
        alert.setVibrationPattern(new long[] {0, 400, 250, 400, 250, 700});
        alert.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
        manager.createNotificationChannel(live);
        manager.createNotificationChannel(alert);
    }

    static long[] current(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long end = prefs.getLong("end", 0);
        if (end != 0 && end < System.currentTimeMillis() - 6L * 3600_000L) end = 0;
        return new long[] {end, prefs.getLong("start", 0)};
    }

    static void schedule(Context context, long end, long start) {
        createChannels(context);
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("end", end).putLong("start", start).apply();
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        if (alarms == null) return;
        long now = System.currentTimeMillis();
        alarms.cancel(pending(context, WARN));
        if (end - 10 * 60_000L > now + 30_000L) set(alarms, end - 10 * 60_000L, pending(context, WARN));
        set(alarms, end, pending(context, END));
        showLive(context, end);
    }

    static void cancel(Context context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply();
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        if (alarms != null) {
            alarms.cancel(pending(context, WARN));
            alarms.cancel(pending(context, END));
        }
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.cancel(NOTE_LIVE);
            manager.cancel(NOTE_ALERT);
        }
    }

    static void reschedule(Context context) {
        long[] state = current(context);
        if (state[0] > System.currentTimeMillis()) schedule(context, state[0], state[1]);
    }

    private static void set(AlarmManager alarms, long at, PendingIntent intent) {
        boolean exact = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms();
        try {
            if (exact) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent);
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent);
        } catch (SecurityException denied) {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent);
        }
    }

    private static PendingIntent pending(Context context, String action) {
        Intent intent = new Intent(context, TimerAlarm.class).setAction(action);
        return PendingIntent.getBroadcast(context, action.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static PendingIntent openApp(Context context) {
        Intent intent = new Intent(context, MainActivity.class).putExtra("page", "timer")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        return PendingIntent.getActivity(context, 7, intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static String hhmm(long time) {
        return new SimpleDateFormat("HH:mm", Locale.ITALY).format(new Date(time));
    }

    private static void showLive(Context context, long end) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        Notification note = new Notification.Builder(context, CH_LIVE)
                .setSmallIcon(R.drawable.ic_stat_timer)
                .setContentTitle("Sosta in corso")
                .setContentText("Scade alle " + hhmm(end))
                .setWhen(end)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_REMINDER)
                .setColor(0xFFC4F03B)
                .setContentIntent(openApp(context))
                .addAction(new Notification.Action.Builder(null, "+15 minuti", pending(context, EXTEND)).build())
                .addAction(new Notification.Action.Builder(null, "Annulla", pending(context, STOP)).build())
                .build();
        try { manager.notify(NOTE_LIVE, note); } catch (SecurityException ignored) { }
    }

    private static void alert(Context context, String title, String text) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        Notification note = new Notification.Builder(context, CH_ALERT)
                .setSmallIcon(R.drawable.ic_stat_timer)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setCategory(Notification.CATEGORY_ALARM)
                .setAutoCancel(true)
                .setColor(0xFFC4F03B)
                .setContentIntent(openApp(context))
                .build();
        try { manager.notify(NOTE_ALERT, note); } catch (SecurityException ignored) { }
    }

    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (action == null) return;
        long[] state = current(context);
        long end = state[0];
        switch (action) {
            case WARN:
                if (end > System.currentTimeMillis()) alert(context, "Mancano 10 minuti", "La sosta scade alle " + hhmm(end) + ". Torna allo scooter o prolunga il parcheggio.");
                break;
            case END:
                if (end == 0) break;
                NotificationManager manager = context.getSystemService(NotificationManager.class);
                if (manager != null) manager.cancel(NOTE_LIVE);
                alert(context, "Sosta scaduta", "Il timer del parcheggio è terminato alle " + hhmm(end) + ".");
                break;
            case EXTEND:
                if (end > System.currentTimeMillis()) schedule(context, end + 15 * 60_000L, state[1]);
                break;
            case STOP:
                cancel(context);
                break;
            default:
                break;
        }
    }
}
