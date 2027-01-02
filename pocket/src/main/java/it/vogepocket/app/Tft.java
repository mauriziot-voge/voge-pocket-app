// SPDX-License-Identifier: AGPL-3.0-or-later
package it.vogepocket.app;

import android.app.Activity;

/** What Plancia knows of its TFT section. The section itself lives in :app, which fills [link] when the app starts. */
public final class Tft {
    public interface Link {
        /** Opens the section, or brings it back in front as it was left. */
        void open(Activity from);
        /** JSON for the pages: phase, live, busy, saved, cam (what is on the TFT), usesCam, holdsCam. */
        String state();
        /** The TFT is showing the dashcam, or is about to. */
        boolean usesCamera();
        /** The app is inside the dashcam's Wi-Fi on behalf of the TFT. */
        boolean holdsCamera();
        /** A session with the dash is on: the phone's Wi-Fi is not free. */
        boolean busy();
        /** Back to Android Auto alone on the TFT; the dashcam's Wi-Fi stays. */
        void releaseCamera();
        /** Into the dashcam's Wi-Fi with what is saved, nothing on the TFT. Blocking; "" when in, else the reason. */
        String joinCamera() throws InterruptedException;
        void leaveCamera();
        /** JSON: ssid, saved, near[]. The dashcam's Wi-Fi as the app knows it, never its password. */
        String cameraWifi();
        /** False when the name or the password can't be right. */
        boolean saveCamera(String ssid, String password);
        /** A line in the report that the rider can send. */
        void log(String line);
        /** Rehearsals only: the simulated dashcam's address, or null. */
        String testHost();
        /** JSON: on (the rider wants the spot saved by itself) and, if there is one, lat, lon, accuracy, time. */
        String autoPark();
        void setAutoPark(boolean on);
        /** The nickname of the profile, for the greeting on the TFT. */
        void riderName(String name);
        /** The kilometres start or stop being counted ([Odometer]). */
        void countChanged();
        /** The position also with the phone locked, needed when the scooter starts the app by itself. */
        boolean alwaysPosition();
        void askAlways(Activity from);
        /** JSON of the last ride for «Il film del giro», without its positions; [full]: second by second. */
        String film(boolean full);
        void setFilm(boolean on);
    }

    public static volatile Link link;

    private Tft() { }
}
