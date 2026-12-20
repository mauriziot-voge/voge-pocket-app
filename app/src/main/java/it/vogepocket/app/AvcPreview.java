// SPDX-License-Identifier: AGPL-3.0-or-later
// Android decoder setup adapted from the DVR preview in RidePasca v0.6.3 / OpenCfMoto.
package it.vogepocket.app;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.view.Surface;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;

final class AvcPreview implements RtspStream.Video, AutoCloseable {
    private final Surface surface;
    private final Runnable onPicture;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    private MediaCodec codec;
    private boolean started;
    private boolean haveKeyframe;
    private boolean rendered;
    private byte[] sps;
    private byte[] pps;

    AvcPreview(Surface surface, Runnable onPicture) {
        this.surface = surface;
        this.onPicture = onPicture;
    }

    @Override public void onParameters(byte[] sps, byte[] pps) {
        this.sps = sps;
        this.pps = pps;
    }

    private void startDecoder() throws IOException {
        if (!surface.isValid()) throw new IOException("Anteprima chiusa.");
        MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1280, 720);
        format.setByteBuffer("csd-0", annexB(sps));
        format.setByteBuffer("csd-1", annexB(pps));
        if (Build.VERSION.SDK_INT >= 30) format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
        codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        codec.configure(format, surface, null, 0);
        codec.start();
        started = true;
    }

    @Override public void onAccessUnit(byte[] accessUnit, long timeUs) throws IOException {
        if (!started) {
            if (sps == null) sps = parameterSet(accessUnit, 7);
            if (pps == null) pps = parameterSet(accessUnit, 8);
            if (sps == null || pps == null) return;
            startDecoder();
        }
        if (!haveKeyframe) {
            haveKeyframe = findNal(accessUnit, 5, 0) >= 0;
            if (!haveKeyframe) return;
        } else {
            haveKeyframe = false;
        }
        drain();
        int index = codec.dequeueInputBuffer(30000);
        if (index >= 0) {
            ByteBuffer input = codec.getInputBuffer(index);
            if (input == null || accessUnit.length > input.capacity()) {
                codec.queueInputBuffer(index, 0, 0, timeUs, 0);
                throw new IOException("Formato video del DVR fuori misura.");
            }
            input.clear();
            input.put(accessUnit);
            codec.queueInputBuffer(index, 0, accessUnit.length, timeUs, 0);
        }
        drain();
    }

    private void drain() {
        while (true) {
            int index = codec.dequeueOutputBuffer(info, 0);
            if (index >= 0) {
                boolean picture = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0;
                codec.releaseOutputBuffer(index, picture);
                if (picture && !rendered) {
                    rendered = true;
                    onPicture.run();
                }
            } else if (index != MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) return;
        }
    }

    private static byte[] parameterSet(byte[] unit, int type) {
        int start = findNal(unit, type, 0);
        if (start < 0) return null;
        int end = findNal(unit, 0, start + 5);
        return Arrays.copyOfRange(unit, start + 4, end < 0 ? unit.length : end);
    }

    private static int findNal(byte[] unit, int type, int from) {
        for (int i = from; i + 4 < unit.length; i++) {
            if (unit[i] == 0 && unit[i + 1] == 0 && unit[i + 2] == 0 && unit[i + 3] == 1
                    && (type == 0 || (unit[i + 4] & 0x1f) == type)) return i;
        }
        return -1;
    }

    private static ByteBuffer annexB(byte[] nal) {
        ByteBuffer buffer = ByteBuffer.allocate(nal.length + 4).putInt(1).put(nal);
        buffer.rewind();
        return buffer;
    }

    @Override public void close() {
        if (codec == null) return;
        try {
            if (started) codec.stop();
        } catch (IllegalStateException ignored) { }
        finally {
            codec.release();
        }
    }
}
