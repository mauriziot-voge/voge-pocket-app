# Plancia

Fino alla versione 3.1.1 si chiamava Voge Pocket.

L'app della community **Possessori Voge Sfida SR450X Italia**: garage, scadenze, meteo, parcheggio, guide, dashcam con Studio video e Android Auto sul TFT dello scooter.

- `pocket/`: le sezioni di Plancia (pagine in `src/main/assets/www`, codice in `it.vogepocket.app`)
- `app/`: Android Auto e dashcam sul TFT (pagine in `src/main/assets/tft`, codice in `dev.zanderp.opencfmoto`)
- `scripts/`: simulatori di TFT, Android Auto e dashcam per le prove senza scooter

La compilazione normale produce l'app di prova; con `-Pofficial=true` quella ufficiale.

La parte TFT è una versione modificata di [RidePasca](https://github.com/hawak/ridepasca), derivata da [RideScreen AA](https://github.com/mgb1982/ridescreen-aa) e [OpenCfMoto](https://github.com/zanderp/open-cfmoto). Vedi [NOTICE](NOTICE) per autori e modifiche. Licenza [AGPL-3.0](LICENSE) o successiva.

App indipendente, non approvata da Voge né da Google.
