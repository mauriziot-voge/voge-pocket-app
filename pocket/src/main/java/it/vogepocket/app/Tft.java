// SPDX-License-Identifier: AGPL-3.0-or-later
package it.vogepocket.app;

import android.app.Activity;

/** What Voge Pocket knows of its TFT section. The section itself lives in :app, which fills [link] when the app starts. */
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
        /** JSON: on (the rider wants the spot saved by itself) and, if there is one, lat, lon, accuracy, time. */
        String autoPark();
        void setAutoPark(boolean on);
    }

    public static volatile Link link;

    private Tft() { }
}
