// NotiLed: luz de avisos para NotiBridge.
// Arduino Nano + HC-06 (o HC-05) + módulo LED RGB de cátodo común (con resistencias en la placa).
//
// Conexiones:
//   LED   R -> D9    G -> D10    B -> D11    GND -> GND
//   HC-06 VCC -> 5V  GND -> GND  TXD -> D2   (RXD, STATE y EN quedan sin conectar)
//
// LED integrado de la placa (L, pin 13), de un solo color: fijo sin avisos, parpadeo
// lento con cualquier aviso y rápido con llamadas (entrantes o perdidas) o SMS.
// Funciona igual aunque no se conecte el LED RGB.
//
// Solo escucha. NotiBridge manda una línea por mensaje:
//   LED|WO   tipos con avisos sin leer (vacío = ninguno); se repite cada 10 s
//   NEW|W    acaba de llegar un aviso de ese tipo
//   RING     está entrando una llamada
//   PING     sin efecto
//
// Verde fijo y suave: nada pendiente. Apagado: aún no hay noticias del teléfono.
// Botón RESET de la placa: da por vistos los avisos de ahora y vuelve al verde fijo.
// No borra nada en el teléfono; un aviso nuevo vuelve a encender su color.
//
// Al recibir corriente muestra rojo, verde y azul para comprobar los cables.
// Se carga por USB sin desconectar nada (el HC-06 no usa los pines 0 y 1).

#include <SoftwareSerial.h>

const byte PIN_BT_TXD = 2;
const byte PIN_SIN_USO = 3;   // SoftwareSerial pide un pin de salida; no se conecta
const byte PIN_R = 9, PIN_G = 10, PIN_B = 11;

// destellos: cuántos seguidos en su turno; encendidoMs: cuánto dura cada uno.
struct Color { char tipo; byte r, g, b, destellos; unsigned int encendidoMs; };
const Color COLORES[] = {
  {'C', 255, 0, 0, 3, 600},      // llamada perdida: rojo parpadeando
  {'W', 255, 0, 0, 1, 2500},     // WhatsApp: rojo fijo (si es lo único, no se apaga)
  {'S', 255, 110, 0, 1, 600},    // SMS: amarillo
  {'O', 0, 0, 255, 1, 600},      // Outlook: azul
  {'T', 170, 0, 255, 1, 600},    // Teams: morado
  {'X', 255, 160, 160, 1, 600},  // otras apps: blanco
};
const byte TIPOS = sizeof(COLORES) / sizeof(COLORES[0]);

const byte VERDE_REPOSO = 40;
const byte TODOS = (1 << TIPOS) - 1;

const unsigned long APAGADO_MS = 400;
const unsigned long LLAMADA_MS = 20000;              // parpadeo rápido tras RING
const unsigned long SIN_SENAL_MS = 2UL * 60 * 60 * 1000; // sin noticias del teléfono: se apaga

SoftwareSerial bt(PIN_BT_TXD, PIN_SIN_USO);

// Esta memoria sobrevive al botón RESET, pero no a un corte de corriente: así se distinguen.
const unsigned long MARCA = 0x4E4F5449;
unsigned long marca __attribute__((section(".noinit")));

// Un bit por cada entrada de COLORES.
byte pendientes = 0;   // lo que muestra la luz
byte vistos = 0;       // sin leer en el teléfono, pero limpiado con el botón
bool conNoticias = false;
byte actual = 0;       // color que se está mostrando
byte faltan = 0;       // destellos que le quedan en su turno
bool encendido = false;
unsigned long cambioMs = 0, senalMs = 0, llamadaMs = 0;
bool llamando = false;

char linea[24];
byte largo = 0;
bool demasiado = false;

void poner(byte r, byte g, byte b) {
  analogWrite(PIN_R, r);
  analogWrite(PIN_G, g);
  analogWrite(PIN_B, b);
}

void recibido() {
  senalMs = millis();
  conNoticias = true;
}

byte bitDe(char tipo) {
  for (byte i = 0; i < TIPOS; ++i) if (COLORES[i].tipo == tipo) return 1 << i;
  return 0;
}

void procesar(const char* t) {
  if (strcmp(t, "PING") == 0) {
    recibido();
  } else if (strcmp(t, "RING") == 0) {
    recibido();
    llamadaMs = millis();
    llamando = true;
  } else if (strncmp(t, "LED|", 4) == 0) {
    byte nuevos = 0;
    for (const char* p = t + 4; *p; ++p) {
      const byte bit = bitDe(*p);
      if (!bit) return;   // línea dañada: se espera a la siguiente
      nuevos |= bit;
    }
    recibido();
    vistos &= nuevos;     // lo ya leído en el teléfono deja de estar «visto»
    pendientes = nuevos & ~vistos;
  } else if (strncmp(t, "NEW|", 4) == 0 && t[4] && !t[5]) {
    const byte bit = bitDe(t[4]);
    if (!bit) return;
    recibido();
    vistos &= ~bit;
    pendientes |= bit;
  }
}

void leer() {
  while (bt.available()) {
    const char c = bt.read();
    if (c == '\r') continue;
    if (c == '\n') {
      linea[largo] = 0;
      if (!demasiado) procesar(linea);
      largo = 0;
      demasiado = false;
    } else if (largo < sizeof(linea) - 1) {
      linea[largo++] = c;
    } else {
      demasiado = true;
    }
  }
}

// LED integrado: encendido fijo sin avisos, para no confundirlo con el LED de corriente (PWR).
void mostrarIntegrado() {
  bool luz = true;
  if (llamando || (pendientes & (bitDe('C') | bitDe('S')))) luz = (millis() / 120) % 2;
  else if (pendientes) luz = (millis() / 500) % 2;
  digitalWrite(LED_BUILTIN, luz ? HIGH : LOW);
}

// Los tipos pendientes se turnan; WhatsApp solo se queda fijo.
void mostrar() {
  const unsigned long ahora = millis();
  if (llamando) {
    if (ahora - llamadaMs < LLAMADA_MS) {
      poner((ahora / 120) % 2 ? 255 : 0, 0, 0);
      return;
    }
    llamando = false;
    encendido = false;
    cambioMs = ahora;
  }
  if (conNoticias && ahora - senalMs > SIN_SENAL_MS) {
    conNoticias = false;
    pendientes = 0;
  }
  if (!pendientes) {
    encendido = false;
    poner(0, conNoticias ? VERDE_REPOSO : 0, 0);
    return;
  }
  if (pendientes == bitDe('W')) {
    poner(255, 0, 0);
    encendido = true;
    faltan = 0;
    cambioMs = ahora;
    return;
  }
  if (ahora - cambioMs < (encendido ? COLORES[actual].encendidoMs : APAGADO_MS)) return;
  cambioMs = ahora;
  encendido = !encendido;
  if (!encendido) {
    poner(0, 0, 0);
    return;
  }
  if (faltan && (pendientes & (1 << actual))) {
    --faltan;
  } else {
    do actual = (actual + 1) % TIPOS; while (!(pendientes & (1 << actual)));
    faltan = COLORES[actual].destellos - 1;
  }
  poner(COLORES[actual].r, COLORES[actual].g, COLORES[actual].b);
}

void setup() {
  pinMode(PIN_R, OUTPUT);
  pinMode(PIN_G, OUTPUT);
  pinMode(PIN_B, OUTPUT);
  pinMode(LED_BUILTIN, OUTPUT);
  if (marca == MARCA) {   // se pulsó RESET
    vistos = TODOS;
    conNoticias = true;   // verde desde ya, sin esperar al teléfono
  } else {
    marca = MARCA;
    poner(255, 0, 0); delay(500);
    poner(0, 255, 0); delay(500);
    poner(0, 0, 255); delay(500);
    poner(0, 0, 0);
  }
  bt.begin(9600);   // velocidad de fábrica del HC-06 y del HC-05
}

void loop() {
  leer();
  mostrar();
  mostrarIntegrado();
}
