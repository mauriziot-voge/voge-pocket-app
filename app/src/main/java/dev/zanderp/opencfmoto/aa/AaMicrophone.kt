// SPDX-License-Identifier: AGPL-3.0-or-later
// OpenCfMoto glue (uses AGPLv3 protocol from headunit-revived). Streams the phone's microphone to
// Android Auto over the AAP MIC channel, so "Hey Google" / the Assistant button works — the only
// hands-free way to set a destination on a bike. Ported from the ionutradu252/open-cfmoto fork.
package dev.zanderp.opencfmoto.aa

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import dev.zanderp.opencfmoto.aa.proto.Common
import dev.zanderp.opencfmoto.aa.proto.Media
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The head unit's microphone, as far as Android Auto is concerned.
 *
 * AA asks for the mic with MICROPHONE_REQUEST(open=true) whenever the Assistant starts; we answer
 * MICROPHONE_RESPONSE and then push raw PCM up the MIC channel until it asks us to close.
 *
 * Audio source: [dev.zanderp.opencfmoto.HelmetMic], which finds the microphone that really delivers sound.
 *
 * Format must match what [ServiceDiscoveryResponse] advertises: 16 kHz, 16-bit, mono.
 */
class AaMicrophone(
    private val context: Context,
    private val transport: AapTransport,
    private val log: (String) -> Unit,
) {
    companion object {
        const val SAMPLE_RATE = 16000
    }

    init { dev.zanderp.opencfmoto.IntercomVoice.prepare(context) }

    @Volatile private var recording = false
    private var mic: dev.zanderp.opencfmoto.HelmetMic? = null
    @Volatile private var sessionId = 0

    fun hasPermission(): Boolean =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Handle AA's MICROPHONE_REQUEST: open or close the mic, and answer it. */
    fun onRequest(open: Boolean, channel: Int) {
        if (open) start() else stop("AA closed the mic")
        // Answer either way, so AA isn't left waiting. If the open failed (no permission, mic busy)
        // say so rather than claiming success — otherwise AA sits listening to a stream we never send.
        val status = if (!open || recording) Common.MessageStatus.STATUS_SUCCESS_VALUE
                     else Common.MessageStatus.STATUS_INTERNAL_ERROR_VALUE
        transport.send(
            AapMessage(
                channel, Media.MsgType.MEDIA_MESSAGE_MICROPHONE_RESPONSE_VALUE,
                Media.MicrophoneResponse.newBuilder()
                    .setStatus(status).setSessionId(sessionId).build()
            )
        )
        log("[MIC] request open=$open → ${if (recording) "recording" else "closed"}")
    }

    fun setSessionId(id: Int) { sessionId = id }

    private fun start() {
        if (recording) return
        try {
            dev.zanderp.opencfmoto.AndroidAutoService.updateForegroundType()
        } catch (e: Exception) {
            log("[MIC] failed to update service foreground type: $e")
        }
        var sent = 0L
        val m = dev.zanderp.opencfmoto.HelmetMic(context) { pcm, n ->
            if (recording) {
                transport.send(micData(pcm, n))
                if (++sent == 1L || sent % 250L == 0L) log("[MIC] chunks sent=$sent")
            }
        }
        // Before start(): the first samples can arrive before it returns.
        recording = true
        if (m.start()) { mic = m; log("[MIC] recording started (${SAMPLE_RATE}Hz mono) → Android Auto") }
        else recording = false
    }

    /**
     * One media-data message: `[channel][flags][len][msgType=DATA][timestamp µs BE][PCM…]`.
     * Built by hand because [AapMessage]'s convenience constructor only takes a protobuf body.
     */
    private fun micData(samples: ShortArray, count: Int): AapMessage {
        val pcmBytes = count * 2
        val payload = 8 + pcmBytes
        val total = AapMessage.HEADER_SIZE + MsgType.SIZE + payload
        val data = ByteArray(total)
        data[0] = Channel.ID_MIC.toByte()
        data[1] = 0x0b                                   // media data (not a control message)
        Utils.intToBytes(MsgType.SIZE + payload, 2, data)
        data[4] = 0                                       // msgType hi — MEDIA_MESSAGE_DATA (0)
        data[5] = 0                                       // msgType lo
        val bb = ByteBuffer.wrap(data, AapMessage.HEADER_SIZE + MsgType.SIZE, payload)
            .order(ByteOrder.BIG_ENDIAN)
        bb.putLong(SystemClock.elapsedRealtimeNanos() / 1000)
        bb.order(ByteOrder.LITTLE_ENDIAN)                 // PCM16 is little-endian
        for (i in 0 until count) bb.putShort(samples[i])
        return AapMessage(
            Channel.ID_MIC, 0x0b, Media.MsgType.MEDIA_MESSAGE_DATA_VALUE,
            AapMessage.HEADER_SIZE + MsgType.SIZE, total, data,
        )
    }

    fun stop(reason: String) {
        if (!recording && mic == null) return
        recording = false
        val m = mic
        mic = null
        m?.stop(reason)
    }
}
