# NotiBridge

App Android que reenvía notificaciones (WhatsApp, llamadas, SMS, Outlook, Teams y otras apps que elijas) a un iPhone, sin cuenta de desarrollador Apple. El iPhone las recibe por Telegram, ntfy, Pushover o SMS. También puede mandarlas a la pantalla Mini OS (ESP32 Freenove, proyecto `mini-os-esp32`).

## Qué hace

- Reenvía cada tipo de aviso por separado, con o sin el texto del mensaje. De fábrica, Outlook y Teams envían solo el remitente o título.
- Bloquea grupos concretos o conjuntos de grupos: siguen sonando en el Android, pero no se reenvían.
- Con Telegram, el bot muestra botones para encender o apagar cada tipo y cada conjunto. Solo obedece al chat configurado.
- Los destinos (iPhone, pantalla y luz) se eligen en la app o con los botones de Telegram, y comparten los mismos filtros.
- Habla con la pantalla por Bluetooth con el protocolo del firmware `ESP32_MiniOS2`, sin cambiarlo. Sustituye a la app «Mini OS 2.0»: la pantalla admite una sola conexión.
- Si no hay red, guarda el aviso y lo reintenta durante 12 horas.

## Luz con Arduino Nano

`arduino/NotiLed/NotiLed.ino` muestra un color por cada app con avisos sin leer. Lleva un Arduino Nano, un HC-06 (o HC-05) y un LED RGB de cátodo común con resistencias en la placa.

| Módulo | Conexiones |
| --- | --- |
| LED | R a D9, G a D10, B a D11, GND a GND |
| HC-06 | VCC a 5V, GND a GND, TXD a D2; lo demás sin conectar |

Colores: WhatsApp rojo fijo, llamada perdida rojo parpadeando, Outlook azul, Teams morado, SMS amarillo, otras apps blanco. Una llamada entrante parpadea en rojo rápido. Verde fijo: nada pendiente. El LED integrado del Nano (L) queda encendido sin avisos, parpadea con cualquier aviso y parpadea rápido con llamadas o SMS. El botón RESET del Nano limpia la luz sin tocar el teléfono; lo nuevo vuelve a mostrarse.

## Compilar

Hace falta JDK 17 o posterior y el SDK de Android 35.

    ./gradlew testDebugUnitTest assembleRelease

Para firmar la versión `release`, crea `firma.properties` en la raíz (Git lo ignora):

    archivo=firma.jks
    alias=avisos
    clave=...

Una actualización solo se instala encima de la anterior si lleva la misma firma. **No subas la clave ni `firma.properties` al repositorio.**

## Código

Todo está en `app/src/main/java/app/puente/avisos/`:

| Archivo | Función |
| --- | --- |
| `Escucha.kt` | Servicio que recibe las notificaciones de Android |
| `Lector.kt` | Las convierte en avisos y descarta ruido y repetidas |
| `Envio.kt`, `Reenvio.kt` | Envío por cada canal y reintentos |
| `Mando.kt` | Botones de Telegram |
| `Enlace.kt`, `MiniOs.kt`, `Luz.kt` | Enlace Bluetooth con la pantalla y la luz |
| `Remitente.kt` | Nombres y menciones de WhatsApp |
| `Ajustes.kt` | Configuración, grupos y conjuntos |
| `MainActivity.kt` | Pantalla |

El token del bot y los demás datos se guardan solo en el teléfono.
