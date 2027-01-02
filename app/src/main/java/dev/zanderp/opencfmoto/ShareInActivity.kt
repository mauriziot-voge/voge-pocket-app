// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Plancia, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast

/**
 * «Condividi → Plancia», from the gallery or from a chat: a theme of the group, or a photo that becomes the background of the
 * TFT. It has no screen of its own: it takes the picture while it may read it, and opens the page that deals with it.
 */
class ShareInActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        @Suppress("DEPRECATION")
        val uri: Uri? = if (intent?.action != Intent.ACTION_SEND) null else if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else intent.getParcelableExtra(Intent.EXTRA_STREAM)
        if (uri == null || uri.scheme != "content") { finish(); return }
        Thread {
            val ok = TftTheme.receive(applicationContext, uri)
            runOnUiThread {
                if (ok) startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(TftTheme.EXTRA_IN, true))
                else Toast.makeText(this, "Non riesco ad aprire questa immagine.", Toast.LENGTH_LONG).show()
                finish()
            }
        }.start()
    }
}
