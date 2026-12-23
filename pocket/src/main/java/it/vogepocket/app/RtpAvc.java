// SPDX-License-Identifier: AGPL-3.0-or-later
// Adapted from the H.264 depacketizer in RidePasca v0.6.3 / OpenCfMoto.
package it.vogepocket.app;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

/** Reassembles the camera's RTP packets into Annex B H.264 access units. */
final class RtpAvc {
    private static final byte[] START_CODE = {0, 0, 0, 1};
    private static final int MAX_ACCESS_UNIT = 4 * 1024 * 1024;

    interface Receiver {
        void onAccessUnit(byte[] accessUnit, long timeUs) throws IOException;
    }

    private final Receiver receiver;
    private final ByteArrayOutputStream unit = new ByteArrayOutputStream(128 * 1024);
    private final ByteArrayOutputStream fragments = new ByteArrayOutputStream(64 * 1024);
    private long timestamp = -1;
    private long firstTimestamp = -1;
    private int lastSequence = -1;
    private boolean fragmentOpen;
    private boolean damaged;

    RtpAvc(Receiver receiver) {
        this.receiver = receiver;
    }

    void packet(byte[] packet, int length) throws IOException {
        if (length < 12 || (packet[0] & 0xc0) != 0x80) return;
        int offset = 12 + (packet[0] & 0x0f) * 4;
        int end = length;
        if ((packet[0] & 0x10) != 0) {
            if (offset + 4 > end) return;
            offset += 4 + shortAt(packet, offset + 2) * 4;
        }
        if ((packet[0] & 0x20) != 0) end -= packet[length - 1] & 0xff;
        if (offset >= end) return;

        int sequence = shortAt(packet, 2);
        long time = ((long) shortAt(packet, 4) << 16) | shortAt(packet, 6);
        if (timestamp != -1 && time != timestamp) flush();
        if (lastSequence != -1 && sequence != ((lastSequence + 1) & 0xffff)) {
            fragmentOpen = false;
            fragments.reset();
            if (time == timestamp) damaged = true;
        }
        lastSequence = sequence;
        timestamp = time;

        int type = packet[offset] & 0x1f;
        if (type >= 1 && type <= 23) addNal(packet, offset, end - offset);
        else if (type == 24) aggregate(packet, offset + 1, end);
        else if (type == 28) fragment(packet, offset, end);
        if ((packet[1] & 0x80) != 0) flush();
    }

    private void aggregate(byte[] packet, int offset, int end) {
        while (offset + 2 <= end) {
            int size = shortAt(packet, offset);
            offset += 2;
            if (size <= 0 || offset + size > end) {
                damaged = true;
                return;
            }
            addNal(packet, offset, size);
            offset += size;
        }
        if (offset != end) damaged = true;
    }

    private void fragment(byte[] packet, int offset, int end) {
        if (offset + 2 >= end) {
            damaged = true;
            return;
        }
        int header = packet[offset + 1];
        if ((header & 0x80) != 0) {
            fragments.reset();
            fragments.write((packet[offset] & 0xe0) | (header & 0x1f));
            fragmentOpen = true;
        }
        if (!fragmentOpen || fragments.size() + end - offset - 2 > MAX_ACCESS_UNIT) {
            damaged = true;
            return;
        }
        fragments.write(packet, offset + 2, end - offset - 2);
        if ((header & 0x40) != 0) {
            byte[] nal = fragments.toByteArray();
            addNal(nal, 0, nal.length);
            fragments.reset();
            fragmentOpen = false;
        }
    }

    private void addNal(byte[] packet, int offset, int size) {
        if (unit.size() + START_CODE.length + size > MAX_ACCESS_UNIT) {
            damaged = true;
            return;
        }
        unit.write(START_CODE, 0, START_CODE.length);
        unit.write(packet, offset, size);
    }

    private void flush() throws IOException {
        if (!damaged && !fragmentOpen && unit.size() > 0) {
            if (firstTimestamp == -1) firstTimestamp = timestamp;
            long timeUs = ((timestamp - firstTimestamp) & 0xffffffffL) * 1000 / 90;
            receiver.onAccessUnit(unit.toByteArray(), timeUs);
        }
        unit.reset();
        fragments.reset();
        fragmentOpen = false;
        damaged = false;
    }

    private static int shortAt(byte[] data, int index) {
        return ((data[index] & 0xff) << 8) | (data[index + 1] & 0xff);
    }
}
