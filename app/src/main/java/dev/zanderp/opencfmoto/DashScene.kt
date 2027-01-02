// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.graphics.Bitmap

/**
 * A screen laid over Android Auto: pieces of a sheet of [W] × [H], the free part of the SR450X's dash, scaled for any other.
 * Everything is called on the thread that draws the dash.
 */
interface DashScene {
    /** A piece of the sheet. [opaque]: nothing of the map shows through it. */
    class Area(val x: Int, val y: Int, val w: Int, val h: Int, val opaque: Boolean)

    val areas: List<Area>
    /** Left, top, right, bottom of the sheet: what Android Auto must leave free. */
    val insets: IntArray
    /** The map isn't seen at all. */
    val covers: Boolean

    /** What each piece would show now: a piece is drawn again only when its own entry has changed. */
    fun look(): List<Any?>

    /** Piece [i], in [w] × [h] pixels; the bitmap belongs to the scene and is used again. */
    fun paint(i: Int, w: Int, h: Int): Bitmap?

    companion object { const val W = 1024; const val H = 464 }
}
