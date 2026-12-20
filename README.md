# Voge Pocket

App Android della community **Possessori Voge Sfida SR450X Italia**.

- `app/src/main/assets/www` — l'interfaccia dell'app (HTML, CSS, JavaScript), funziona anche senza Internet.
- `app/src/main/java/it/vogepocket/app` — la parte Android: finestra, file, notifiche del timer, dashcam (Wi-Fi, diretta, download).
- `studio-src` — sorgente dello Studio video (si compila con `npm install && node build.mjs`, il risultato va in `assets/www/studio`).

## Compilazione

Ogni modifica sul ramo `main` avvia la compilazione su GitHub Actions. L'APK non firmato e il registro
della compilazione vengono pubblicati sul ramo `build-output`. L'APK va poi firmato con la chiave della community
(che **non** si trova in questo repository).

In locale: `./gradlew assembleRelease` (serve Android SDK 36 e JDK 17).

## Licenza

GNU Affero General Public License v3 o successiva. Vedi `LICENSE` e `NOTICE`.
Voge e SR450X sono marchi dei rispettivi titolari; questo progetto non è affiliato a Voge.
