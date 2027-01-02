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
 * Deadline reminders: 7 days before, the day before and the day of each deadline, at 9:00.
 * Only the next reminder is kept in AlarmManager; when it fires, the due ones are shown and the next is set.
 * A service also has its kilometres ([Odometer]): 500 and 100 before and when they are reached, at the end of the ride.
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
        NotificationChannel channel = new NotificationChannel(CHANNEL, "Deadline", NotificationManager.IMPORTANCE_HIGH);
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
            long ask = guess(context, item);
            if (ask > now && ask < next) next = ask;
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
            long ask = guess(context, item);
            if (ask > last && ask <= now + 60_000L) near(context, item);
        }
        prefs.edit().putLong("last", now + 60_000L).apply();
        schedule(context);
    }

    /** The kilometres have changed by hand: the guess of the date changes with them. */
    static void replan(Context context) { schedule(context); }

    /**
     * A service can come near without the TFT ever being connected. The morning when, going on as usual, 500 km should be left, the
     * rider is asked what the scooter says; 0 when it can't be guessed or was already told.
     */
    private static long guess(Context context, JSONObject item) {
        double target = item.optDouble("km", -1);
        if (target <= 0 || !Odometer.on(context) || told(context, item) <= Odometer.LEFT[0]) return 0;
        long at = Odometer.when(context, target, Odometer.LEFT[0]);
        if (at == 0) return 0;
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(at);
        if (c.get(Calendar.HOUR_OF_DAY) >= HOUR) c.add(Calendar.DAY_OF_YEAR, 1);
        c.set(Calendar.HOUR_OF_DAY, HOUR); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    /** The smallest distance already told for this item and these kilometres; a new target starts again. */
    private static int told(Context context, JSONObject item) {
        String t = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("km:" + item.optString("id"), "");
        String[] p = t.split("/");
        try { return p.length == 2 && Double.parseDouble(p[0]) == item.optDouble("km", -1) ? Integer.parseInt(p[1]) : Integer.MAX_VALUE; } catch (NumberFormatException e) { return Integer.MAX_VALUE; }
    }

    private static void tell(Context context, JSONObject item, int step) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("km:" + item.optString("id"), item.optDouble("km", -1) + "/" + step).apply();
    }

    /** The first service by kilometres; NaN when there is none. */
    static double nearestKm(Context context) {
        JSONArray items = list(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE));
        double first = Double.NaN;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            double target = item == null ? -1 : item.optDouble("km", -1);
            if (target > 0 && (Double.isNaN(first) || target < first)) first = target;
        }
        return first;
    }

    /** At the end of a ride: the services that are near by kilometres, each step once. */
    static void byDistance(Context context) {
        JSONArray items = list(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE));
        double km = Odometer.km(context);
        if (km < 0) return;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            double target = item == null ? -1 : item.optDouble("km", -1);
            if (target <= 0) continue;
            double left = target - km;
            int step = -1;
            for (int s : Odometer.LEFT) if (left <= s) step = s;       // the nearest one, if a long ride has passed two
            if (step < 0 || step >= told(context, item)) continue;
            tell(context, item, step);
            String far = String.format(Locale.ITALY, "%,d", Math.round(Math.max(left, 0)));
            show(context, item.optString("title", "Tagliando") + (left > 0 ? ": mancano circa " + far + " km" : ": chilometri raggiunti"),
                    "Previsto a " + String.format(Locale.ITALY, "%,d", Math.round(target)) + " km. Controlla quanti ne segna lo scooter e apri Deadline.",
                    left > 0 ? 0xFFC4F03B : 0xFFE2382D, item.optString("id") + "/km");
        }
        schedule(context);
    }

    private static void near(Context context, JSONObject item) {
        tell(context, item, Odometer.LEFT[0]);
        show(context, item.optString("title", "Tagliando") + ": potrebbe essere vicino",
                "Secondo i km che fai di solito mancano circa 500 km. Quanti ne segna lo scooter? Scrivilo nel Garage.", 0xFFC4F03B, item.optString("id") + "/km");
    }

    private static PendingIntent pending(Context context) {
        Intent intent = new Intent(context, DeadlineAlarm.class).setAction(CHECK);
        return PendingIntent.getBroadcast(context, 31, intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static void notify(Context context, JSONObject item, int before) {
        String title = item.optString("title", "Scadenza");
        String when = before == 0 ? "scade oggi" : before == 1 ? "scade domani" : "scade tra " + before + " giorni";
        String day;
        try {
            Date d = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).parse(item.optString("date"));
            day = d == null ? "" : new SimpleDateFormat("EEEE d MMMM yyyy", Locale.ITALY).format(d);
        } catch (Exception e) { day = ""; }
        String text = (day.isEmpty() ? "" : "Scadenza: " + day + ". ") + "Apri Deadline per registrare il rinnovo.";
        show(context, title + " " + when, text, before == 0 ? 0xFFE2382D : 0xFFC4F03B, item.optString("id") + "/" + before);
    }

    private static void show(Context context, String title, String text, int color, String id) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        createChannel(context);
        Intent open = new Intent(context, MainActivity.class).putExtra("page", "deadline")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        PendingIntent tap = PendingIntent.getActivity(context, 8, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification note = new Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_deadline)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setCategory(Notification.CATEGORY_REMINDER)
                .setAutoCancel(true)
                .setColor(color)
                .setContentIntent(tap)
                .build();
        try { manager.notify(id.hashCode(), note); } catch (SecurityException ignored) { }
    }

    @Override public void onReceive(Context context, Intent intent) {
        if (CHECK.equals(intent.getAction())) check(context);
    }
}
