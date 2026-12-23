#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
"""
fake_android_auto.py — a stand-in for Android Auto's head unit server (:5277), to test Voge Pocket TFT without Google's
app. It plays the phone's side of the protocol: version, TLS, service discovery, the video channel (a moving H.264 test
picture) and the microphone channel. When the app sends the Assistant key it opens the microphone, listens for a few
seconds and says how much sound arrived.

Use with an emulator:  adb reverse tcp:5277 tcp:5277 ; python3 scripts/fake_android_auto.py
Needs ffmpeg and openssl on the PC.
"""
import argparse
import array
import os
import socket
import ssl
import struct
import subprocess
import tempfile
import threading
import time

CH_CTRL, CH_VIDEO, CH_INPUT, CH_MIC = 0, 2, 3, 7
RES = {1: (800, 480), 2: (1280, 720), 3: (1920, 1080), 4: (2560, 1440), 5: (3840, 2160), 6: (720, 1280), 7: (1080, 1920)}


def log(*a):
    print(time.strftime("%H:%M:%S"), "[fake-aa]", *a, flush=True)


# ---------- tiny protobuf ----------
def vint(n):
    out = b""
    while True:
        b, n = n & 0x7F, n >> 7
        out += bytes([b | (0x80 if n else 0)])
        if not n:
            return out


def fint(num, val):
    return vint(num << 3) + vint(val)


def fbytes(num, val):
    return vint(num << 3 | 2) + vint(len(val)) + val


def parse(buf):
    out, i = {}, 0

    def rv():
        nonlocal i
        r = s = 0
        while True:
            b = buf[i]; i += 1
            r |= (b & 0x7F) << s; s += 7
            if not b & 0x80:
                return r
    while i < len(buf):
        k = rv(); num, wt = k >> 3, k & 7
        if wt == 0:
            v = rv()
        elif wt == 2:
            n = rv(); v = buf[i:i + n]; i += n
        elif wt == 1:
            v = buf[i:i + 8]; i += 8
        elif wt == 5:
            v = buf[i:i + 4]; i += 4
        else:
            break
        out.setdefault(num, []).append(v)
    return out


# ---------- test picture ----------
def make_video(w, h, seconds=8, fps=30):
    font = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
    text = f"drawtext=fontfile={font}:text='ANDROID AUTO PROVA %{{n}}':x=(w-tw)/2:y=h/2-24:fontsize=48:fontcolor=white:box=1:boxcolor=black@0.6:boxborderw=14" if os.path.exists(font) else "null"
    path = os.path.join(tempfile.mkdtemp(), "aa.h264")
    subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", f"testsrc2=s={w}x{h}:r={fps}:d={seconds}", "-vf", text,
                    "-c:v", "libx264", "-profile:v", "baseline", "-pix_fmt", "yuv420p", "-preset", "veryfast", "-tune", "zerolatency",
                    "-b:v", "1500k", "-g", "30", "-x264-params", "repeat-headers=1:aud=1:slices=1", "-f", "h264", path], check=True)
    data = open(path, "rb").read()
    aud = b"\x00\x00\x00\x01\x09"
    cuts, i = [], data.find(aud)
    while i >= 0:
        cuts.append(i); i = data.find(aud, i + 5)
    return [data[a:b] for a, b in zip(cuts, cuts[1:] + [len(data)])]


class Phone:
    def __init__(self, sock, ctx, args):
        self.s, self.args = sock, args
        self.rx, self.tx = ssl.MemoryBIO(), ssl.MemoryBIO()
        self.tls = ctx.wrap_bio(self.rx, self.tx, server_side=True)
        self.lock = threading.Lock()
        self.alive = True
        self.video = False
        self.acks = 0
        self.mic = {"open": False, "bytes": 0, "peak": 0}

    def recvn(self, n):
        b = b""
        while len(b) < n:
            c = self.s.recv(n - len(b))
            if not c:
                raise ConnectionError("closed by the app")
            b += c
        return b

    def raw(self):
        ch, fl, n = struct.unpack(">BBH", self.recvn(4))
        if fl & 3 == 1:
            self.recvn(4)
        return ch, fl, self.recvn(n)

    def send_raw(self, ch, fl, body, total=None):
        self.s.sendall(struct.pack(">BBH", ch, fl, len(body)) + (struct.pack(">I", total) if total is not None else b"") + body)

    def send(self, ch, typ, body=b""):
        msg = struct.pack(">H", typ) + body
        with self.lock:
            if len(msg) <= 16000:
                self.tls.write(msg); self.send_raw(ch, 0x0B if ch else (0x0B if typ >= 0x20 or typ != 7 else 0x0F), self.tx.read())
                return
            parts = [msg[i:i + 16000] for i in range(0, len(msg), 16000)]
            for i, p in enumerate(parts):
                self.tls.write(p); enc = self.tx.read()
                if i == 0:
                    self.send_raw(ch, 0x09, enc, len(msg))
                else:
                    self.send_raw(ch, 0x0A if i == len(parts) - 1 else 0x08, enc)

    def run(self):
        ch, fl, b = self.raw()
        log("version request", b.hex())
        self.send_raw(0, 3, struct.pack(">HHHH", 2, 1, 6, 0))
        while True:
            ch, fl, b = self.raw()
            typ = struct.unpack(">H", b[:2])[0]
            if typ == 4:
                break
            self.rx.write(b[2:])
            try:
                self.tls.do_handshake()
            except ssl.SSLWantReadError:
                pass
            out = self.tx.read()
            if out:
                self.send_raw(0, 3, struct.pack(">H", 3) + out)
        log("TLS ok:", self.tls.version(), "— auth complete")
        self.send(CH_CTRL, 5, fbytes(4, b"Telefono di prova") + fbytes(5, b"Prova"))
        while self.alive:
            ch, fl, b = self.raw()
            self.rx.write(b)
            try:
                msg = self.tls.read(65536)
            except ssl.SSLWantReadError:
                continue
            self.handle(ch, struct.unpack(">H", msg[:2])[0], msg[2:])

    def handle(self, ch, typ, body):
        if ch == CH_CTRL and typ == 6:
            sd = parse(body)
            res = 1
            for s in sd.get(1, []):
                p = parse(s)
                if p.get(1) == [CH_VIDEO] and 3 in p:
                    vc = parse(parse(p[3][0])[4][0]); res = vc.get(1, [1])[0]
                    log("video asked by the app: resolution", RES.get(res), "margins", vc.get(3), vc.get(4), "dpi", vc.get(5))
            strings = [v[0].decode(errors="replace") for k, v in sd.items() if isinstance(v[0], bytes) and k != 1 and len(v[0]) < 40]
            log("RESULT service discovery ok, head unit:", strings)
            self.size = RES.get(res, (800, 480))
            self.frames = make_video(*self.size)
            for c in (CH_VIDEO, CH_MIC):
                self.send(c, 7, fint(1, 0) + fint(2, c))
        elif typ == 8 and ch == CH_VIDEO:
            self.send(CH_VIDEO, 0x8000, fint(1, 3))
        elif typ == 8 and ch == CH_MIC:
            log("microphone channel open")
        elif ch == CH_VIDEO and typ == 0x8008:
            gain = parse(body).get(1, [0])[0] == 1
            log("video focus", "GAIN" if gain else "LOSS")
            if gain and not self.video:
                self.video = True
                self.send(CH_VIDEO, 0x8001, fint(1, 1) + fint(2, 0))
                threading.Thread(target=self.stream, daemon=True).start()
        elif ch == CH_VIDEO and typ == 0x8004:
            self.acks += 1
        elif ch == CH_CTRL and typ == 11:
            self.send(CH_CTRL, 12, body)
        elif ch == CH_INPUT and typ == 0x8001:
            rep = parse(body)
            for ke in rep.get(4, []):
                for k in parse(ke).get(1, []):
                    kk = parse(k); code, down = kk[1][0], kk.get(2, [0])[0]
                    if down:
                        log("RESULT key from the app:", code, "(Assistant)" if code == 84 else "")
                    if down and code == 84:
                        threading.Thread(target=self.listen, daemon=True).start()
        elif ch == CH_MIC and typ == 0x8006:
            log("microphone answer", parse(body))
        elif ch == CH_MIC and typ == 0:
            pcm = array.array("h", body[8:8 + (len(body) - 8) // 2 * 2])
            self.mic["bytes"] += len(pcm) * 2
            self.mic["peak"] = max(self.mic["peak"], max((abs(x) for x in pcm), default=0))

    def listen(self):
        if self.mic["open"]:
            return
        self.mic.update(open=True, bytes=0, peak=0)
        self.send(CH_MIC, 0x8001, fint(1, 7) + fint(2, 0))
        self.send(CH_MIC, 0x8005, fint(1, 1))
        time.sleep(4)
        self.send(CH_MIC, 0x8005, fint(1, 0))
        time.sleep(0.5)
        log(f"RESULT microphone: {self.mic['bytes']} bytes = {self.mic['bytes'] / 32000:.1f} s of voice at 16 kHz, peak {self.mic['peak']}")
        self.mic["open"] = False

    def stream(self):
        log(f"RESULT streaming {self.size[0]}x{self.size[1]} test video, {len(self.frames)} frames in loop")
        t, n = time.time(), 0
        try:
            while self.alive:
                f = self.frames[n % len(self.frames)]
                self.send(CH_VIDEO, 0, struct.pack(">Q", int(n * 1e6 / 30)) + f)
                n += 1
                if n % 300 == 0:
                    log(f"sent {n} frames, acknowledged {self.acks}")
                time.sleep(max(0, t + n / 30 - time.time()))
        except (OSError, ssl.SSLError) as e:
            log("video stopped:", e)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=5277)
    args = ap.parse_args()
    d = tempfile.mkdtemp()
    subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "30", "-subj", "/CN=Prova", "-keyout", f"{d}/k.pem", "-out", f"{d}/c.pem"],
                   check=True, stderr=subprocess.DEVNULL)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(f"{d}/c.pem", f"{d}/k.pem")
    ctx.maximum_version = ssl.TLSVersion.TLSv1_2
    srv = socket.create_server(("127.0.0.1", args.port))
    log("head unit server on", args.port)
    while True:
        s, _ = srv.accept()
        s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        log("the app connected")
        p = Phone(s, ctx, args)
        try:
            p.run()
        except Exception as e:
            log("session over:", type(e).__name__, e)
        p.alive = False
        s.close()


if __name__ == "__main__":
    main()
