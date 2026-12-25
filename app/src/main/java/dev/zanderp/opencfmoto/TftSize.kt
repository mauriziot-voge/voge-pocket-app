// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context

/**
 * «Grandezza di Android Auto»: how big its writing and buttons are on the TFT. Always drawn at 1280×720, which on the
 * SR450X's 1024×512 screen is sharper than the 800×480 every unknown dash starts with; only the density changes.
 *
 * SMALL is what the rider chose by hand on 23 Dec 2026 (1280×720 at 160 dpi) and lost by installing Plancia from scratch.
 */
enum class TftSize(val id: String, val dpi: Int) {
    SMALL("small", 160), MEDIUM("medium", 195), LARGE("large", 232);

    companion object {
        private const val PREFS = "tft_size"
        private const val VOGE = "37504"

        fun get(ctx: Context): TftSize {
            val id = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("size", null)
            return entries.firstOrNull { it.id == id } ?: SMALL
        }

        /** A choice made here wins over the engine's own pages (resolution, text size), which are put back to automatic. */
        fun set(ctx: Context, size: TftSize) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("size", size.id).apply()
            VideoPrefs.setResolution(ctx, ResolutionMode.AUTO)
            VideoPrefs.setDpiOverride(ctx, null)
            LogBus.log("[SIZE] Android Auto on the TFT: ${size.id} (1280x720 @${size.dpi}dpi)")
        }

        /** What Android Auto is asked for on this dash, or null for a dash that isn't the SR450X's. */
        fun spec(ctx: Context, qr: QrData): AaVideoSpec? =
            if (qr.modelId == VOGE || SimulatorTarget.ip(ctx) != null) AaVideoSpec(AaResolution.LANDSCAPE_1280x720, dpi = get(ctx).dpi) else null
    }
}
