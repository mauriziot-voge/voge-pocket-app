#!/usr/bin/env bash
# «Il tuo quadro» and the greeting: every screen beside the map, the dashcam that takes its place and gives it back, the kilometres
# with a moving position, a dashcam that sends rubbish. Results in ./test-out
eval "$(sed '/^step "connect"/,$d' scripts/camera_test.sh)"          # the same tools, simulators and installation
adb shell pm revoke $PKG android.permission.ACCESS_BACKGROUND_LOCATION; sleep 2
# a road with bends and a hill, about 15 m a second
ride(){ python3 -u -c '
import math,subprocess,time
t0=time.time(); x=y=0.0; last=t0
while True:
    n=time.time(); s=15*(n-last); last=n; h=0.9*math.sin((n-t0)/9)+0.5*math.sin((n-t0)/47); x+=s*math.sin(h); y+=s*math.cos(h)
    subprocess.run(["adb","emu","geo","fix",str(16.8719+x/83800),str(41.1171+y/111195),str(round(60+50*math.sin((n-t0)/70),1)),"9","29"],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL); time.sleep(max(0,1-(time.time()-n)))
'; }
film(){ # $1 name, $2 how many of the last pictures, $3 one every
  tail -c 6000000 "$OUT/tft.h264" > /tmp/f.h264; ffmpeg -loglevel quiet -y -i /tmp/f.h264 -vf "select='not(mod(n\,$3))',scale=512:-2,tile=4x5" -frames:v 1 -q:v 3 "$OUT/film-$1.jpg"; }
log_since(){ adb logcat -d | grep "OpenCfMoto" | grep "$1" | tail -${2:-6} | cut -c7-19,33-260 | tee -a "$OUT/steps.txt"; }
find(){ # scroll the page from its top until $1 is well on screen
  local i; for i in 1 2 3 4 5; do adb shell input swipe 540 500 540 2000 120; done; sleep 1
  for i in $(seq 1 24); do
    adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml > "$OUT/ui.xml"
    python3 - "$1" "$OUT/ui.xml" <<'P' && return
import re,sys
w=sys.argv[1].lower(); s=open(sys.argv[2],encoding='utf-8',errors='replace').read()
for m in re.finditer(r'<node [^>]*>',s):
    t=re.search(r' text="([^"]*)"',m[0]); b=re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',m[0])
    if t and b and t[1].lower().strip().startswith(w) and int(b[4])>int(b[2]) and 330<(int(b[2])+int(b[4]))//2<1900: sys.exit(0)
sys.exit(1)
P
    adb shell input swipe 540 1700 540 900 500; sleep 1
  done; echo "NOT ON THE PAGE '$1'" | tee -a "$OUT/steps.txt"; }
seek(){ find "$1"; tap "$1"; }
ride & RIDE=$!
step "connect: the greeting without a name"
icon; sleep 6; tap "Inizia"; sleep 3; tap "Android Auto sul TFT"; sleep 8
for i in 1 2 3 4 5; do adb shell input swipe 540 1900 540 500 200; done; sleep 1; tap "Torna alla schermata"; sleep 5
adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml > "$OUT/ui.xml"
grep -q "Interrompi\|Scollega" "$OUT/ui.xml" || tap "Collega al TFT"
for i in $(seq 1 40); do adb logcat -d | grep -q "\[CARD\] done" && break; sleep 2; done; sleep 2; film 0-saluto 200 5; sleep 20; app; tft 01-solo-mappa
step "the card of the ride, switched on at once"
seek "Prepara la cartolina"; sleep 3; tap "Non ora"; sleep 1; shot 01b-cartolina-accesa
step "the name, and the greeting again"
find "La partenza"; shot 02-partenza; seek "Il tuo nome sul TFT"; sleep 2; adb shell input text "Maurizio"; adb shell input keyevent 66; sleep 3; shot 02b-nome
seek "Guardala adesso"; sleep 9; film 1-saluto-nome 200 4
step "the three screens"
find "Il tuo quadro"; shot 03-scelta; tap "Essenziale"; sleep 9; tft 04-essenziale; shot 04b-scelta
tap "Viaggio"; sleep 10; tft 05-viaggio; sleep 25; tft 05b-viaggio-dopo; tap "Piega"; sleep 8; tft 06-piega
adb emu sensor set gyroscope 0:0.35:0 | tail -1; sleep 3; tft 06b-piega-sinistra; adb emu sensor set gyroscope 0:-0.25:0 | tail -1; sleep 3; tft 06c-piega-destra; adb emu sensor set gyroscope 0:0:0 | tail -1
log_since "\[PANEL\]\|\[METER\]" 20
step "the next hours, and the four boxes"
seek "Cielo"; sleep 14; tft 06d-cielo; seek "Su misura"; sleep 5; tft 06e-misura; find "Scegli cosa vuoi"; shot 06f-caselle
tap "In alto a destra"; sleep 2; shot 06g-scelta; tap "Pioggia"; sleep 4; tft 06h-misura-pioggia; log_since "\[SKY\]\|boxes" 6
step "the big turn: Android Auto starts again and gives directions"
seek "Svolta grande"; sleep 50; app; for i in $(seq 1 14); do tft 06i-svolta-$i; sleep 8; done; log_since "\[NAV\]\|big turn" 12
step "the dashcam takes its place, and gives it back"
seek "Essenziale"; sleep 3; seek "Attiva la dashcam"; sleep 3; tap "Ho capito"; sleep 14; tft 07-dashcam; seek "Posteriore"; sleep 10; tft 08-dashcam-intera
seek "Mappa"; sleep 7; tft 09-quadro-di-nuovo; seek "Mappa e retro"; sleep 10; tft 10-mappa-retro
step "pictures with pieces missing, 20 s"
kill -USR1 $DVR; sleep 20; tft 11-pezzi-mancanti; kill -USR1 $DVR; sleep 12; log_since "\[CAM\]" 5
step "data with nothing to see in them, 12 s: it must start again by itself"
kill -USR2 $DVR; sleep 12; tft 12-vuote; kill -USR2 $DVR; sleep 12; tft 12b-ripartita; log_since "stood still\|first keyframe\|stream lost" 8
seek "Spegni la dashcam"; sleep 6; tft 13-quadro
step "the card of the ride"
find "Manda la cartolina"; sleep 3; shot 13b-cartolina; tap "Manda la cartolina"; sleep 5; shot 13c-condividi; adb exec-out su 0 cat /data/data/$PKG/cache/share/Plancia_giro.png > "$OUT/cartolina.png" 2>/dev/null; adb shell input keyevent BACK; sleep 2; app; log_since "\[GIRO\]" 6
step "the kilometres, and back to zero"
find "Km parziali"; shot 14-km; tap "Azzera"; sleep 4; shot 14b-azzerati; tft 14-azzerati
step "the link drops and comes back: no second greeting, the screen is there again"
kill $TFT; sleep 15; python3 scripts/fake_voge_dash.py --headless --phone 127.0.0.1 --dump "$OUT/tft3.h264" > "$OUT/fake-tft3.txt" 2>&1 & TFT=$!
sleep 45; cp "$OUT/tft3.h264" /tmp/t3.h264 2>/dev/null; ffmpeg -loglevel quiet -y -i /tmp/t3.h264 -update 1 -q:v 2 "$OUT/tft-15-ricollegato.jpg"
step "only the map again"
app; seek "Solo mappa"; sleep 6; cp "$OUT/tft3.h264" /tmp/t3.h264; ffmpeg -loglevel quiet -y -i /tmp/t3.h264 -update 1 -q:v 2 "$OUT/tft-16-solo-mappa.jpg"
adb shell dumpsys notification --noredact | grep -A25 "pkg=$PKG" | grep "cartolina" | head -3 | tee -a "$OUT/steps.txt"
kill $RIDE $AA $TFT $DVR 2>/dev/null; sleep 2; kill $LC
grep -h "PANEL\]\|SKY\]\|GIRO\]\|NAV\]\|METER\]\|CARD\]\|SPLIT\]\|MAP\]\|CAM\]\|watchdog" "$OUT/logcat.txt" | grep "OpenCfMoto" | cut -c7-19,33-270 | tee -a "$OUT/steps.txt" | tail -5
grep -n "FATAL EXCEPTION\|E AndroidRuntime\|ANR in $PKG" "$OUT/logcat.txt" | head -20 | tee -a "$OUT/steps.txt"
gzip -f "$OUT/logcat.txt"; truncate -s 0 "$OUT/tft.h264" "$OUT/tft3.h264"
exit 0
