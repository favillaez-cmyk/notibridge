# NotiBridge

App Android que reenvía notificaciones (WhatsApp, llamadas, SMS, Outlook, Teams y otras apps que elijas) a un iPhone, sin cuenta de desarrollador Apple. El iPhone las recibe por Telegram, ntfy, Pushover o SMS. También puede mandarlas a la pantalla Mini OS (ESP32 Freenove, proyecto `mini-os-esp32`).

## Qué hace

- Reenvía cada tipo de aviso por separado, con o sin el texto del mensaje. De fábrica, Outlook y Teams envían solo el remitente o título.
- Bloquea grupos concretos o conjuntos de grupos: siguen sonando en el Android, pero no se reenvían.
- Con Telegram, el bot muestra botones para encender o apagar cada tipo y cada conjunto. Solo obedece al chat configurado.
- Los destinos (iPhone, pantalla o ambos) se eligen en la app o con los botones de Telegram, y comparten los mismos filtros.
- Habla con la pantalla por Bluetooth con el protocolo del firmware `ESP32_MiniOS2`, sin cambiarlo. Sustituye a la app «Mini OS 2.0»: la pantalla admite una sola conexión.
- Si no hay red, guarda el aviso y lo reintenta durante 12 horas.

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
| `MiniOs.kt`, `Remitente.kt` | Enlace Bluetooth con la pantalla, nombres y menciones |
| `Ajustes.kt` | Configuración, grupos y conjuntos |
| `MainActivity.kt` | Pantalla |

El token del bot y los demás datos se guardan solo en el teléfono.
