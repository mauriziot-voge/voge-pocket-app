// SPDX-License-Identifier: AGPL-3.0-or-later
package it.vogepocket.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

/**
 * The scooter's own kilometres, as Plancia knows them: what the rider has read on the dash plus what the GPS has counted since,
 * while the TFT is connected. The scooter doesn't tell its kilometres to the phone, so rides without the TFT are missing until the
 * rider writes the number again. Only the sum is kept: no places, no route.
 */
public final class Odometer {
    private static final String PREFS = "odometer";
    private static final long DAY = 86_400_000L;
    /** The kilometres left at which the rider is told, in the order in which they are met. */
    static final int[] LEFT = {500, 100, 0};
    /** After this long, or this far, Plancia asks what the scooter says. */
    private static final int ASK_DAYS = 30, ASK_KM = 1000;

    private Odometer() { }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }

    /** The rider wants Plancia to count by itself. */
    public static boolean on(Context c) { return prefs(c).getBoolean("on", false) && prefs(c).getFloat("base", -1f) >= 0; }

    /** Number and answer of the page: [km] is what is written in the Garage, below zero when there is nothing. */
    static synchronized void set(Context c, double km, boolean on) {
        SharedPreferences p = prefs(c);
        long now = System.currentTimeMillis();
        SharedPreferences.Editor e = p.edit().putBoolean("on", on);
        if (km < 0) e.putFloat("base", -1f).putFloat("extra", 0f).remove("from").remove("fromKm");
        else {
            e.putFloat("base", (float) km).putFloat("extra", 0f).putLong("written", now);
            // Where the habit is measured from: the first number ever written, unless the scooter has changed or it was a mistake.
            if (!p.contains("from") || km < p.getFloat("fromKm", 0f)) e.putLong("from", now).putFloat("fromKm", (float) km);
        }
        e.apply();
        DeadlineAlarm.replan(c);
    }

    /** Metres just ridden, from the TFT section. */
    public static synchronized void add(Context c, double metres) {
        SharedPreferences p = prefs(c);
        if (metres <= 0 || p.getFloat("base", -1f) < 0) return;
        p.edit().putFloat("extra", (float) (p.getFloat("extra", 0f) + metres)).apply();
    }

    /** Kilometres to the nearest service, below zero when it is late; NaN when there is none or the scooter's own are unknown. */
    public static double toService(Context c) {
        double km = km(c);
        return km < 0 ? Double.NaN : DeadlineAlarm.nearestKm(c) - km;
    }

    /** Kilometres now; below zero when the rider has never written them. */
    public static double km(Context c) {
        SharedPreferences p = prefs(c);
        float base = p.getFloat("base", -1f);
        return base < 0 ? -1 : base + p.getFloat("extra", 0f) / 1000.0;
    }

    /** Kilometres a day, from at least two weeks and a hundred kilometres; 0 when it is too early to tell. */
    static double perDay(Context c) {
        SharedPreferences p = prefs(c);
        double days = (System.currentTimeMillis() - p.getLong("from", System.currentTimeMillis())) / (double) DAY, km = km(c) - p.getFloat("fromKm", 0f);
        return days < 14 || km < 100 ? 0 : km / days;
    }

    /**
     * When the scooter should have [left] kilometres to go before [target], going on as usual since the last time that something was
     * counted or written; 0 when it can't be said.
     */
    static long when(Context c, double target, int left) {
        double rate = perDay(c), km = km(c);
        if (rate <= 0 || km < 0) return 0;
        SharedPreferences p = prefs(c);
        long since = Math.max(p.getLong("written", 0), p.getLong("rode", 0));
        double days = (target - left - km) / rate;
        return days > 3650 ? 0 : since + (long) (Math.max(0, days) * DAY);
    }

    /** The scooter is off: is a service near? Never while riding. */
    public static void rideOver(Context c) {
        if (!on(c)) return;
        prefs(c).edit().putLong("rode", System.currentTimeMillis()).apply();
        DeadlineAlarm.byDistance(c);
    }

    static String json(Context c) {
        try {
            SharedPreferences p = prefs(c);
            double km = km(c);
            long written = p.getLong("written", 0);
            boolean on = on(c);
            boolean ask = on && (System.currentTimeMillis() - written > ASK_DAYS * DAY || p.getFloat("extra", 0f) > ASK_KM * 1000f);
            return new JSONObject().put("on", on).put("km", Math.floor(km)).put("perDay", perDay(c)).put("ask", ask).put("written", written).toString();
        } catch (Exception e) { return "{}"; }
    }
}
