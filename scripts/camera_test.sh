#!/usr/bin/env bash
# The dashcam beside the map: the notice, the layout, a dashcam that stops or goes away and comes back, the size of Android Auto. Results in ./test-out
set -u
OUT=$PWD/test-out; mkdir -p "$OUT"
PKG=${PKG:-it.vogepocket.tft}
AA_ARGS=${AA_ARGS:-}
step(){ echo "=== $(date +%T) $*" | tee -a "$OUT/steps.txt"; }
shot(){ adb exec-out screencap -p > "$OUT/$1.png"; }
tap(){ # tap the web/native element whose text or description is (or contains) $1; waits for it up to ~25 s
  local p="" i
  for i in 1 2 3 4 5 6 7; do
    adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml > "$OUT/ui.xml"
    p=$(python3 - "$1" "$OUT/ui.xml" <<'P'
import re,sys
want,f=sys.argv[1:3]; want=want.lower(); s=open(f,encoding='utf-8',errors='replace').read(); best=None
for m in re.finditer(r'<node [^>]*>',s):
    n=m[0]; t=re.search(r' text="([^"]*)"',n); d=re.search(r'content-desc="([^"]*)"',n); b=re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',n)
    x=[(t[1] if t else '').lower().strip(),(d[1] if d else '').lower().strip()]
    if not b: continue
    a=list(map(int,b.groups())); ar=(a[2]-a[0])*(a[3]-a[1])
    if ar<=0: continue
    rank=0 if want in x else 1 if any(v.startswith(want) for v in x) else 2 if any(want in v for v in x) else 9
    if rank<9 and (best is None or (rank,ar)<best[0]): best=((rank,ar),(a[0]+a[2])//2,(a[1]+a[3])//2)
print(f'{best[1]} {best[2]}' if best else '')
P
)
    [ -n "$p" ] && break
    grep -q "isn.t responding" "$OUT/ui.xml" && { adb shell input tap 540 1333; echo "(closed a system dialog)" | tee -a "$OUT/steps.txt"; }
    sleep 2
  done
  if [ -n "$p" ]; then adb shell input tap $p; echo "tapped '$1' at $p" | tee -a "$OUT/steps.txt"; else echo "NOT FOUND '$1'" | tee -a "$OUT/steps.txt"; return 1; fi; }
icon(){ adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 4; }   # the app's icon, as the rider does
app(){ # the TFT section, from wherever the app is
  icon; adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1
  adb shell cat /sdcard/u.xml | grep -q "Torna a Plancia" || { tap "Home"; sleep 2; tap "Android Auto sul TFT"; sleep 4; }; }

seek(){ # scroll the page from its top until $1 is well on screen, then tap it
  local i; adb shell input swipe 540 500 540 1900 150; adb shell input swipe 540 500 540 1900 150; adb shell input swipe 540 500 540 1900 150; sleep 1
  for i in 1 2 3 4 5 6 7 8; do
    adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml > "$OUT/ui.xml"
    python3 - "$1" "$OUT/ui.xml" <<'P' && break
import re,sys
w=sys.argv[1].lower(); s=open(sys.argv[2],encoding='utf-8',errors='replace').read()
for m in re.finditer(r'<node [^>]*>',s):
    t=re.search(r' text="([^"]*)"',m[0]); b=re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',m[0])
    if t and b and t[1].lower().strip().startswith(w) and int(b[4])>int(b[2]) and 300<(int(b[2])+int(b[4]))//2<2050: sys.exit(0)
sys.exit(1)
P
    adb shell input swipe 540 1500 540 1000 400; sleep 1
  done; tap "$1"; }

adb wait-for-device
adb shell settings put global hide_error_dialogs 1; adb shell settings put secure anr_show_background 0
adb logcat -c; adb logcat > "$OUT/logcat.txt" & LC=$!
step "simulators"
adb reverse tcp:5277 tcp:5277
python3 scripts/fake_android_auto.py $AA_ARGS > "$OUT/fake-aa.txt" 2>&1 & AA=$!
python3 scripts/fake_voge_dash.py --headless --phone 127.0.0.1 --dump "$OUT/tft.h264" > "$OUT/fake-tft.txt" 2>&1 & TFT=$!
sudo sysctl -q net.ipv4.ip_unprivileged_port_start=0; python3 scripts/fake_voge_dvr.py --size 640x360 --fps 12 --mode paths > "$OUT/fake-dvr.txt" 2>&1 & DVR=$!
sleep 25
step "install"
adb install -r stub-aa.apk 2>&1 | tail -1 | tee -a "$OUT/steps.txt"; adb install -r -g app-test.apk 2>&1 | tail -1 | tee -a "$OUT/steps.txt"
adb shell svc wifi enable; adb shell cmd bluetooth_manager enable >/dev/null 2>&1; sleep 6
adb shell dumpsys deviceidle whitelist +$PKG >/dev/null
IP=$(adb shell ip -4 addr show wlan0 | sed -n 's/.*inet \([0-9.]*\).*/\1/p' | head -1); echo "phone ip $IP" | tee -a "$OUT/steps.txt"
for p in 10920 10921 10922; do
  adb shell "toybox nc -s 127.0.0.1 -p 2${p: -4} -L toybox nc $IP $p" >/dev/null 2>&1 &
  adb forward tcp:$p tcp:2${p: -4}
done
sleep 60
tft(){ # what the TFT shows now: the last picture of the video it has received
  tail -c 1500000 "$OUT/tft.h264" > /tmp/t.h264; ffmpeg -loglevel quiet -y -i /tmp/t.h264 -update 1 -q:v 2 "$OUT/tft-$1.jpg"; echo "tft-$1 $(stat -c %s "$OUT/tft-$1.jpg" 2>/dev/null) bytes · video $(stat -c %s "$OUT/tft.h264")" | tee -a "$OUT/steps.txt"; }
dashcam(){ adb shell su 0 am broadcast -n $PKG/dev.zanderp.opencfmoto.BtConnectTrigger -a it.vogepocket.TEST_SCOOTER_ON --ei dashcam $1 >/dev/null; }
step "connect"
icon; sleep 6; tap "Inizia"; sleep 3; tap "Android Auto sul TFT"; sleep 8
for i in 1 2 3 4 5; do adb shell input swipe 540 1900 540 500 200; done; sleep 1; tap "Torna alla schermata"; sleep 5
adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml > "$OUT/ui.xml"
grep -q "Interrompi\|Scollega" "$OUT/ui.xml" || tap "Collega al TFT"
sleep 50; app; shot 01-collegato; tft 01-mappa
step "the notice: Annulla, then yes"
seek "Attiva la dashcam"; sleep 3; shot 02-avviso; tap "Annulla"; sleep 2; seek "Attiva la dashcam"; sleep 3; tap "Ho capito"; sleep 14; shot 03-attiva; tft 03-mappa-davanti
seek "Mappa e retro"; sleep 10; tft 04-mappa-retro
step "the dashcam stops sending, its Wi-Fi still there (12 s)"
kill -STOP $DVR; sleep 2; tft 05a-dopo-2s; sleep 4; tft 05b-dopo-6s; sleep 6; kill -CONT $DVR; sleep 14; tft 05c-tornata
step "its Wi-Fi goes away for 50 s"
kill -STOP $DVR; dashcam 1; sleep 12; tft 06a-la-cerco; shot 06-la-cerco; sleep 38; tft 06b-solo-mappa; kill -CONT $DVR; dashcam 2; sleep 14; tft 06c-tornata; dashcam 0
step "full view: the same, back to the map and not to a black screen"
seek "Posteriore"; sleep 10; tft 07a-intera; kill -STOP $DVR; dashcam 1; sleep 12; tft 07b-la-cerco; kill -CONT $DVR; dashcam 2; sleep 14; tft 07c-tornata; dashcam 0
step "off, and on again with «non chiedermelo»"
tap "Mappa"; sleep 6; tft 08-mappa; seek "Mappa e davanti"; sleep 3; tap "Non chiedermelo"; sleep 1; shot 08-non-chiedermelo; tap "Ho capito"; sleep 10; tft 08b-davanti
tap "Mappa"; sleep 4; seek "Mappa e retro"; sleep 8; shot 09-senza-avviso; tft 09-senza-avviso; seek "Spegni la dashcam"; sleep 5; tft 10-spenta
step "bigger Android Auto"
seek "Grande"; sleep 45; app; tft 11-grande; seek "Grande"; shot 11-grande
kill $AA $TFT $DVR 2>/dev/null; sleep 2; kill $LC
grep -h "CAM\]\|SPLIT\]\|SIZE\]\|→ bike profile\|watchdog" "$OUT/logcat.txt" | grep "OpenCfMoto" | cut -c7-19,33-270 | tee -a "$OUT/steps.txt"
grep -n "FATAL EXCEPTION\|E AndroidRuntime\|ANR in $PKG" "$OUT/logcat.txt" | head -20 | tee -a "$OUT/steps.txt"
grep "RESULT\|video asked" "$OUT/fake-aa.txt" | tee -a "$OUT/steps.txt"
gzip -f "$OUT/logcat.txt"; truncate -s 0 "$OUT/tft.h264"
exit 0
