// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Voge Pocket TFT, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

/** When to ask Android again for the dash's Wi-Fi Direct group (pure). */
object DirectRetry {
    /** Right after a request Android repeats the old "no group" a couple of times: that is not an answer yet. */
    const val SETTLE_MS = 2_500L
    /** Android gives up by itself after about 10 s. Without a word for this long, the request is dead. */
    const val SILENT_MS = 13_000L
    const val PAUSE_MS = 500L

    /** A "no group" received now ends the request made at [askedAt]. */
    fun over(now: Long, askedAt: Long) = askedAt > 0L && now - askedAt >= SETTLE_MS

    fun again(now: Long, askedAt: Long, endedAt: Long) = askedAt > 0L && (endedAt > askedAt || now - askedAt >= SILENT_MS)
}
