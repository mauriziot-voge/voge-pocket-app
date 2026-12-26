#!/usr/bin/env bash
# «Collega da solo quando accendi lo scooter»: the app is closed, the phone locked with a PIN, the scooter knocks. Results in ./test-out
set -u
OUT=$PWD/test-out; mkdir -p "$OUT"
PKG=${PKG:-it.vogepocket.tft}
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

live(){ grep -c "RESULT streaming" "$OUT/fake-aa.txt"; }
video(){ stat -c %s "$OUT/tft.h264" 2>/dev/null || echo 0; }
scooter(){ echo "scooter on: $(adb shell su 0 am broadcast -n $PKG/dev.zanderp.opencfmoto.BtConnectTrigger -a it.vogepocket.TEST_SCOOTER_ON | tail -1)" | tee -a "$OUT/steps.txt"; }
phone(){ adb shell dumpsys window | grep -m3 -o "mDreamingLockscreen=[a-z]*\|isKeyguardShowing=[a-z]*\|mShowingDream=[a-z]*" | tr '\n' ' '; adb shell dumpsys power | grep -m1 -o "mWakefulness=[A-Za-z]*"; adb shell dumpsys activity activities | grep -m1 -o "topResumedActivity=.*"; }
wait_video(){ # up to $1 seconds until the TFT receives new video
  local v0=$(video) i; for i in $(seq 1 $1); do sleep 1; [ $(video) -gt $((v0+20000)) ] && { echo "OK $2: the TFT has video after $i s" | tee -a "$OUT/steps.txt"; return 0; }; done; echo "FAILED $2: no video on the TFT after $1 s" | tee -a "$OUT/steps.txt"; return 1; }
unlock(){ adb shell input keyevent WAKEUP; sleep 1; adb shell input keyevent 82; sleep 2; adb shell input text 1234; adb shell input keyevent ENTER; sleep 3; }

adb wait-for-device
adb shell settings put global hide_error_dialogs 1; adb shell settings put secure anr_show_background 0
adb logcat -c; adb logcat > "$OUT/logcat.txt" & LC=$!
step "simulators"
adb reverse tcp:5277 tcp:5277
python3 scripts/fake_android_auto.py > "$OUT/fake-aa.txt" 2>&1 & AA=$!
python3 scripts/fake_voge_dash.py --headless --phone 127.0.0.1 --dump "$OUT/tft.h264" > "$OUT/fake-tft.txt" 2>&1 & TFT=$!
sleep 20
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
step "turn the switch on"
icon; sleep 6; tap "Inizia"; sleep 3; tap "Android Auto sul TFT"; sleep 8
for i in 1 2 3 4 5; do adb shell input swipe 540 1900 540 500 200; done; sleep 1; tap "Torna alla schermata"; sleep 5; shot 01-spento
tap "Collega da solo quando"; sleep 4; shot 02-manca-permesso; adb shell appops set $PKG SYSTEM_ALERT_WINDOW allow; sleep 5; shot 03-acceso
step "A: app closed, phone locked with a PIN"
adb shell locksettings set-pin 1234 | tee -a "$OUT/steps.txt"
adb shell input keyevent HOME; sleep 3; adb shell am kill $PKG; sleep 2; echo "process: '$(adb shell pidof $PKG)'" | tee -a "$OUT/steps.txt"
adb shell input keyevent SLEEP; sleep 12; phone | tee -a "$OUT/steps.txt"
scooter; for i in 1 2 3; do sleep 4; shot 1$i-bloccato; done; phone | tee -a "$OUT/steps.txt"
wait_video 60 "A (locked, app closed)"; sleep 8; shot 15-bloccato-collegato; phone | tee -a "$OUT/steps.txt"
adb shell input tap 540 900; sleep 1; shot 16-dopo-un-tocco
adb shell input keyevent SLEEP; sleep 15; wait_video 20 "A2 (screen off, still running)"; tail -1 "$OUT/fake-tft.txt" | tee -a "$OUT/steps.txt"
step "B: the rider disconnects, the Bluetooth comes back at once: nothing must start"
unlock; shot 20-sbloccato; app; shot 21-app; tap "Scollega"; sleep 8; shot 22-scollegato; adb shell input keyevent HOME; sleep 2
scooter; wait_video 25 "B (must fail: just disconnected)"
step "C: later the scooter is switched on again, phone in use"
sleep 40; scooter; wait_video 60 "C (unlocked, from the home screen)"; sleep 5; shot 30-in-uso; phone | tee -a "$OUT/steps.txt"
step "D: app closed, phone locked and its screen can't light up (folded phone in the pocket)"
app; tap "Scollega"; sleep 8; adb shell input keyevent HOME; sleep 60; adb shell am kill $PKG; sleep 2; echo "process: '$(adb shell pidof $PKG)'" | tee -a "$OUT/steps.txt"
adb shell input keyevent SLEEP; sleep 12; phone | tee -a "$OUT/steps.txt"
echo "scooter on: $(adb shell su 0 am broadcast -n $PKG/dev.zanderp.opencfmoto.BtConnectTrigger -a it.vogepocket.TEST_SCOOTER_ON --ez folded true | tail -1)" | tee -a "$OUT/steps.txt"
wait_video 70 "D (folded)"; sleep 5; phone | tee -a "$OUT/steps.txt"; adb shell dumpsys activity services $PKG | grep -m3 "isForeground\|foregroundServiceType\|types=" | tee -a "$OUT/steps.txt"
sleep 20; wait_video 20 "D2 (still running)"; adb shell input keyevent WAKEUP; sleep 3; shot 45-chiuso-avviso; unlock; app; sleep 4; shot 46-aperto; adb shell dumpsys activity services $PKG | grep -m3 "isForeground\|types=" | tee -a "$OUT/steps.txt"
step "F: a long stop with the app still open: the TFT is off for four minutes, then the scooter is on again, phone locked"
adb shell input keyevent SLEEP; kill $TFT; sleep 240; grep -h "parked\|parking" "$OUT/logcat.txt" | tail -2 | cut -c7-19,33-200 | tee -a "$OUT/steps.txt"
echo "process: '$(adb shell pidof $PKG)'" | tee -a "$OUT/steps.txt"; phone | tee -a "$OUT/steps.txt"
scooter; sleep 2; python3 scripts/fake_voge_dash.py --headless --phone 127.0.0.1 --dump "$OUT/tft2.h264" > "$OUT/fake-tft2.txt" 2>&1 & TFT=$!
video(){ stat -c %s "$OUT/tft2.h264" 2>/dev/null || echo 0; }
wait_video 90 "F (after a long stop)"; sleep 5; phone | tee -a "$OUT/steps.txt"; sleep 15; wait_video 20 "F2 (still running)"; unlock; app; sleep 4; shot 47-dopo-la-sosta
step "E: without «Mostra sopra altre app», locked: a notification to tap"
app; tap "Scollega"; sleep 65; adb shell appops set $PKG SYSTEM_ALERT_WINDOW deny; adb shell input keyevent HOME; sleep 2; adb shell input keyevent SLEEP; sleep 5
scooter; sleep 8; adb shell input keyevent WAKEUP; sleep 2; shot 40-avviso
adb shell dumpsys notification --noredact | grep -A25 "pkg=$PKG" | grep -m4 "android.title\|android.text" | tee -a "$OUT/steps.txt"
kill $AA $TFT 2>/dev/null; sleep 2; kill $LC
grep -h "BT-TRIG\|AUTO\]\|BT trigger\|scooter on\|Background activity\|foreground serv\|startForeground\|location FGS" "$OUT/logcat.txt" | cut -c7-19,33-260 | tee -a "$OUT/steps.txt"
echo "longest pauses of the interface (frames, 60 = 1 s):" | tee -a "$OUT/steps.txt"; grep "Skipped .* frames" "$OUT/logcat.txt" | grep -E " ($(grep "I OpenCfMoto: \[UI\]" "$OUT/logcat.txt" | awk '{print $3}' | sort -u | paste -sd"|")) " | awk '{split($0,a,"Skipped "); split(a[2],b," "); if(b[1]>=60) print "  "$2, b[1]}' | tee -a "$OUT/steps.txt"
grep -n "FATAL EXCEPTION\|E AndroidRuntime\|ANR in $PKG" "$OUT/logcat.txt" | head -20 | tee -a "$OUT/steps.txt"
gzip -f "$OUT/logcat.txt"; truncate -s 0 "$OUT/tft.h264" "$OUT/tft2.h264"
exit 0
