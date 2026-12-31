# NotiBridge

An Android app that forwards the notifications you choose (WhatsApp, calls, text messages, Outlook, Teams and any other app) to your iPhone through your own Telegram bot. It can also show them on two Bluetooth devices: an ESP32 screen and an Arduino status light.

The app's interface is in English; the code, comments and tests are in Spanish.

## How it works

```
Android notifications → filters → Telegram Bot API → iPhone
                                → Bluetooth        → ESP32 screen
                                → Bluetooth        → Arduino light
```

- **One internet connection.** The app talks directly to `api.telegram.org` over HTTPS. There is no server of its own and no service in between.
- **Remote control.** The bot shows buttons to turn each alert type, group set and destination on or off. It only obeys the configured private chat.
- **Filters.** Each alert type can be forwarded with or without the message text. Outlook and Teams send only the sender or title by default. Groups can be blocked one by one or in sets; they still notify on the Android phone.
- **Noise removal.** Ongoing notifications, summaries, duplicates and your own messages are skipped.
- **Retries.** If there is no network, the alert waits and is retried for up to 12 hours.
- **Local settings.** The bot token and the rest of the settings stay on the phone, and Android backup is disabled.

## Setup

1. Install the app and grant notification access.
2. Create a bot with [@BotFather](https://t.me/BotFather) and paste its token into the app.
3. Send "hello" to the bot from the iPhone and tap **Detect chat**.
4. Tap **Send test alert**.

## Bluetooth devices (optional)

Both are off by default and use the same filters as Telegram.

**Mini OS screen (ESP32).** Shows WhatsApp messages and lights its LED for Teams and Outlook. By default only messages that mention you are shown, once you enter your name in the app.

**NotiLed light (Arduino Nano).** Shows one color per app with unread alerts. The sketch is in [`arduino/NotiLed/NotiLed.ino`](arduino/NotiLed/NotiLed.ino). It needs an Arduino Nano, an HC-06 (or HC-05) and a common-cathode RGB LED module with resistors on the board.

| Module | Wiring |
| --- | --- |
| LED | R to D9, G to D10, B to D11, GND to GND |
| HC-06 | VCC to 5V, GND to GND, TXD to D2; leave the rest unconnected |

| Light | Meaning |
| --- | --- |
| Steady green | Nothing pending |
| Steady red | WhatsApp |
| Blinking red | Missed call (fast: incoming call) |
| Blue, purple, yellow, white | Outlook, Teams, text messages, other apps |

The Nano's RESET button clears the light without marking anything as read on the phone.

## Build and test

Requires JDK 17 or later and the Android 35 SDK.

    ./gradlew testDebugUnitTest assembleDebug

To sign a `release` build, create `firma.properties` in the root folder. Git ignores it and the keystore; never commit either one.

    archivo=firma.jks
    alias=avisos
    clave=...

## Code

The app is in `app/src/main/java/app/puente/avisos/`:

| File | Purpose |
| --- | --- |
| `Escucha.kt` | Service that receives Android notifications |
| `Lector.kt` | Turns them into alerts; drops noise and duplicates |
| `Envio.kt`, `Reenvio.kt` | Telegram client; retry queue |
| `Mando.kt` | Telegram buttons |
| `Enlace.kt`, `MiniOs.kt`, `Luz.kt` | Bluetooth link, screen and light |
| `Remitente.kt` | WhatsApp names and mentions |
| `Ajustes.kt` | Settings, groups and group sets |
| `MainActivity.kt` | The app's single screen |
