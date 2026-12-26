#!/usr/bin/env bash
# Full rehearsal on an emulator: our app + fake Android Auto + fake TFT + fake dashcam. Results in ./test-out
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
want,f=sys.argv[1:3]; button=want.startswith('button:'); want=want.removeprefix('button:').lower(); s=open(f,encoding='utf-8',errors='replace').read(); best=None
for m in re.finditer(r'<node [^>]*>',s):
    n=m[0]; t=re.search(r' text="([^"]*)"',n); d=re.search(r'content-desc="([^"]*)"',n); b=re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',n)
    x=[(t[1] if t else '').lower().strip(),(d[1] if d else '').lower().strip()]
    if not b or button and 'class="android.widget.Button"' not in n: continue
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
adb shell settings put global window_animation_scale 0; adb shell settings put global transition_animation_scale 0
adb logcat -c; adb logcat > "$OUT/logcat.txt" & LC=$!
step "simulators"
adb reverse tcp:5277 tcp:5277
python3 scripts/fake_android_auto.py > "$OUT/fake-aa.txt" 2>&1 & AA=$!
python3 scripts/fake_voge_dash.py --headless --phone 127.0.0.1 --dump "$OUT/tft.h264" > "$OUT/fake-tft.txt" 2>&1 & TFT=$!
sudo sysctl -q net.ipv4.ip_unprivileged_port_start=0; python3 scripts/fake_voge_dvr.py --size 640x360 --fps 12 --mode paths > "$OUT/fake-dvr.txt" 2>&1 & DVR=$!
for i in $(seq 1 60); do grep -q "fake Voge DVR up" "$OUT/fake-dvr.txt" && break; sleep 3; done; sleep 15
step "install"
adb install -r stub-aa.apk 2>&1 | tail -1 | tee -a "$OUT/steps.txt"
if [ -f old.apk ]; then   # the riders' case: 3.1.1 with data in it, then the update on top
  adb install -r -g old.apk 2>&1 | tail -1 | tee -a "$OUT/steps.txt"; adb shell svc wifi enable; sleep 45
  icon; sleep 6; shot 90-vecchia-home
  tap "Garage"; sleep 4; adb shell input swipe 540 1700 540 1000 300; sleep 2; tap "Soprannome scooter"; sleep 2; adb shell input text "IlVerdone"; adb shell input keyevent BACK; sleep 2
  tap "Km attuali"; sleep 2; adb shell input text "8450"; adb shell input keyevent BACK; sleep 2; shot 91-vecchia-garage; adb shell input swipe 540 1700 540 900 300; sleep 2; tap "Salva sul telefono"; sleep 3; shot 92-vecchia-salvato
  adb emu geo fix 16.8719 41.1171; tap "Parcheggio"; sleep 4; tap "Salva posizione GPS"; sleep 12; shot 93-vecchia-parcheggio
  adb shell am force-stop $PKG; sleep 2; echo "before: $(adb shell dumpsys package $PKG | grep -m1 versionName)" | tee -a "$OUT/steps.txt"
fi
adb install -r -g app-test.apk 2>&1 | tail -1 | tee -a "$OUT/steps.txt"
echo "now: $(adb shell dumpsys package $PKG | grep -m1 versionName)" | tee -a "$OUT/steps.txt"
adb shell cmd bluetooth_manager enable >/dev/null 2>&1 || adb shell svc bluetooth enable
adb shell svc wifi enable; sleep 6
adb shell ip -4 addr show wlan0 | tee -a "$OUT/steps.txt"
adb shell dumpsys bluetooth_manager | grep -m3 -i "enabled\|state" | tee -a "$OUT/steps.txt"
for p in SYSTEM_ALERT_WINDOW; do adb shell appops set $PKG $p allow; done
adb shell dumpsys deviceidle whitelist +$PKG >/dev/null

IP=$(adb shell ip -4 addr show wlan0 | sed -n 's/.*inet \([0-9.]*\).*/\1/p' | head -1)
echo "phone ip $IP" | tee -a "$OUT/steps.txt"
for p in 10920 10921 10922; do
  adb shell "toybox nc -s 127.0.0.1 -p 2${p: -4} -L toybox nc $IP $p" >/dev/null 2>&1 &
  adb forward tcp:$p tcp:2${p: -4}
done

# Just after boot Play services update themselves and take down whoever is using them: let them finish.
sleep 60
step "first launch"
[ -n "${WVFLAGS:-}" ] && adb shell "echo '_ $WVFLAGS' > /data/local/tmp/webview-command-line; chmod 644 /data/local/tmp/webview-command-line"
icon; sleep 6; shot 00-benvenuto; tap "Inizia"; sleep 3; shot 00-pocket-home
timeout 20 adb shell echo alive | grep -q alive || { echo "THE EMULATOR DIED after opening the app" | tee -a "$OUT/steps.txt"; gzip -f "$OUT/logcat.txt"; exit 1; }
for p in Strumenti Garage Guide Parcheggio Home; do tap "$p"; sleep 4; shot "00-$p"; done
# the new-version check, on the real Drive of the community: its answer is at the end of the settings
tap "Impostazioni"; sleep 4; for i in $(seq 1 9); do adb shell input swipe 540 1900 540 400 150; done; sleep 2; shot 00-versione
adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml | grep -oE 'text="[^"]*(Versione 4|ultima versione|versione nuova|Scarica Plancia)[^"]*"' | tee -a "$OUT/steps.txt"; tap "Home"; sleep 3
adb emu geo fix 16.8719 41.1171 | tee -a "$OUT/steps.txt"
tap "Parcheggio"; sleep 3; for i in 1 2; do adb shell input swipe 540 1700 540 700 300; sleep 1; done; tap "Salva da solo quando"; sleep 2; shot 30-parcheggio-attivo; tap "Home"; sleep 3
tap "Android Auto sul TFT"; sleep 9; shot 01-prepara
adb shell input swipe 540 1900 540 500 300; sleep 1; shot 02-prepara-giu
for i in 1 2 3 4; do adb shell input swipe 540 1900 540 500 200; done; sleep 1; shot 03-prepara-fondo
tap "Torna alla schermata"; sleep 5; shot 04-home
step "connect"
app; sleep 3
grep -q "Interrompi\|Scollega" "$OUT/ui.xml" || tap "Collega al TFT" || tap "Inquadra il QR"
sleep 4; shot 10-collego
for i in $(seq 1 14); do sleep 3; grep -q "RESULT streaming" "$OUT/fake-aa.txt" && grep -qi "frame\|DATA_START" "$OUT/fake-tft.txt" && break; done
sleep 12; app; shot 11-collegato
step "voice"
# The intercom calls the Assistant; here its key is sent by the test, then Android Auto must get the microphone.
seek "Prova il microfono"; sleep 3; tap "Inizia la prova"; sleep 5; shot 12-voce; sleep 20; shot 12b-voce-finita; adb shell input keyevent BACK; sleep 3
adb shell input swipe 540 1800 540 300 300; sleep 1; adb shell input swipe 540 1800 540 900 300; sleep 1; shot 13-home-giu

step "camera"
shot 14-solo-android-auto; seek "Attiva la dashcam"; sleep 3; shot 14a-avviso; tap "Ho capito"; sleep 12; shot 14b-prima-vista
adb shell input swipe 540 1700 540 1100 300; sleep 1
seek "Anteriore"; sleep 10; shot 15-dashcam-ant
seek "Posteriore"; sleep 10; shot 16-dashcam-post
seek "Tutte e due"; sleep 20; shot 16b-tutte-e-due
app; adb shell input swipe 540 1800 540 300 300; sleep 1; adb shell input swipe 540 1800 540 900 300; sleep 1
seek "Mappa e retro"; sleep 10; shot 16c-mappa-e-retro
seek "Mappa e davanti"; sleep 3; tap "Mappa"; sleep 5; shot 17-ritorno
step "Plancia while the TFT is on"
seek "Mappa e davanti"; sleep 3; tap "Ho capito"; sleep 8; adb shell input swipe 540 500 540 1900 200; sleep 1; adb shell input swipe 540 500 540 1900 200; sleep 1
tap "Torna a Plancia"; sleep 5; shot 20-pocket-collegato; tail -1 "$OUT/fake-tft.txt" | tee -a "$OUT/steps.txt"
tap "Strumenti"; sleep 3; shot 21-strumenti; tap "Dashcam SR450X"; sleep 6; shot 22-dashcam
adb shell input swipe 540 1700 540 700 300; sleep 2; shot 22b-dashcam-giu
tap "Anteriore · Posteriore"; sleep 4; shot 23-chiede; tap "Lasciala sul TFT"; sleep 3
tap "Anteriore · Posteriore"; sleep 3; tap "Usala qui"; sleep 14; shot 24-diretta-telefono; adb shell input keyevent BACK; sleep 3
adb shell input keyevent BACK; sleep 2; adb shell input keyevent BACK; sleep 2; shot 25-indietro; adb shell input keyevent BACK; sleep 3; shot 26-uscito
tail -1 "$OUT/fake-tft.txt" | tee -a "$OUT/steps.txt"
icon; shot 27-rientro; app; shot 28-tft-di-nuovo; adb shell input keyevent BACK; sleep 3; shot 29-indietro-dal-tft; app
step "Salva la prova: the dashcam's last clips, while the TFT shows it"
adb shell input keyevent BACK; sleep 3; tap "Strumenti"; sleep 3; tap "Salva la prova"; sleep 4; shot 50-prova; tap "button:Salva la prova"; sleep 6; shot 51-prova-in-corso
for i in $(seq 1 45); do sleep 5; adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml > "$OUT/ui.xml"; grep -q "Prova salvata\|Ora e luogo salvati" "$OUT/ui.xml" && break; [ $((i%5)) = 0 ] && shot 52-prova-$i; done
grep -q "Prova salvata" "$OUT/ui.xml" && echo "OK the proof is saved after about $((i*5)) s" | tee -a "$OUT/steps.txt" || echo "FAILED the proof" | tee -a "$OUT/steps.txt"
shot 53-prova-salvata; adb shell input swipe 540 1700 540 600 300; sleep 1; shot 54-prova-giu; adb shell input swipe 540 1700 540 900 300; sleep 1
adb shell "ls -lR /sdcard/Download/Plancia/Prove" | tee -a "$OUT/steps.txt"; mkdir -p "$OUT/prove"; adb pull /sdcard/Download/Plancia/Prove "$OUT/prove" >/dev/null 2>&1
find "$OUT/prove" -name "*.MP4" -exec sha256sum {} \; | sed 's/  .*\//  /' | tee -a "$OUT/steps.txt"; find "$OUT/prove" -name "*.MP4" -delete
grep -h "PROVA\]" "$OUT/logcat.txt" | cut -c7-19,33-230 | tee -a "$OUT/steps.txt"; tail -1 "$OUT/fake-tft.txt" | tee -a "$OUT/steps.txt"
tap "button:Condividi"; sleep 3; shot 55-condividi; tap "Scheda e filmati"; sleep 5; shot 56-condividi-android; adb shell input keyevent BACK; sleep 2; tap "button:Scheda PDF"; sleep 6; shot 57-scheda-pdf; adb shell input keyevent BACK; sleep 2; app
step "screen off for 20 s"
adb shell input keyevent POWER; sleep 20; tail -2 "$OUT/fake-tft.txt" | tee -a "$OUT/steps.txt"; tail -1 "$OUT/fake-aa.txt" | tee -a "$OUT/steps.txt"; adb shell input keyevent WAKEUP; adb shell wm dismiss-keyguard; sleep 2
step "stop"
app; adb shell input swipe 540 500 540 1900 200; sleep 1; adb shell input swipe 540 500 540 1900 200; sleep 1
tap "Scollega"; sleep 6; shot 18-fermo
step "settings pages"
tap "Impostazioni"; sleep 5; shot 05-impostazioni
for s in "Comandi dal telefono" "Immagine sul TFT" "Collegamento" "Telecomandino e tasti" "Dashcam" "Scooter abbinato" "Filmati della dashcam"; do
  [ "$s" = "Filmati della dashcam" ] && { adb shell input swipe 540 1700 540 900 300; sleep 1; }
  tap "$s" && { sleep 5; shot "06-$(echo $s | tr ' ' '-')"; adb shell input keyevent BACK; sleep 4; }
done
step "second connection: Android Auto only, although the dashcam was on"
adb shell input swipe 540 700 540 1900 300; sleep 1
tap "Orologio del TFT"; sleep 3; tap "Ora continua"; sleep 1; shot 09-orologio; adb shell input keyevent BACK; sleep 3
adb shell input keyevent BACK; sleep 4; shot 07-indietro; app
tap "Collega al TFT"; sleep 45; app; shot 19-seconda-volta

step "key off: the spot saves itself"
kill $TFT; for i in $(seq 1 12); do adb emu geo fix 16.8$((720+i)) 41.1171 >/dev/null; sleep 5; done
adb shell input keyevent BACK; sleep 3; tap "Parcheggio"; sleep 4; shot 31-parcheggio-salvato; adb shell input keyevent HOME; sleep 2
grep -h "PARK\]" "$OUT/logcat.txt" | cut -c1-190 | tee -a "$OUT/steps.txt"
kill $AA 2>/dev/null; kill $DVR; sleep 2; kill $LC
step "activities"; adb shell dumpsys activity activities 2>/dev/null | grep -m6 "Hist \|ActivityRecord{" | tee -a "$OUT/steps.txt"
step "video received by the TFT"
ls -l "$OUT/tft.h264" | tee -a "$OUT/steps.txt"
ffprobe -v error -count_frames -show_entries stream=width,height,nb_read_frames -of csv "$OUT/tft.h264" 2>&1 | tail -1 | tee -a "$OUT/steps.txt"
grep -h "CAM-2" "$OUT/logcat.txt" | cut -c7-19,33-260 | tee -a "$OUT/steps.txt"
mkdir -p "$OUT/tft"; ffmpeg -loglevel error -y -r 17 -i "$OUT/tft.h264" -vf "fps=1/4" "$OUT/tft/f%03d.jpg"
grep -n "FATAL EXCEPTION\|E AndroidRuntime\|ANR in $PKG" "$OUT/logcat.txt" | head -20 | tee -a "$OUT/steps.txt"
grep "RESULT" "$OUT/fake-aa.txt" | tee -a "$OUT/steps.txt"
gzip -f "$OUT/logcat.txt"; truncate -s 0 "$OUT/tft.h264"
exit 0
