# NotiBridge

Android app (Kotlin, one module, Views with view binding) that forwards selected notifications to an iPhone through a Telegram bot, and optionally to an ESP32 screen and an Arduino light over Bluetooth. See `README.md` for features, wiring and the file map.

## Commands

    ./gradlew testDebugUnitTest                                              # all tests
    ./gradlew testDebugUnitTest --tests '*AvisosTest.telegramEligeDestinos'  # one test
    ./gradlew assembleDebug                                                  # debug APK

Tests run on the JVM with Robolectric and MockWebServer. They need no device, bot or network once dependencies are downloaded. `assembleRelease` produces an unsigned APK unless `firma.properties` exists.

## Data flow

`Escucha` (listener service) → `Lector` (parse, filter, deduplicate) → `Aviso` → `Reenvio` → `Envio` (Telegram), and → `MiniOs` / `Luz` through `Enlace` (Bluetooth). `Mando` long-polls Telegram for button presses and changes `Ajustes`.

## Rules

- **Telegram is the only internet connection.** All HTTP goes through `Envio`, straight to `api.telegram.org`. Do not add relays, analytics or other services without asking.
- **`Mando` must obey only the configured private chat.** Keep the `esMio` check on every update.
- **Never leak message content or credentials.** The history (`Ajustes.anotar`) stores only time, app and result. Network errors can contain the bot token in the URL, so show them through `Reenvio.motivo`.
- **When a type hides its content, the text must not leave `Lector`.** The mention flag is computed first and travels without the text.
- **Outlook and Teams hide content by default.** They carry work data.
- **Blocked groups are still marked as seen**, so unblocking one does not deliver its backlog.
- **Throw `IOException` for failures worth retrying and `ErrorDefinitivo` for the rest.** `Reenvio` relies on the difference.
- **Telegram buttons carry the desired state (`tipo:WHATSAPP:0`), not a toggle**, so a repeated press is harmless. Group set ids are never reused.

## Bluetooth protocols

- One ASCII line per message, ending in `\n`.
- The screen's lines (`WA|`, `MENC|`, `TEAM|`, `OUTL|`, `HORA|`, `NEW|`, `PING`) belong to the `ESP32_MiniOS2` firmware, which is in another repository. Do not change them here.
- The light's lines (`LED|`, `NEW|`, `RING`) are defined by `Luz.kt` and `arduino/NotiLed/NotiLed.ino`. Change both together. The Nano never replies, so the full state is repeated on every heartbeat.
- The Gradle build does not compile the sketch. Say so if you change it without testing on a board.

## Conventions

- Identifiers, comments, tests and commit messages are in Spanish. Text the user sees in the app or in Telegram is in English.
- Comments explain why, not what.
- Test names state the behavior (`siFallaLaRedReintentaYLlega`). Use invented names, chats and tokens such as `1:AB`; never real ones.
- For a release, raise `versionCode` and `versionName` in `app/build.gradle.kts`.
- Never commit `firma.properties`, `*.jks`, `local.properties` or APKs.
