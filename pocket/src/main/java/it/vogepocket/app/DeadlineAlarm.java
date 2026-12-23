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
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * Voge Deadline reminders: 7 days before, the day before and the day of each deadline, at 9:00.
 * Only the next reminder is kept in AlarmManager; when it fires, the due ones are shown and the next is set.
 */
public final class DeadlineAlarm extends BroadcastReceiver {
    private static final String PREFS = "deadlines";
    private static final String CHANNEL = "deadline_alert";
    static final String CHECK = "it.vogepocket.app.DEADLINE_CHECK";
    private static final int HOUR = 9;
    private static final int[] BEFORE = {7, 1, 0};

    static void createChannel(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        NotificationChannel channel = new NotificationChannel(CHANNEL, "Voge Deadline", NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription("Avvisi di assicurazione, bollo, revisione, tagliando e altre scadenze");
        channel.enableVibration(true);
        manager.createNotificationChannel(channel);
    }

    /** Saves the list sent by the app and plans the next reminder. Reminders already in the past are not shown. */
    static void update(Context context, String json) {
        JSONArray list;
        try { list = new JSONArray(json == null ? "[]" : json); } catch (Exception e) { return; }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("list", list.toString())
                .putLong("last", System.currentTimeMillis())
                .apply();
        schedule(context);
    }

    /** After a restart: shows the reminders missed while the phone was off (last 36 hours), then plans the next. */
    static void afterBoot(Context context) {
        check(context);
    }

    private static long reminderTime(String date, int daysBefore) {
        try {
            Date day = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).parse(date);
            if (day == null) return 0;
            Calendar c = Calendar.getInstance();
            c.setTime(day);
            c.add(Calendar.DAY_OF_YEAR, -daysBefore);
            c.set(Calendar.HOUR_OF_DAY, HOUR);
            c.set(Calendar.MINUTE, 0);
            c.set(Calendar.SECOND, 0);
            c.set(Calendar.MILLISECOND, 0);
            return c.getTimeInMillis();
        } catch (Exception e) {
            return 0;
        }
    }

    private static JSONArray list(SharedPreferences prefs) {
        try { return new JSONArray(prefs.getString("list", "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    private static void schedule(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        JSONArray items = list(prefs);
        long now = System.currentTimeMillis(), next = Long.MAX_VALUE;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            for (int before : BEFORE) {
                long at = reminderTime(item.optString("date"), before);
                if (at > now && at < next) next = at;
            }
        }
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        if (alarms == null) return;
        PendingIntent intent = pending(context);
        alarms.cancel(intent);
        if (next == Long.MAX_VALUE) return;
        boolean exact = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms();
        try {
            if (exact) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, intent);
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, intent);
        } catch (SecurityException denied) {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, intent);
        }
    }

    private static void check(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        JSONArray items = list(prefs);
        long now = System.currentTimeMillis();
        long last = Math.max(prefs.getLong("last", 0), now - 36L * 3600_000L);
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            for (int before : BEFORE) {
                long at = reminderTime(item.optString("date"), before);
                if (at > last && at <= now + 60_000L) notify(context, item, before);
            }
        }
        prefs.edit().putLong("last", now + 60_000L).apply();
        schedule(context);
    }

    private static PendingIntent pending(Context context) {
        Intent intent = new Intent(context, DeadlineAlarm.class).setAction(CHECK);
        return PendingIntent.getBroadcast(context, 31, intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static void notify(Context context, JSONObject item, int before) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        createChannel(context);
        String title = item.optString("title", "Scadenza");
        String when = before == 0 ? "scade oggi" : before == 1 ? "scade domani" : "scade tra " + before + " giorni";
        String day;
        try {
            Date d = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).parse(item.optString("date"));
            day = d == null ? "" : new SimpleDateFormat("EEEE d MMMM yyyy", Locale.ITALY).format(d);
        } catch (Exception e) { day = ""; }
        String text = (day.isEmpty() ? "" : "Scadenza: " + day + ". ") + "Apri Voge Deadline per registrare il rinnovo.";
        Intent open = new Intent(context, MainActivity.class).putExtra("page", "deadline")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        PendingIntent tap = PendingIntent.getActivity(context, 8, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification note = new Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_deadline)
                .setContentTitle(title + " " + when)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setCategory(Notification.CATEGORY_REMINDER)
                .setAutoCancel(true)
                .setColor(before == 0 ? 0xFFE2382D : 0xFFC4F03B)
                .setContentIntent(tap)
                .build();
        try { manager.notify((item.optString("id") + "/" + before).hashCode(), note); } catch (SecurityException ignored) { }
    }

    @Override public void onReceive(Context context, Intent intent) {
        if (CHECK.equals(intent.getAction())) check(context);
    }
}
