#!/usr/bin/env bash
# «Il tuo quadro» and the greeting: every screen beside the map, the dashcam that takes its place and gives it back, the kilometres
# with a moving position, a dashcam that sends rubbish. Results in ./test-out
eval "$(sed '/^step "connect"/,$d' scripts/camera_test.sh)"          # the same tools, simulators and installation
adb shell pm revoke $PKG android.permission.ACCESS_BACKGROUND_LOCATION; sleep 2
# a road with bends and a hill, about 15 m a second
ride(){ exec python3 -u -c '
import math,subprocess,time
t0=time.time(); x=y=0.0; last=t0
while True:
    n=time.time(); s=15*(n-last); last=n; h=0.9*math.sin((n-t0)/9)+0.5*math.sin((n-t0)/47); x+=s*math.sin(h); y+=s*math.cos(h)
    subprocess.run(["adb","emu","geo","fix",str(16.8719+x/83800),str(41.1171+y/111195),str(round(60+50*math.sin((n-t0)/70),1)),"9","29"],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL); time.sleep(max(0,1-(time.time()-n)))
'; }
film(){ # $1 name, $2 where in the video to start, $3 one picture every
  tail -c +$2 "$OUT/tft.h264" > /tmp/f.h264; ffmpeg -loglevel quiet -y -i /tmp/f.h264 -vf "select='not(mod(n\,$3))',scale=512:-2,tile=4x5" -frames:v 1 -q:v 3 "$OUT/film-$1.jpg"; }
log_since(){ adb logcat -d | grep "OpenCfMoto" | grep "$1" | tail -${2:-6} | cut -c7-19,33-260 | tee -a "$OUT/steps.txt"; }
ride & RIDE=$!
step "connect: the greeting without a name"
icon; sleep 6; tap "Inizia"; sleep 3; tap "Android Auto sul TFT"; sleep 8
for i in 1 2 3 4 5; do adb shell input swipe 540 1900 540 500 200; done; sleep 1; tap "Torna alla schermata"; sleep 5
adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml > "$OUT/ui.xml"
grep -q "Interrompi\|Scollega" "$OUT/ui.xml" || tap "Collega al TFT"
for i in $(seq 1 40); do adb logcat -d | grep -q "\[CARD\] done" && break; sleep 2; done; sleep 2; film 0-saluto 1 5; sleep 20; app; tft 01-solo-mappa
step "the card of the ride, switched on at once"
seek "Prepara la cartolina"; sleep 3; tap "Non ora"; sleep 1; shot 01b-cartolina-accesa
step "the name, and the greeting again"
find "La partenza"; shot 02-partenza; seek "Il tuo nome sul TFT"; sleep 2; adb shell input text "Maurizio"; adb shell input keyevent 66; sleep 3; shot 02b-nome
find "Guardala adesso"; S0=$(stat -c %s "$OUT/tft.h264"); tap "Guardala adesso"; sleep 9; film 1-saluto-nome $((S0>40000?S0-40000:1)) 6
step "the three screens"
find "Il tuo quadro"; shot 03-scelta; tap "Essenziale"; sleep 9; tft 04-essenziale; shot 04b-scelta
tap "Viaggio"; sleep 10; tft 05-viaggio; sleep 25; tft 05b-viaggio-dopo; tap "Piega"; sleep 8; tft 06-piega
adb emu sensor set gyroscope 0:0.35:0 | tail -1; sleep 3; tft 06b-piega-sinistra; adb emu sensor set gyroscope 0:-0.25:0 | tail -1; sleep 3; tft 06c-piega-destra; adb emu sensor set gyroscope 0:0:0 | tail -1
seek "Race"; sleep 8; tft 06c2-race; find "Race"; shot 06c3-race-app; log_since "\[PANEL\]\|\[METER\]" 20
step "the service by kilometres, from the TFT page: 505 km to go"
seek "Avviso del tagliando in base ai km"; sleep 5; find "Imposta l"; shot 00a-deadline; tap "Imposta l'avviso"; sleep 3
tap "Km che segna adesso lo scooter"; sleep 1; adb shell input text 5495; adb shell input keyevent BACK; sleep 1; tap "Prossimo tagliando a km"; sleep 1; adb shell input text 6000; adb shell input keyevent BACK; sleep 1; shot 00b-tagliando
tap "Attiva"; sleep 4; tap "Non ora"; sleep 2; find "Tagliando in base ai km"; shot 00c-attivo; app; sleep 2; find "Il tuo quadro"
step "the next hours, and the four boxes"
seek "Cielo"; sleep 14; tft 06d-cielo; seek "Su misura"; sleep 5; tft 06e-misura; find "Scegli cosa vuoi"; shot 06f-caselle
tap "Altitudine"; sleep 3; shot 06g-scelta; tap "Pioggia"; sleep 4; tft 06h-misura-pioggia; log_since "\[SKY\]\|boxes" 6
step "the big turn: Android Auto starts again and gives directions"
seek "Svolta grande"; sleep 50; app; for i in $(seq 1 14); do tft 06i-svolta-$i; sleep 8; done; log_since "\[NAV\]\|big turn" 12
step "the dashcam takes its place, and gives it back"
seek "Essenziale"; sleep 3; seek "Attiva la dashcam"; sleep 3; tap "Non chiedermelo"; sleep 1; tap "Ho capito"; sleep 14; tft 07-dashcam; seek "Viaggio"; sleep 5; tft 07b-dashcam-viaggio; seek "Race"; sleep 5; tft 07c-dashcam-race; for i in 1 2 3 4 5 6; do tft 07d-dashcam-svolta-$i; sleep 7; done; seek "Solo mappa"; sleep 5; tft 07e-dashcam-senza-quadro; seek "Essenziale"; sleep 3; seek "Posteriore"; sleep 10; tft 08-dashcam-intera
seek "Mappa"; sleep 7; tft 09-quadro-di-nuovo; seek "Mappa e retro"; sleep 14; tft 10-dashcam-di-nuovo
step "pictures with pieces missing, 20 s"
kill -USR1 $DVR; sleep 20; tft 11-pezzi-mancanti; kill -USR1 $DVR; sleep 12; log_since "\[CAM\]" 5
step "data with nothing to see in them, 12 s: it must start again by itself"
kill -USR2 $DVR; sleep 12; tft 12-vuote; kill -USR2 $DVR; sleep 12; tft 12b-ripartita; log_since "stood still\|first keyframe\|stream lost" 8
seek "Spegni la dashcam"; sleep 6; tft 13-quadro
step "the card of the ride"
find "Manda la cartolina"; sleep 3; shot 13b-cartolina; tap "Manda la cartolina"; sleep 5; shot 13c-condividi; adb shell su 0 ls -la /data/data/$PKG/cache/share | tee -a "$OUT/steps.txt"; adb exec-out su 0 cat /data/data/$PKG/cache/share/Plancia_giro.png > "$OUT/cartolina.png"; adb shell input keyevent BACK; sleep 2; app; log_since "\[GIRO\]" 6
step "the kilometres, and back to zero"
find "Km parziali"; shot 14-km; tap "Azzera"; sleep 4; shot 14b-azzerati; tft 14-azzerati
step "the link drops and comes back: no second greeting, the screen is there again"
kill $TFT; sleep 15; python3 scripts/fake_voge_dash.py --headless --phone 127.0.0.1 --dump "$OUT/tft3.h264" > "$OUT/fake-tft3.txt" 2>&1 & TFT=$!
sleep 45; cp "$OUT/tft3.h264" /tmp/t3.h264 2>/dev/null; ffmpeg -loglevel quiet -y -i /tmp/t3.h264 -update 1 -q:v 2 "$OUT/tft-15-ricollegato.jpg"
step "only the map again"
app; seek "Solo mappa"; sleep 6; cp "$OUT/tft3.h264" /tmp/t3.h264; ffmpeg -loglevel quiet -y -i /tmp/t3.h264 -update 1 -q:v 2 "$OUT/tft-16-solo-mappa.jpg"
step "the scooter goes off: the card is ready"
kill $TFT; sleep 300; adb shell dumpsys notification --noredact | grep "cartolina" | head -4 | tee -a "$OUT/steps.txt"; log_since "\[GIRO\]\|\[METER\]" 6
adb shell dumpsys notification --noredact | grep "Tagliando\|Previsto a" | head -4 | tee -a "$OUT/steps.txt"; adb shell cmd statusbar expand-notifications; sleep 3; shot 17-avvisi; adb shell cmd statusbar collapse; sleep 2
app; tap "Torna a Plancia"; sleep 3; tap "Garage"; sleep 4; shot 18-garage; find "Aggiorna i km da sola"; shot 18b-garage-km; tap "Home"; sleep 3; shot 19-home; seek "Le tue scadenze"; sleep 4; shot 20-deadline
kill $RIDE $AA $TFT $DVR 2>/dev/null; sleep 2; kill $LC; pkill -f "nc -s 127.0.0.1" 2>/dev/null
grep -h "PANEL\]\|SKY\]\|GIRO\]\|NAV\]\|METER\]\|CARD\]\|SPLIT\]\|MAP\]\|CAM\]\|watchdog" "$OUT/logcat.txt" | grep "OpenCfMoto" | cut -c7-19,33-270 | tee -a "$OUT/steps.txt" | tail -5
grep -n "FATAL EXCEPTION\|E AndroidRuntime\|ANR in $PKG" "$OUT/logcat.txt" | head -20 | tee -a "$OUT/steps.txt"
gzip -f "$OUT/logcat.txt"; truncate -s 0 "$OUT/tft.h264" "$OUT/tft3.h264"
exit 0
