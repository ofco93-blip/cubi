// Cubi v2 — Waveshare ESP32-S3-Touch-AMOLED-1.8 (V1 y V2)
// Caras con el motor de Isa (ojos cápsula, manitos y accesorios de cada ritmo), canta con la música (lipsync por el micrófono),
// sonidos, energía y batería (AXP2101), reacciones al movimiento, app Android por Bluetooth y actualización por Bluetooth.
#include <Arduino_GFX_Library.h>
#include <Wire.h>
#include <Update.h>
#include <Preferences.h>
#include <ESP_I2S.h>
#include <arduinoFFT.h>
#include "tempo.h"
#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLE2902.h>
#define XPOWERS_CHIP_AXP2101
#include <XPowersLib.h>
#include "es8311.h"
#include "TouchDrvCSTXXX.hpp"   // el táctil de la 1.75 redonda (CST9217), de SensorLib
#include <freertos/stream_buffer.h>
#include "esp_wn_iface.h"   // la palabra de despertar (WakeNet de Espressif)
#include "esp_wn_models.h"
#include "model_path.h"
#include "despertar_modelo.h"
#include "config.h"
#include "caras.h"
#if IPHONE
#include "iphone.h"
#endif

#include "version.h"  // VERSION_FW: el número de compilación de GitHub (0 = compilado a mano)
#define VERSION "2.0." VERSION_FW_TXT

// ---------- Tipos (antes de cualquier función por los prototipos de Arduino) ----------
struct C3 { float r, g, b; };
enum Emo { NEUTRAL, FELIZ, ENOJADO, TRISTE, SORPRESA, ENAMORADO, SUENO, MIEDO, MAREADO, N_EMO };
enum { CANTA = N_EMO, SIENTE, REPOSO, N_CARAS };  // caras de la música y del reposo (no se piden desde la app)
enum { NINGUNA, MIRAR, GUINO, BOSTEZO, SALTITO, CABECEO, N_ANIM };  // animaciones al azar en reposo
enum { NO_ASIS, ESCUCHA, HABLA };  // asistente del celular (Gemini): escuchando a uno o respondiendo
enum Modo { NORMAL, WHATSAPP, RING, ENLLAMADA };
enum Estilo { NADA, VOZ, BALADA, TROPICAL, REGGAETON, ELECTRO, ROCK, N_EST };
struct V { float x, y, z; };
struct Nota { uint16_t f0, f1, ms; uint8_t onda, vol; };  // onda: 0 seno 1 cuadrada 2 ruido 3 triangular 4 timbre 5 vibrato
// Medidas de la cara en píxeles para una pantalla de 368 de alto (U escala a otras pantallas).
struct Cara {
  float ew, eh, er;            // ojo: ancho, alto, radio de las esquinas
  float lid, ang;              // párpado de arriba: cuánto baja (0..1) e inclinación (+ enojo, - tristeza)
  float arco;                  // párpado de abajo en arco: ojos felices ^ ^ (0..1)
  float ceja, cejaAng, cejaY;  // cejas: cuánto se ven (0..1), inclinación (+ enojo, - preocupación), altura extra
  float boca;                  // boca quieta: 1 sonrisa, -1 triste, 2 "o", 0 sin boca
  float dy;                    // altura de los ojos
  C3 c1, c2;                   // color del ojo de arriba hacia abajo
};
const int N_FLOAT = 11;  // floats al inicio de Cara (se animan en bloque)
struct Params {  // argumentos de una orden de la app
  String k[8], v[8]; int n = 0;
  void add(const String &a, const String &b) { if (n < 8) { k[n] = a; v[n++] = b; } }
  bool has(const char *x) const { for (int i = 0; i < n; i++) if (k[i] == x) return true; return false; }
  String get(const char *x) const { for (int i = 0; i < n; i++) if (k[i] == x) return v[i]; return ""; }
};

// ---------- Pines ----------
static const int P_SDA = 15, P_SCL = 14;
static const int P_CS = 12, P_SCK = 11, P_D0 = 4, P_D1 = 5, P_D2 = 6, P_D3 = 7;
static const int P_PA = 46, I2S_MCK = 16, I2S_BCK = 9, I2S_DI = 10, I2S_WS = 45, I2S_DO = 8;
static const int W = 448, H = 368;
static const float U = H / 368.f;
static const uint8_t TCA9554 = 0x20;
// Gigi corre en dos placas de Waveshare y al prender mira cuál es: solo la 1.75 redonda tiene el ES7210 (0x40) y el
// CST9217 (0x5A). Ojo: la redonda también responde en 0x20, así que el expansor no sirve para distinguirlas.
// En la redonda (466 x 466) cambian el reloj de la pantalla (GPIO38), su reset (GPIO39), el táctil, el MCLK del sonido
// (GPIO42) y los micrófonos. Se dibuja en el círculo entero (dib::redonda): la cara al centro y los efectos hasta la orilla.
bool placa175 = false;
int panX = 0, panY = 0;                      // dónde cae la memoria dentro del panel (0: la llena entera)
TouchDrvCST92xx tactil175;

Arduino_DataBus *bus;
Arduino_OLED *panel;
Arduino_Canvas *cv;
uint8_t tpAddr = 0, imuAddr = 0;
Preferences prefs;
XPowersPMU pmu;
bool pmuOk = false;
volatile bool pmuLeido = false, pmuUsb = false, pmuPila = false, pmuCarga = false; volatile int pmuPct = -1; volatile uint16_t pmuMv = 0;   // lo último que leyó la tarea del I2C
uint8_t pwrOn = 0, pwrOff = 0;  // por qué prendió / se apagó la última vez (diagnóstico)
I2SClass i2s;
es8311_handle_t es = nullptr;

uint8_t rotacion = ROTACION_INICIAL, volumen = VOLUMEN_INICIAL, micGan = GANANCIA_MIC, ganVoz = GANANCIA_DESPERTAR;
bool sonidoOn = true, musicaOn = true;
uint8_t tamCara = 120;  // % del tamaño de la cara (para el acrílico)
bool bocaMic = true;         // la boca sigue su propio micrófono (con las vocales); false: sigue la letra que manda el celular
bool labios = true;          // false: con la música solo baila (sin mover la boca con la letra)
uint32_t colorOjos = 0xFFFFFF;
static void ponerColor(uint32_t c) { colorOjos = c; dib::tinte = {float(c >> 16 & 255), float(c >> 8 & 255), float(c & 255)}; dib::todo(); }
bool apagarConCarro = true;  // al cortarse la corriente del USB (se apagó el carro) se apaga al minuto (APAGAR_SIN_USB_SEG)
bool musicaCel = true;  // true: baila solo cuando el celular reproduce (y usa la letra y el instrumento que manda);
                        // false: solo con lo que oye su micrófono, sin mirar el celular
float umbralVoz = UMBRAL_VOZ, ganBoca = GANANCIA_BOCA, sensK = SONIDO_K, umbralFreno = UMBRAL_FRENO;
volatile uint32_t otaTotal = 0, otaHecho = 0;  // actualización por Bluetooth en curso (bytes)
volatile bool otaError = false;
uint32_t reinicioEn = 0;

// ---------- I2C ----------
bool i2cHay(uint8_t a) { Wire.beginTransmission(a); return Wire.endTransmission() == 0; }
void i2cW(uint8_t a, uint8_t r, uint8_t v) { Wire.beginTransmission(a); Wire.write(r); Wire.write(v); Wire.endTransmission(); }
bool i2cR(uint8_t a, uint8_t r, uint8_t *b, uint8_t n) {
  Wire.beginTransmission(a); Wire.write(r);
  if (Wire.endTransmission(false)) return false;
  if (Wire.requestFrom(a, n) != n) return false;
  for (int i = 0; i < n; i++) b[i] = Wire.read();
  return true;
}

// ---------- Color ----------
const C3 NEGRO = { 0, 0, 0 };
C3 hx(uint32_t c) { return { float((c >> 16) & 255), float((c >> 8) & 255), float(c & 255) }; }
uint16_t c565(C3 c) { return ((uint16_t(c.r) & 0xF8) << 8) | ((uint16_t(c.g) & 0xFC) << 3) | (uint16_t(c.b) >> 3); }
C3 mix(C3 a, C3 b, float t) { return { a.r + (b.r - a.r) * t, a.g + (b.g - a.g) * t, a.b + (b.b - a.b) * t }; }
uint16_t tenue(C3 c, float t) { return c565(mix(NEGRO, c, constrain(t, 0.f, 1.f))); }
C3 hsv(float h) {  // tono 0..1, saturación y brillo al máximo
  h = (h - floorf(h)) * 6; float f = h - int(h), q = 255 * (1 - f), t = 255 * f;
  switch (int(h)) { case 0: return { 255, t, 0 }; case 1: return { q, 255, 0 }; case 2: return { 0, 255, t };
    case 3: return { 0, q, 255 }; case 4: return { t, 0, 255 }; default: return { 255, 0, q }; }
}

// =====================================================================================
// SONIDOS (sintetizados, sin archivos: estilo robot/BMO)
// =====================================================================================
const Nota S_ARRANQUE[] = { { 400, 800, 80, 0, 170 }, { 0, 0, 30, 0, 0 }, { 800, 1200, 80, 0, 170 }, { 0, 0, 20, 0, 0 }, { 1200, 1700, 160, 0, 200 }, { 0, 0, 0, 0, 0 } };
const Nota S_WHATSAPP[] = { { 880, 880, 70, 3, 220 }, { 0, 0, 40, 0, 0 }, { 1320, 1320, 120, 3, 220 }, { 0, 0, 0, 0, 0 } };
const Nota S_RING[] = { { 1000, 1250, 1100, 4, 150 }, { 0, 0, 350, 0, 0 }, { 1000, 1250, 1100, 4, 150 }, { 0, 0, 0, 0, 0 } };
const Nota S_COLGAR[] = { { 1200, 600, 160, 0, 200 }, { 0, 0, 0, 0, 0 } };
const Nota S_FELIZ[] = { { 660, 660, 80, 0, 190 }, { 880, 880, 80, 0, 190 }, { 1100, 1320, 140, 0, 200 }, { 0, 0, 0, 0, 0 } };
const Nota S_RISA[] = { { 600, 900, 60, 0, 190 }, { 0, 0, 30, 0, 0 }, { 700, 1000, 60, 0, 190 }, { 0, 0, 30, 0, 0 }, { 800, 1250, 90, 0, 200 }, { 0, 0, 0, 0, 0 } };
const Nota S_ENOJADO[] = { { 180, 140, 250, 1, 110 }, { 0, 0, 40, 0, 0 }, { 170, 110, 320, 1, 120 }, { 0, 0, 0, 0, 0 } };
const Nota S_TRISTE[] = { { 700, 380, 600, 5, 170 }, { 0, 0, 0, 0, 0 } };
const Nota S_SORPRESA[] = { { 300, 1500, 180, 0, 200 }, { 0, 0, 0, 0, 0 } };
const Nota S_ENAMORADO[] = { { 880, 1100, 120, 0, 180 }, { 0, 0, 60, 0, 0 }, { 880, 1320, 260, 5, 190 }, { 0, 0, 0, 0, 0 } };
const Nota S_SUENO[] = { { 90, 60, 700, 2, 70 }, { 0, 0, 300, 0, 0 }, { 70, 50, 500, 2, 45 }, { 0, 0, 0, 0, 0 } };
const Nota S_MIEDO[] = { { 900, 300, 320, 5, 190 }, { 0, 0, 0, 0, 0 } };
const Nota S_MAREADO[] = { { 500, 900, 200, 5, 160 }, { 900, 500, 200, 5, 160 }, { 500, 900, 200, 5, 160 }, { 0, 0, 0, 0, 0 } };
const Nota S_BACHE[] = { { 250, 700, 110, 5, 190 }, { 0, 0, 0, 0, 0 } };
const Nota S_KAME[] = { { 0, 0, 400, 0, 0 }, { 180, 900, 2200, 5, 150 }, { 900, 120, 900, 2, 220 }, { 0, 0, 0, 0, 0 } };
const Nota S_PUM[] = { { 320, 220, 70, 1, 150 }, { 0, 0, 60, 0, 0 }, { 260, 180, 70, 1, 150 }, { 0, 0, 0, 0, 0 } };  // clic-clac: la carga
const Nota S_CUENTA[] = { { 880, 880, 120, 0, 200 }, { 0, 0, 880, 0, 0 }, { 880, 880, 120, 0, 200 }, { 0, 0, 880, 0, 0 },
                          { 1320, 1320, 160, 0, 210 }, { 0, 0, 840, 0, 0 }, { 1400, 150, 140, 2, 230 }, { 0, 0, 120, 0, 0 }, { 600, 900, 60, 0, 190 }, { 0, 0, 30, 0, 0 },
                       { 700, 1000, 60, 0, 190 }, { 0, 0, 30, 0, 0 }, { 800, 1250, 90, 0, 200 }, { 0, 0, 0, 0, 0 } };
const Nota S_ESCUCHA[] = { { 700, 700, 70, 0, 170 }, { 0, 0, 30, 0, 0 }, { 1050, 1050, 110, 0, 190 }, { 0, 0, 0, 0, 0 } };
const Nota *SONIDO_EMO[N_EMO] = { nullptr, S_FELIZ, S_ENOJADO, S_TRISTE, S_SORPRESA, S_ENAMORADO, S_SUENO, S_MIEDO, S_MAREADO };
struct SonNom { const char *n; const Nota *s; };
const SonNom SONIDOS[] = { { "arranque", S_ARRANQUE }, { "whatsapp", S_WHATSAPP }, { "ring", S_RING }, { "colgar", S_COLGAR }, { "feliz", S_FELIZ },
  { "risa", S_RISA }, { "enojado", S_ENOJADO }, { "triste", S_TRISTE }, { "sorpresa", S_SORPRESA }, { "enamorado", S_ENAMORADO },
  { "sueno", S_SUENO }, { "miedo", S_MIEDO }, { "mareado", S_MAREADO }, { "bache", S_BACHE } };

volatile const Nota *sPend = nullptr;
volatile bool sonando = false;
void sonar(const Nota *s) { if (s && sonidoOn) sPend = s; }

const int SR = 16000, NF = 512;  // 32 ms por bloque, 31.25 Hz por casilla de la FFT
int16_t rxBuf[NF * 2], txBuf[NF * 2];

// Llena txBuf con el sonido en curso. Devuelve true si está sonando.
bool sintetizar() {
  static const Nota *seq = nullptr; static int idx; static uint32_t k, len; static float ph; static uint32_t rng = 1;
  if (sPend) { seq = (const Nota *)sPend; sPend = nullptr; idx = 0; k = 0; len = seq[0].ms * 16; }
  if (!seq) { memset(txBuf, 0, sizeof(txBuf)); return false; }
  for (int i = 0; i < NF; i++) {
    float s = 0;
    if (seq) {
      const Nota &no = seq[idx];
      if (no.f0) {
        float f = no.f0 + (no.f1 - no.f0) * float(k) / len;
        if (no.onda == 4) f = ((k / 400) & 1) ? no.f1 : no.f0;  // timbre de teléfono antiguo (25 ms)
        if (no.onda == 5) f *= 1 + 0.06f * sinf(k * 0.0047f);    // vibrato ~12 Hz
        ph += f / SR; ph -= floorf(ph);
        switch (no.onda) {
          case 1: case 4: s = ph < 0.5f ? 0.7f : -0.7f; break;
          case 2: rng = rng * 1664525 + 1013904223; s = (int32_t(rng) >> 16) / 32768.f * (0.5f + 0.5f * sinf(2 * PI * ph)); break;
          case 3: s = 4 * fabsf(ph - 0.5f) - 1; break;
          default: s = sinf(2 * PI * ph);
        }
        s *= min(1.f, min(k / 80.f, (len - k) / 240.f)) * no.vol / 255.f;  // ataque 5 ms, salida 15 ms
      }
      if (++k >= len) { idx++; k = 0; if (!seq[idx].ms) seq = nullptr; else len = seq[idx].ms * 16; }
    }
    txBuf[2 * i] = txBuf[2 * i + 1] = int16_t(s * 14000);
  }
  return true;
}

// =====================================================================================
// MÚSICA Y CANTO: micrófono -> FFT -> golpes (beat), BPM, estilo y voz para mover la boca.
// Golpes: bajo vs. promedio móvil (idea de WLED sound-reactive).
// Tempo y "¿es música?": autocorrelación de los ataques (tempo.h), aguanta ritmos sincopados.
// Voz: energía en 280-3000 Hz que sea tonal (no ruido de platillos) y que suba y baje como las sílabas.
// ponytail: reglas a mano, se calibran desde la app. Si se quedan cortas: separar la voz con un modelo TinyML.
// =====================================================================================
float vR[NF], vI[NF];
ArduinoFFT<float> FFT(vR, vI, NF, SR);
volatile uint8_t estilo = NADA;
volatile int8_t instrumentoOido = -1;
bool hibrido = false;   // prueba (se prende en la app): con el celular en play, el género pone el instrumento y el oído lo ajusta
char rasgosTxt[200]; volatile bool rasgosNuevo = false;  // capturador: lo que oyó en los últimos 2 s, para el celular  // el instrumento que más se oye ahora (un ritmo de caras), -1 si no está claro
volatile uint32_t beatCnt = 0, hiCnt = 0, aplausoCnt = 0, tSonido = 0;  // tSonido: última vez que oyó algo (lo despierta)
volatile bool aCanta = false;
volatile float aInsF = 0, aInsO = 0;  // para ver en la app: qué tan ruidoso suena y golpes por segundo
volatile float aAbre = 0.8f, aNivel = 0, aVoz = 0, aBoca = 0, aBocaCruda = 0, aAncho = 0.5f, aBajoP = 0, aBpm = 0, aReg = 0, aBajo = 0, aMedio = 0, aAgudo = 0, aRms = 0, aPiso = 0;
const char *EST_NOM[N_EST] = { "nada", "voz", "balada", "tropical", "reggaeton", "electronica", "rock" };

uint8_t clasificar(float bpm, float reg, float bajo, float medio, float agudo) {
  // sin golpe parejo no es música (motor, viento, aire acondicionado): antes eso contaba como balada y bailaba en reposo
  if (reg < REG_MIN) return bajo < 0.22f && medio > 0.35f ? VOZ : NADA;
  if (bpm < 84) return BALADA;
  if (bajo > BAJO_ALTO && bpm >= 118 && bpm <= 140) return ELECTRO;
  if (agudo > AGUDO_ALTO && bajo < BAJO_ALTO) return ROCK;
  if (bajo > BAJO_ALTO - 0.05f && bpm <= 108) return REGGAETON;
  if (bpm >= 140) return ROCK;
  return TROPICAL;  // salsa, cumbia, vallenato, merengue...
}

float suma(int a, int b) { float s = 0; for (int i = a; i <= b; i++) s += vR[i]; return s; }

extern uint8_t asis;  // si Gemini está hablando (lo avisa el celular)
extern bool celPlay;  // el celular dice que suena música
extern bool cantando;  // lo que decidió animar(): está cantando
// Voz y boca a partir de la FFT del bloque (vR ya tiene magnitudes). Corre en la tarea de audio.
void analizarVoz(bool hay) {
  static float vMod = 0, vPrev = 0, vozS = 0, vMax = 60, vMin = 60, boca = 0, ancho = 0.5f, hAvg = 0;
  static bool canta = false;
  float eb = 0, ev = 0, eh = 0, cw = 0, lg = 0, ar = 0;
  for (int k = 2; k <= 6; k++) eb += vR[k] * vR[k];
  for (int k = 9; k <= 96; k++) { float m = vR[k], e = m * m; ev += e; cw += e * k; lg += logf(m + 1); ar += m; }
  for (int k = 112; k < NF / 2; k++) eh += vR[k] * vR[k];
  const float nv = 88;
  float plano = expf(lg / nv) / (ar / nv + 1);   // 0 = tonal (voz, instrumentos)  1 = ruido (platillos)
  float frac = ev / (eb + ev + eh + 1);          // cuánto de lo que suena está en la banda de la voz
  float db = 10 * log10f(ev + 1);
  vMod += (fabsf(db - vPrev) - vMod) * 0.15f; vPrev = db;  // sube y baja como sílabas
  float fracN = constrain((frac - 0.30f) / 0.40f, 0.f, 1.f), tonN = constrain((0.62f - plano) / 0.32f, 0.f, 1.f);
  float modN = constrain((vMod - 0.6f) / 2.4f, 0.f, 1.f);
  static float rs = 0, base = 0.3f;
  rs += (frac - rs) * 0.3f;
  base += (rs - base) * (rs < base ? 0.05f : 0.003f);  // baja rápido, sube en ~10 s: lo que suena sin voz
  float vozMus = hay && (estilo >= BALADA || celPlay) ? constrain((rs - base) / fmaxf(0.06f, base * 0.5f), 0.f, 1.f) * (0.5f + 0.5f * modN) : 0;
  vozS += ((hay ? fmaxf((0.5f * fracN + 0.5f * tonN) * modN, vozMus) : 0) - vozS) * 0.45f;  // ~50 ms: la boca no se demora
  if (!canta && vozS > umbralVoz) canta = true;
  if (canta && vozS < umbralVoz * 0.7f) canta = false;

  // Vocal (como uLipSync, pero con formantes porque el español tiene 5 vocales claras): se busca F1 y F2 en el
  // espectro suavizado. F1 alto = boca abierta (a), F1 bajo = cerrada (i, u). F2 alto = estirada (i, e), bajo = redonda (o, u).
  static float abre = 0.8f;
  if (hay && (canta || asis == HABLA)) {
    auto suave = [](int k) { return vR[k - 2] + vR[k - 1] + vR[k] + vR[k + 1] + vR[k + 2]; };
    int k1 = 9; float m1 = 0;
    for (int k = 9; k <= 30; k++) { float v = suave(k); if (v > m1) { m1 = v; k1 = k; } }   // 280-940 Hz
    int k2 = max(k1 + 8, 28); float m2 = 0;
    for (int k = k2; k <= 80; k++) { float v = suave(k); if (v > m2) { m2 = v; k2 = k; } }  // hasta 2,5 kHz
    float f1 = k1 * 31.25f, f2 = k2 * 31.25f;
    abre += (constrain((f1 - 280) / 470, 0.f, 1.f) * 0.55f + 0.45f - abre) * 0.5f;
    ancho += (constrain((f2 - 900) / 1300, 0.f, 1.f) - ancho) * 0.5f;
  }

  // boca: envolvente de la banda de voz con control automático de nivel (dB), por la vocal
  vMax = max(db, vMax - 0.02f); vMin = min(db, vMin + 0.03f);
  float o = constrain((db - vMin - 3) / max(6.f, vMax - vMin - 3), 0.f, 1.f);
  o = min(1.f, powf(o, 1.4f) * ganBoca) * abre;
  static float cruda = 0;   // sin esperar a "¿es voz?": para cuando el celular ya avisó que Gemini habla
  float tc = hay ? o : 0;
  cruda += (tc - cruda) * (tc > cruda ? 0.85f : 0.45f);
  float t = canta ? o : 0;
  boca += (t - boca) * (t > boca ? 0.85f : 0.45f);

  hAvg += (eh - hAvg) * 0.05f;
  if (hay && eh > hAvg * 2.2f) hiCnt++;  // platillo / hi-hat: chispas
  aVoz = vozS; aCanta = canta; aBoca = boca; aAncho = ancho; aBocaCruda = cruda; aAbre = abre;
}

// ---- Despertar con el micrófono del robot (WakeNet de Espressif, lo que usa Xiaozhi): sin celular ni internet. ----
// La palabra es "Hi Lili" (la escogió el usuario entre las que Espressif da hechas); "Hola Cubi" habría que mandarla a entrenar.
// Va en su propia tarea, con prioridad baja, para no frenar el audio ni el dibujo.
StreamBufferHandle_t colaVoz = nullptr;
volatile bool oyoNombre = false;
volatile int8_t vozEstado = 0;     // 0 arrancando, 1 oyendo, -1 no cargó el modelo
volatile uint16_t vozUs = 0;       // lo que tarda cada bloque (microsegundos)
void tareaDespertar(void *) {
  srmodel_list_t *ms = srmodel_load(MODELO_VOZ);
  char *nombre = ms ? esp_srmodel_filter(ms, ESP_WN_PREFIX, NULL) : nullptr;
  const esp_wn_iface_t *wn = nombre ? esp_wn_handle_from_name(nombre) : nullptr;
  model_iface_data_t *md = wn ? wn->create(nombre, DET_MODE_90) : nullptr;
  if (!md) { vozEstado = -1; Serial.println("WakeNet no cargo"); vTaskDelete(nullptr); return; }
  const size_t bytes = wn->get_samp_chunksize(md) * sizeof(int16_t);
  int16_t *b = (int16_t *)malloc(bytes);
  vozEstado = 1;
  for (;;) {
    size_t hay = 0;
    while (hay < bytes) hay += xStreamBufferReceive(colaVoz, (uint8_t *)b + hay, bytes - hay, portMAX_DELAY);
    uint32_t t0 = micros();
    if (wn->detect(md, b) == WAKENET_DETECTED) oyoNombre = true;
    vozUs = micros() - t0;
  }
}

void tareaAudio(void *) {
  float bAvg = 0, bPrev = 0, piso = 30, pico = 300, fB = 0, fM = 0, fA = 0;
  uint32_t ultBeat = 0, tEval = 0, tSon = 0, mudoHasta = 0, paHasta = 0;
  uint8_t cand = NADA, candN = 0;
  static Tempo tempo; static float lPrev[128];
  float rPrev = 0, aplauso = 0;
  for (;;) {
    size_t n = i2s.readBytes((char *)rxBuf, sizeof(rxBuf));
    bool s = sintetizar();
    i2s.write((uint8_t *)txBuf, sizeof(txBuf));
    uint32_t now = millis();
    sonando = s;
    if (s) { mudoHasta = now + 250; paHasta = now + 400; digitalWrite(P_PA, HIGH); }
    else if (now > paHasta) digitalWrite(P_PA, LOW);  // apaga el amplificador: sin soplido
    if (colaVoz && ganVoz && n == sizeof(rxBuf) && now >= mudoHasta) {   // lo que oye va también a la palabra de despertar (no su propio sonido)
      static int16_t mono[NF];
      for (int i = 0; i < NF; i++) mono[i] = constrain((rxBuf[2 * i] + rxBuf[2 * i + 1]) / 2 * ganVoz, -32768, 32767);
      xStreamBufferSend(colaVoz, mono, sizeof(mono), 0);
    }
    if (n < sizeof(rxBuf) || now < mudoHasta || !musicaOn) {
      if (!musicaOn) { estilo = NADA; aCanta = false; aBoca = 0; }
      continue;
    }

    float m = 0;
    for (int i = 0; i < NF; i++) { vR[i] = (rxBuf[2 * i] + rxBuf[2 * i + 1]) * 0.5f; m += vR[i]; }
    m /= NF; float rms = 0;
    for (int i = 0; i < NF; i++) { vR[i] -= m; rms += vR[i] * vR[i]; vI[i] = 0; }
    rms = sqrtf(rms / NF);
    FFT.windowing(FFTWindow::Hamming, FFTDirection::Forward);
    FFT.compute(FFTDirection::Forward);
    FFT.complexToMagnitude();
    float b = suma(2, 5), md = suma(17, 64), hi = suma(65, 255), tot = b + suma(6, 16) + md + hi + 1;  // 62-156 Hz / -500 / -2k / -8k

    piso = rms < piso ? piso * 0.9f + rms * 0.1f : piso * 1.0004f;  // ruido de fondo: baja rápido, sube lento
    bool hay = rms > piso * sensK && rms > 40;
    // el ritmo no depende de los controles de la app: usa su propio umbral fijo sobre el ruido de fondo
    bool suena = rms > piso * 1.8f && rms > 30;
    pico = max(rms, pico * 0.998f);
    aNivel = suena ? constrain(rms / pico, 0.f, 1.f) : 0;
    aRms = rms; aPiso = piso;
    if (hay) tSonido = now;
    // aplauso / golpe seco (idea de Lumo): salta de golpe sobre el fondo y se apaga en el bloque siguiente; la voz no se apaga así
    if (aplauso) { if (rms < aplauso * 0.5f) aplausoCnt++; aplauso = 0; }
    else if (hay && rms > piso * 10 && rms > rPrev * 4) aplauso = rms;
    rPrev = rms;
    // ataques para el tempo: cuánto subió el espectro (en log) desde el bloque anterior, 62 Hz a 4 kHz
    float flujo = 0;
    for (int k = 2; k < 128; k++) { float l = logf(1 + vR[k]); flujo += max(0.f, l - lPrev[k]); lPrev[k] = l; }
    tempo.poner(suena ? flujo : 0);
    analizarVoz(hay);

    bAvg += (b - bAvg) * 0.04f;
    aBajoP = hay ? constrain((b - bAvg) / (bAvg + 1), 0.f, 1.f) : 0;
    // golpe: un ataque del bombo o un salto fuerte del espectro (caja, aplauso, rasgueo); el reloj de golpes en pintar()
    // solo se corrige con los que caen cerca del pulso, así los falsos no lo desordenan
    static float fAvg = 0, fPrev = 0;
    fAvg += (flujo - fAvg) * 0.05f;
    bool golpe = (b > bAvg * BEAT_K && b > bPrev * 1.1f) || (flujo > fAvg * 1.7f && flujo > fPrev);
    if (suena && golpe && now - ultBeat > 250) { ultBeat = now; beatCnt++; }
    fPrev = flujo;
    bPrev = b;
    // rasgos para saber qué instrumento domina: reparto por bandas, qué tan "ruidoso" es (platillos, distorsión) o
    // "limpio" (piano, guitarra, saxo), y qué tanto parece voz
    static float sB = 0, sL = 0, sM = 0, sA = 0, sF = 0, sV = 0; static int sN = 0; static uint32_t golpesIni = 0;
    if (suena) {
      float lg = 0, ar = 0;
      for (int k = 6; k < 192; k++) { lg += logf(vR[k] + 1); ar += vR[k]; }
      sB += b / tot; sL += suma(6, 16) / tot; sM += md / tot; sA += hi / tot;
      sF += expf(lg / 186) / (ar / 186 + 1); sV += aVoz; sN++;
    }
    if (hay) { fB += (b / tot - fB) * 0.03f; fM += (md / tot - fM) * 0.03f; fA += (hi / tot - fA) * 0.03f; tSon = now; }

    if (now - tEval < 2000) continue;
    tEval = now;
    {
      static int8_t insCand = -1; static uint8_t insN = 0; static uint32_t insDesde = 0;
      if (sN > 20) {
        const float B = sB / sN, L = sL / sN, M = sM / sN, A = sA / sN, F = sF / sN, V = sV / sN, O = (beatCnt - golpesIni) / 2.f;
        int8_t c = -1;
        if (V > 0.55f) c = caras::R_KPOP;                                    // manda la voz: micrófono
        else if (B > 0.42f && O >= 1.5f) c = caras::R_DJ;                    // bajo electrónico con golpe parejo
        else if (A > 0.22f && F > 0.45f && B > 0.18f && O >= 1.5f) c = caras::R_POP;    // platillos y caja CON bombo: batería
        else if (A > 0.25f && F > 0.5f && B < 0.18f && O > 3) c = caras::R_TROPICAL;   // agudos rapidísimos sin bombo: maracas
        else if (F > 0.4f && M > 0.3f && B < 0.3f && O < 2.5f) c = caras::R_ROCK;        // medios llenos y ruidosos, sostenidos: distorsión
        // ponytail: umbrales a ojo (el piano no salía nunca); se afinan mirando los números del panel con canciones reales
        else if (L + M > 0.45f && B < 0.3f && O >= 1) c = F >= 0.3f ? caras::R_GUITARRA : caras::R_PIANO;   // medios con ataques: rasgueo ruidoso = guitarra, limpio = piano
        else if (F < 0.28f && O < 1.2f) c = M > 0.35f ? caras::R_JAZZ : caras::R_PIANO;  // limpio y sostenido: saxo o piano
        else if (F < 0.3f && O >= 1.2f) c = A < 0.08f ? caras::R_PIANO : caras::R_GUITARRA;  // limpio con ataques: piano o guitarra
        aInsF = F; aInsO = O;
        snprintf(rasgosTxt, sizeof rasgosTxt, "%.3f,%.3f,%.3f,%.3f,%.3f,%.3f,%.1f,%.0f,%.2f,%.2f,%d,%s,%s",
                 B, L, M, A, F, V, O, (float)aBpm, (float)aReg, (float)aNivel, cantando ? 1 : 0,
                 c >= 0 ? caras::NOMBRE_RITMO[c] : "-", instrumentoOido >= 0 ? caras::NOMBRE_RITMO[instrumentoOido] : "-");
        rasgosNuevo = true;
        if (c == insCand) { if (insN < 9) insN++; } else { insCand = c; insN = 1; }
        // sin celular decide el oído, pero estable: lo mismo tres veces seguidas (6 s) y no más de un cambio cada 30 s
        if (insCand >= 0 && insN >= 3 && insCand != instrumentoOido && (instrumentoOido < 0 || now - insDesde > 30000)) { instrumentoOido = insCand; insDesde = now; }
      }
      sB = sL = sM = sA = sF = sV = 0; sN = 0; golpesIni = beatCnt;
    }
    if (now - tSon > 3000) { estilo = NADA; candN = 0; instrumentoOido = -1; continue; }
    float bpm, reg;
    tempo.medir(bpm, reg);
    while (bpm && bpm < 70) bpm *= 2;
    while (bpm > 180) bpm /= 2;
    aBpm = bpm; aReg = reg; aBajo = fB; aMedio = fM; aAgudo = fA;
    uint8_t e = clasificar(bpm, reg, fB, fM, fA);
    if (e == cand) candN++; else { cand = e; candN = 1; }
    // Entrar a la música: 4 s. Cambiar de estilo: 6 s. Salir de la música mientras sigue sonando algo: 10 s
    // (un verso suave sin golpe no la saca). Con silencio sale a los 3 s (arriba).
    uint8_t pide = estilo < BALADA ? (IPHONE && reg > 0.5f ? 1 : 2) : e >= BALADA ? 3 : 5;
    if (candN >= pide) estilo = e;
  }
}

// Los dos micrófonos de la redonda van al ES7210 (0x40), que manda por el mismo cable de datos (GPIO10): mic 1 a la
// izquierda y mic 2 a la derecha, 16 bits. La secuencia es la de esp_codec_dev (es7210.c), como esclavo con MCLK = 256 x SR.
// ponytail: reloj fijo para MCLK = 256 x SR; si eso cambia hay que sacar otra fila de su tabla de relojes.
void es7210Gan() { for (uint8_t r = 0x43; r <= 0x44; r++) i2cW(0x40, r, 0x10 | min(micGan * 2, 14)); }   // 3 dB por paso
void es7210Init() {
  const uint8_t A = 0x40;
  if (!i2cHay(A)) { Serial.println("ES7210 no responde"); return; }
  const uint8_t ini[][2] = { {0x00, 0xFF}, {0x00, 0x32}, {0x01, 0x3F}, {0x09, 0x30}, {0x0A, 0x30},
    {0x23, 0x2A}, {0x22, 0x0A}, {0x20, 0x0A}, {0x21, 0x2A},   // filtros de graves
    {0x08, 0x00},                                             // esclavo
    {0x40, 0x43}, {0x41, 0x70}, {0x42, 0x70},                 // analógico y polarización de los micrófonos
    {0x07, 0x20}, {0x02, 0xC1}, {0x04, 0x01}, {0x05, 0x00},   // reloj: MCLK / 256
    {0x11, 0x60}, {0x12, 0x00},                               // I2S normal de 16 bits, sin TDM
    {0x4B, 0x00}, {0x4C, 0xFF},                               // prende los micrófonos 1 y 2, apaga el 3 y el 4
    {0x47, 0x00}, {0x48, 0x00}, {0x06, 0x00}, {0x01, 0x14} }; // los enciende (sin el modo de bajo consumo) y suelta sus relojes
  for (auto &p : ini) { i2cW(A, p[0], p[1]); if (p[0] == 0x00 && p[1] == 0xFF) delay(10); }   // el reset necesita su respiro
  es7210Gan();
  i2cW(A, 0x00, 0x71); i2cW(A, 0x00, 0x41);   // arranca: suelta los reset del ADC y prende la máquina de estados (faltaba: Gemini)
  Serial.println("ES7210 listo");
}

void audioInit() {
  pinMode(P_PA, OUTPUT); digitalWrite(P_PA, LOW);
  i2s.setPins(I2S_BCK, I2S_WS, I2S_DO, I2S_DI, placa175 ? 42 : I2S_MCK);
  if (!i2s.begin(I2S_MODE_STD, SR, I2S_DATA_BIT_WIDTH_16BIT, I2S_SLOT_MODE_STEREO, I2S_STD_SLOT_BOTH)) { Serial.println("I2S fallo"); return; }
  es = es8311_create(0, ES8311_ADDRRES_0);
  es8311_clock_config_t clk = { false, false, true, SR * 256, SR };
  if (!es || es8311_init(es, &clk, ES8311_RESOLUTION_16, ES8311_RESOLUTION_16) != ESP_OK) { Serial.println("ES8311 no responde"); return; }
  es8311_sample_frequency_config(es, clk.mclk_frequency, clk.sample_frequency);
  if (!placa175) es8311_microphone_config(es, false);   // en la redonda oye el ES7210, no el ES8311
  es8311_microphone_gain_set(es, (es8311_mic_gain_t)micGan);
  es8311_voice_volume_set(es, volumen, NULL);
  if (placa175) es7210Init();
  xTaskCreatePinnedToCore(tareaAudio, "audio", 8192, nullptr, 2, nullptr, 0);
  colaVoz = xStreamBufferCreate(NF * 2 * 4, 1);
  if (colaVoz) xTaskCreatePinnedToCore(tareaDespertar, "voz", 8192, nullptr, 1, nullptr, 0);
}

// =====================================================================================
// CARAS
// =====================================================================================
const char *EMO_NOM[N_EMO] = { "neutral", "feliz", "enojado", "triste", "sorpresa", "enamorado", "sueno", "miedo", "mareado" };
Cara PRESET[N_CARAS] = {
  //  ew   eh   er   lid    ang   arco  ceja  cAng  cY  boca  dy
  {  92, 128,  40, 0.00,  0.00, 0.00, 0.0,  0.0,  0,  0,     0, hx(0x7CF7FF), hx(0x2E8BFF) },  // neutral
  {  96, 120,  44, 0.00,  0.00, 0.55, 0.0,  0.0,  0,  1,    -4, hx(0xFFE66B), hx(0xFF9F1C) },  // feliz
  {  98, 112,  30, 0.10,  0.80, 0.00, 1.0,  0.9,  0, -0.6,   8, hx(0xFF6A3D), hx(0xC1121F) },  // enojado
  {  88, 118,  40, 0.06, -0.60, 0.00, 0.8, -0.7,  0, -1,    16, hx(0x9CC9FF), hx(0x4361EE) },  // triste
  { 108, 150,  54, 0.00,  0.00, 0.00, 1.0,  0.0, 14,  2,   -10, hx(0xFFFFFF), hx(0x9BF6FF) },  // sorpresa
  {  92, 124,  44, 0.00,  0.00, 0.35, 0.0,  0.0,  0,  1,     0, hx(0xFF8FCF), hx(0xFF2E7E) },  // enamorado
  {  92, 128,  40, 0.62,  0.00, 0.00, 0.0,  0.0,  0,  0,    14, hx(0xC3B5FF), hx(0x6A4CFF) },  // sueño
  {  76, 112,  36, 0.00, -0.30, 0.00, 1.0, -0.6, 10, -0.6,   6, hx(0xEDEBFF), hx(0x9D8DF1) },  // miedo
  {  92, 120,  46, 0.00,  0.00, 0.00, 0.0,  0.0,  0, -0.5,   0, hx(0xC6FF6B), hx(0x2DC653) },  // mareado
  {  96, 126,  44, 0.00,  0.00, 0.20, 0.7, -0.3,  6,  0,    -6, hx(0xFFB86B), hx(0xFF4D8D) },  // canta
  {  96, 120,  44, 0.00,  0.00, 0.90, 0.0,  0.0,  0,  1,     0, hx(0x7CF7FF), hx(0x2E8BFF) },  // siente la música
  {  94, 118,  42, 0.46,  0.00, 0.08, 0.0,  0.0,  0,  0,     8, hx(0x6FE3F0), hx(0x2E6BFF) },  // reposo: medio dormido
};
const uint16_t DUR_ANIM[N_ANIM] = { 0, 2600, 1100, 2200, 1100, 2600 };
Cara cur = PRESET[REPOSO], tgt;
int caraAct = REPOSO;
Emo emo = NEUTRAL, emoBase = NEUTRAL;
uint32_t emoHasta = 0;
bool emoForzada = false;
bool hayMusica = false, cantando = false;  // lo que animar() decide y las caras usan
extern volatile bool bleOn;
bool celPlay = false; uint8_t estPlay = TROPICAL;
bool celVoz = false; uint32_t celVozHasta = 0;
// la línea de la letra que canta el artista: una vocal por sílaba ("aeo..."), cuándo empezó y lo que dura cantarla
char silabas[48] = ""; uint8_t nSil = 0; uint32_t silT0 = 0, silDur = 1; bool coro = false;
bool celVideo = false;  // el celular está con un video (reels, Facebook): con eso no baila
int celRitmo = -1;  // el instrumento que se destaca en la canción (lo dice Haiku por el título): se toca ese  // el celular sabe por la letra cuándo canta el artista (caduca si deja de avisar)  // el celular avisa play/pausa; estPlay = el último estilo que se oyó
uint32_t tGolpe = 0;  // pedida desde la app o tocando: le gana a la música; las del movimiento no
uint8_t anim = NINGUNA; uint32_t animT0 = 0, animProx = 8000, animPaso = 0;
float bostezo = 0, abreDer = 1;
uint8_t asis = NO_ASIS; uint32_t asisHasta = 0, asisT0 = 0, sordoHasta = 0;   // sordoHasta: recién cortado con un toque, no oye su nombre
void ponerAsistente(uint8_t e, uint32_t ms) { asis = e; asisT0 = millis(); asisHasta = asisT0 + ms; emoHasta = 0; }
void setEmo(Emo e, uint32_t ms) { if (e != emo) sonar(SONIDO_EMO[e]); emo = e; emoHasta = ms ? millis() + ms : 0; emoForzada = false; }

Modo modo = NORMAL;
uint32_t modoDesde = 0, modoHasta = 0, proxRing = 0;
void setModo(Modo m, uint32_t ms) { modo = m; modoDesde = millis(); modoHasta = ms ? millis() + ms : 0; }

// Reacción de caricatura (caras.cpp) con su sonido
const Nota *sonidoReac(caras::Reac r) {
  switch (r) {
    case caras::FRENAZO: return S_MIEDO;
    case caras::ACELERON: case caras::ARRANQUE: case caras::SALUDO: return S_FELIZ;
    case caras::BACHE: return S_BACHE;
    case caras::MAREO: return S_MAREADO;
    case caras::RISA: case caras::CARICIA: return S_RISA;
    case caras::SORPRESA: case caras::CURIOSA: return S_SORPRESA;
    case caras::AMOR: return S_ENAMORADO;
    case caras::WHATSAPP: return S_WHATSAPP;
    case caras::LLUVIA: case caras::FRIO: return S_TRISTE;
    case caras::KAME: return S_KAME;
    case caras::PUM: return S_PUM;
    default: return nullptr;
  }
}
// con la indicación de Maps en pantalla, las reacciones del sensor (curva, bache, frenazo...) no la tapan, y una
// indicación repetida solo la mantiene, sin volver a sonar
void reac(caras::Reac r) {
  using namespace caras;
  const Reac ya = reaccionActual();
  if (ya == MAPS_IZQ || ya == MAPS_DER || ya == MAPS_RECTO) {
    if (r == BACHE || r == FRENAZO || r == ACELERON || r == ARRANQUE || r == GIRO_IZQ || r == GIRO_DER || r == MAREO) return;
    if (r == ya) { reaccion(r); return; }
  }
  reaccion(r); sonar(sonidoReac(r));
}

void evento(const String &t) {
  if (t == "whatsapp") { if (modo == NORMAL || modo == WHATSAPP) { setModo(WHATSAPP, 6000); reac(caras::WHATSAPP); } }
  else if (t == "llamada") { setModo(RING, 60000); proxRing = 0; caras::reaccion(caras::LLAMADA); }
  else if (t == "encurso") setModo(ENLLAMADA, 2UL * 3600000UL);
  else if (t == "colgar") { setModo(NORMAL, 0); sonar(S_COLGAR); caras::reaccion(caras::RISA); }
}

float lx = 0, ly = 0, vlx = 0, vly = 0, tlx = 0, tly = 0, bounce = 0, escala = 1, pulso = 0, eyeCy = H / 2, sqx = 1, sqy = 1;
C3 fondoC = { 0, 0, 0 };  // color detrás de los ojos (para suavizar sus bordes)
uint32_t peor[11];   // el cuadro más lento: total, borra, cara, espera al envío, px enviados, y las 6 partes de la cara
uint32_t frameUs = 0, tAnim = 0, tDib = 0, tFlush = 0, tBorra = 0, tCara = 0;   // tFlush: lo que espera a que se mande el cuadro anterior
float bocaObj = 0, anchoObj = 0.5f;   // a dónde va la boca; pintar() la suaviza con el tiempo real
float bocaV = 0, anchoV = 0.5f, hablaV = 0, fondo = 0, giro = 0, tono = 0, emocion = 0;
uint32_t nextSacc = 0, nextBlink = 0, blinkT0 = 0, lastMotion = 0;
uint32_t demoT0 = 0, demoHasta = 0, demoBeat = 0; bool demoCanto = false;
float curvaLook = 0;
uint8_t brillo = BRILLO_INICIAL;
uint8_t est = NADA, estado = 0;  // estado: 0 silencio, 1 habla, 2 música, 3 canta
uint32_t beatVisto = 0, hiVisto = 0; int lado = 1;
struct Notita { float x, y, v; uint32_t t0; C3 c; } notas[6];
struct Anillo { uint32_t t0; C3 c; } anillos[4];
struct Chispa { float x, y; uint32_t t0; C3 c; } chispas[10];

void demo(bool canto) { demoT0 = millis(); demoHasta = demoT0 + 9000; demoCanto = canto; demoBeat = 0; }

// Golpe de la música: cada estilo baila distinto, y todos sueltan un anillo y una nota
void enGolpe(uint32_t now) {
  tGolpe = now;
  lado = -lado;
  switch (est) {
    case ROCK: bounce = -38 * U; break;                                 // cabeceo metalero
    case ELECTRO: pulso = 0.16f; tono += 0.13f; break;                  // pulso + cambio de color neón
    case REGGAETON: tlx = 42 * lado; bounce = -10 * U; break;           // perreo de lado a lado
    case TROPICAL: tlx = 30 * lado; bounce = -18 * U; break;            // pasito de cumbia/salsa
    case BALADA: pulso = 0.05f; break;
    default: return;
  }
  sqy = 1.10f; sqx = 0.93f; fondo = 1;
  for (auto &a : anillos) if (!a.t0 || now - a.t0 > 800) { a = { now, cur.c1 }; break; }
  for (auto &n : notas) if (!n.t0) { n = { float(random(30, W - 30)), float(H - 20), float(random(15, 30)) / 10, now, cur.c1 }; break; }
}

void chispa(uint32_t now) {
  for (auto &c : chispas) if (!c.t0 || now - c.t0 > 600) {
    float a = random(0, 628) / 100.f, d = random(150, 210) * U;
    c = { W / 2 + cosf(a) * d * 1.2f, eyeCy + sinf(a) * d * 0.8f, now, mix(cur.c1, hx(0xFFFFFF), 0.5f) };
    return;
  }
}

void animar(uint32_t now) {
  if (emoHasta && now > emoHasta) { emo = emoBase; emoHasta = 0; }
  if (modoHasta && now > modoHasta) { modo = NORMAL; modoHasta = 0; }
  if (modo == RING && now > proxRing) { sonar(S_RING); proxRing = now + 4000; }

  // la música manda, salvo una cara pedida desde la app (o tocando) y los avisos del celular
  bool libre = modo == NORMAL && !(emoHasta && emoForzada);
  bool voz = aCanta; float bIn = aBoca, aIn = aAncho;
  est = libre ? estilo : NADA;
  if (estilo >= BALADA) estPlay = estilo;
  // con el celular conectado: en play baila de una (el oído pone el estilo); si el celular no reproduce nada, se guía
  // por lo que oye (música de otro lado, como en la oficina o la radio); si el celular está con un video, no baila con eso
  if (musicaCel && bleOn) {
    if (celPlay) est = libre ? (estilo >= BALADA ? estilo : estPlay) : NADA;
    else if (celVideo) est = NADA;
  }
  // con el micrófono: si además el iPhone dice que hay música y ella oye algo, baila de una, sin esperar a sacar el ritmo
  if (IPHONE && !musicaCel && bleOn && celPlay && libre && est < BALADA && (int32_t)(now - tSonido) < 2000) est = estPlay;
  if (now < demoHasta) {  // simulación para probar sin música (desde la app o por serie)
    float t = (now - demoT0) / 1000.f;
    est = TROPICAL; libre = true;
    voz = demoCanto && fmodf(t, 4.f) < 3.2f;
    bIn = voz ? constrain(0.55f * sinf(t * 8.5f) + 0.35f * sinf(t * 3.1f) + 0.25f, 0.f, 1.f) : 0;
    aIn = 0.5f + 0.5f * sinf(t * 1.3f);
    uint32_t b = (now - demoT0) / 476; if (b != demoBeat) { demoBeat = b; enGolpe(now); }
  }
  bool musica = est >= BALADA;
  if (musica && now >= demoHasta) {
    // con la letra: una sílaba por vocal de la línea, repartidas en lo que dura cantarla, y la última se sostiene
    // (como los cantantes). Sin letra solo baila: la captura mostró que el micrófono oye igual la voz que los
    // instrumentos, y por eso abría la boca en los solos.
    voz = false; emocion = 0;
    static uint32_t sostDesde = 0; static float anchoS = 0.5f, abreS = 0.8f;
    const bool hayLetra = musicaCel && now < celVozHasta;   // el celular sigue la letra de esta canción: ella dice cuándo canta
    if (bocaMic && !hayLetra) {   // sin letra: su propio micrófono dice cuándo hay voz; la boca va como la de Copi (sin lip sync): abre y cierra parejo
      static uint32_t vozHasta = 0;
      // el micrófono confunde instrumentos con voz: tiene que oír voz un cuarto de segundo casi seguido para creerle
      static float seguro = 0; static uint32_t tSeg = 0;
      const float dS = min(0.1f, (now - tSeg) / 1000.f); tSeg = now;
      seguro = constrain(seguro + (aCanta ? dS : -0.6f * dS), 0.f, 0.6f);
      if (aCanta && seguro > 0.25f) vozHasta = now + 400;   // el detector parpadea entre sílabas: sin esto la boca se cerraba de golpe
      voz = now < vozHasta; bIn = 0.3f + 0.4f * fabsf(sinf(now * 0.0053f)); aIn = 0.5f;
      // nota sostenida: la misma vocal con voz fuerte. Desde 0,6 s sube la emoción hasta 1 a los 2,4 s (ojos cerrados,
      // las dos manos en el micrófono, y si sigue, tiembla de emoción); al soltarla, un guiño
      bool misma = fabsf(aAncho - anchoS) < 0.18f && fabsf(aAbre - abreS) < 0.18f;
      if (aCanta && aVoz > 0.5f && misma) {
        if (!sostDesde) sostDesde = now;
        anchoS += (aAncho - anchoS) * 0.05f; abreS += (aAbre - abreS) * 0.05f;   // la vocal puede ir cambiando despacito
        emocion = constrain(((int32_t)(now - sostDesde) - 600) / 1800.f, 0.f, 1.f);
      } else { sostDesde = 0; anchoS = aAncho; abreS = aAbre; }
    } else if (hayLetra && celVoz && nSil) {
      float u = max(0, (int)(now - silT0)) * (nSil + 1.5f) / silDur;
      if (u < nSil + 1.5f) {
        int k = min((int)u, nSil - 1);
        bool ultima = k == nSil - 1;
        float ph = ultima ? (u - k) / 2.5f : u - k;
        float env = ph < 0.15f ? ph / 0.15f : ph < 0.7f ? 1 : (1 - ph) / 0.3f;   // abre rápido y cierra al final de la sílaba
        float abre = 0.75f, an = 0.5f;
        switch (silabas[k]) {
          case 'a': abre = 1; an = 0.6f; break;
          case 'e': abre = 0.7f; an = 0.9f; break;
          case 'i': abre = 0.45f; an = 1; break;
          case 'o': abre = 0.8f; an = 0.15f; break;
          case 'u': abre = 0.5f; an = 0; break;
        }
        voz = true; aIn = an;
        bIn = constrain(abre * env * (coro ? 1.15f : 0.95f) * ganBoca / GANANCIA_BOCA, 0.f, 1.f);
        // nota larga al final de la línea (más fácil en el coro): ojos cerrados y el micrófono con las dos manos
        float largo = silDur * 2.5f / (nSil + 1.5f);
        if (ultima && largo > (coro ? 450 : 700)) emocion = 1;
      }
    }
  }
  if (asis && now > asisHasta) asis = NO_ASIS;
  if (asis) { musica = false; est = NADA; libre = true; despertar(now); }  // el asistente le gana a todo
  // solo mueve la boca con canciones, o cuando el asistente (Gemini) le está hablando a uno
  if (!libre || !(musica || asis == HABLA)) voz = false;
  static uint32_t oyeGemini = 0;  // Gemini habla: la boca sigue lo que oye el micrófono, sin esperar a confirmar que es voz
  if (asis == HABLA && aBocaCruda > 0.08f) oyeGemini = now + 1500;
  if (asis == HABLA && now < oyeGemini) { voz = true; bIn = aBocaCruda; }
  else if (asis == HABLA) {  // si el micrófono no alcanza a oír a Gemini (audífonos), habla igual (sílabas inventadas)
    float t = max(0, (int)(now - asisT0)) / 1000.f;
    voz = true; bIn = constrain((0.5f * sinf(t * 9.3f) + 0.3f * sinf(t * 3.7f) + 0.3f) * ganBoca / GANANCIA_BOCA, 0.f, 1.f); aIn = 0.5f + 0.4f * sinf(t * 1.7f);
  }
  static uint32_t cantaHasta = 0;  // la cara de cantar aguanta 1,5 s entre frases: no salta canta/baila a cada respiro
  if (voz) cantaHasta = now + 1500;
  bool canta = voz || now < cantaHasta;
  hayMusica = musica; cantando = canta;
  if (musica) despertar(now);
  if (beatCnt != beatVisto) { beatVisto = beatCnt; if (musica) enGolpe(now); }
  if (hiCnt != hiVisto) { hiVisto = hiCnt; if (musica) chispa(now); }
  static uint32_t aplausoVisto = 0, proxSusto = 0;  // un aplauso o un golpe seco lo asusta (sin música, cada 15 s máximo)
  if (aplausoCnt != aplausoVisto) {
    aplausoVisto = aplausoCnt;
    if (!musica && !asis && modo == NORMAL && now > proxSusto && caras::reaccionActual() == caras::NINGUNA) { reac(caras::SORPRESA); proxSusto = now + 15000; }
  }
  estado = voz ? (musica ? 3 : 1) : (musica ? 2 : 0);

  int c = emo;
  escala = 1; float cyBase = H / 2;
  if (modo == WHATSAPP) { c = FELIZ; tlx = 40; tly = -25; }
  if (modo == RING) { c = SORPRESA; escala = 0.62f; cyBase = 92; tlx = 0; tly = 25; }
  if (modo == ENLLAMADA) { c = FELIZ; escala = 0.62f; cyBase = 92; tlx = 30 + 15 * sinf(now * 0.012f); tly = 22; }
  if (libre && musica) c = canta ? CANTA : (est == ROCK ? ENOJADO : SIENTE);
  if (asis) c = asis == HABLA ? CANTA : SORPRESA;

  // reposo: medio dormido, y de vez en cuando una animación al azar
  uint32_t ta = now - animT0;
  bool reposo = libre && !musica && !asis && emo == NEUTRAL && !emoHasta;
  if (!reposo || ta > DUR_ANIM[anim]) anim = NINGUNA;
  if (reposo) {
    c = REPOSO;
    if (now > animProx) { anim = random(1, N_ANIM); animT0 = now; ta = 0; animPaso = 0; animProx = now + random(7000, 16000); }
    if (anim == MIRAR || anim == GUINO) c = NEUTRAL;
    if (anim == SALTITO) c = FELIZ;
  }
  tgt = PRESET[c];
  bostezo = 0; abreDer = 1;
  // Gemini: colores de Gemini (azul a violeta) para que se note de lejos
  if (asis) { tgt.c1 = hx(0x8AB4F8); tgt.c2 = hx(0xA142F4); }
  if (asis == ESCUCHA) {  // "parando la oreja": ojos grandes, cabeza ladeada, asiente "ajá" y suelta un anillo por segundo
    float t = (now - asisT0) * 0.001f;
    tgt.eh *= 1.1f; tgt.boca = 0; tgt.cejaY = 10; tgt.ang = 0.18f;
    tlx = 26; tly = -14 + 6 * sinf(t * 5.2f);
    uint32_t paso = (now - asisT0) / 1000;
    if (paso != animPaso) { animPaso = paso; sqy = 1.08f; sqx = 0.95f; for (auto &a : anillos) if (!a.t0) { a = { now, tgt.c1 }; break; } }
  }
  if (asis == HABLA) { tgt.arco = 0.25f; tgt.cejaY = 4 + 8 * bocaV; tlx = 0; tly = -6; }
  switch (anim) {
    case MIRAR: if (ta / 650 != animPaso) { animPaso = ta / 650; tlx = random(-55, 56); tly = random(-28, 20); } break;  // mira a todos lados
    case GUINO: if (ta > 300 && ta < 650) abreDer = 0.05f; tgt.boca = 1; break;
    case BOSTEZO: { float s = sinf(PI * ta / DUR_ANIM[BOSTEZO]); tgt.lid = 0.45f + 0.4f * s; tgt.boca = 2; bostezo = s; break; }
    case SALTITO: if (ta / 380 != animPaso && ta < 800) { animPaso = ta / 380; bounce = -26 * U; sqy = 0.88f; sqx = 1.1f; } break;
    case CABECEO:  // se va quedando dormido... y se despierta de golpe
      if (ta < 1700) tgt.lid = 0.46f + 0.4f * ta / 1700.f;
      else { tgt.lid = 0; if (!animPaso) { animPaso = 1; sqy = 1.15f; sqx = 0.9f; bounce = -14 * U; } }
      break;
  }
  if (musica) {
    if (est == TROPICAL) { tgt.c1 = hx(0xFFD23F); tgt.c2 = hx(0xFF6B00); }
    if (est == REGGAETON) { tgt.c1 = hx(0xFF4FD8); tgt.c2 = hx(0x7B2CFF); if (c == SIENTE) { tgt.arco = 0; tgt.lid = 0.36f; } }  // mirada "chimba"
    if (est == BALADA) { tgt.c1 = hx(0xFF9ECF); tgt.c2 = hx(0xFF3D7F); }
    if (est == ELECTRO) { tgt.c1 = hsv(tono); tgt.c2 = hsv(tono + 0.35f); }
    if (est == ROCK) { tgt.arco = 0; tgt.boca = 0; }  // cabeceo con cejas de rockero
  }
  if (c == CANTA && !asis) {  // canta con sentimiento: si sostiene una nota fuerte, cierra los ojos y sube las cejas
    if (emocion > 0.5f) { tgt.arco = 0.85f; tgt.cejaY = 16; tgt.cejaAng = -0.5f; }
  }
  if (voz || hablaV > 0.05f) cyBase -= 24 * U; else if (fabsf(tgt.boca) > 0.3f && c != REPOSO) cyBase -= 14 * U;
  if (c != caraAct) { sqy = 1.12f; sqx = 0.9f; }  // al cambiar de cara: estirón elástico
  caraAct = c;

  const float k = 0.22f;
  float *pc = &cur.ew, *pt = &tgt.ew;
  for (int i = 0; i < N_FLOAT; i++) pc[i] += (pt[i] - pc[i]) * k;
  float kc = est == ELECTRO ? 0.5f : k;
  cur.c1 = mix(cur.c1, tgt.c1, kc); cur.c2 = mix(cur.c2, tgt.c2, kc);
  eyeCy += (cyBase - eyeCy) * k;
  pulso *= 0.85f; escala *= 1 + pulso;
  if (!musica) escala *= 1 + 0.012f * sinf(now * 0.0021f);  // respira
  bocaObj = voz ? bIn : 0; anchoObj = aIn;
  bocaV += (bocaObj - bocaV) * 0.6f;
  anchoV += (aIn - anchoV) * 0.3f;
  hablaV += ((voz ? 1.f : 0.f) - hablaV) * 0.25f;
  fondo = max(fondo * 0.86f, musica ? float(aBajoP) : 0.f);
  sqx += (1 - sqx) * 0.16f; sqy += (1 - sqy) * 0.16f;
  if (c == MAREADO) giro += 9;

  if (modo == NORMAL && !asis) {
    if (musica && fabsf(curvaLook) > 15) { tlx = curvaLook; tly = 0; }  // en curva mira hacia la curva, aun bailando
    else if (est == BALADA) { tlx = 25 * sinf(now * 0.0015f); tly = 0; }
    else if (est >= TROPICAL) tly = 0;  // el baile mueve la mirada en enGolpe()
    else if (fabsf(curvaLook) > 8) { tlx = curvaLook; tly = 0; }
    else if (anim != MIRAR && now > nextSacc) {
      float nx = random(-45, 46), ny = random(-25, 26);
      if (c == REPOSO) { nx *= 0.5f; ny *= 0.4f; nextSacc = now + random(1800, 3000); }  // en reposo se mueve poco y despacio
      if (c == SUENO) nx = ny = 0;
      if (voz) ny = random(-12, 4);  // al hablar mira más al frente
      if (fabsf(nx - tlx) > 55 && random(3) == 0) blinkT0 = now;  // en miradas largas a veces parpadea
      tlx = nx; tly = ny;
      if (c != REPOSO) nextSacc = now + random(1200, 4000);
    }
  }
  // mirada con resorte: llega rápido y se pasa un poquito
  vlx = (vlx + (tlx - lx) * 0.2f) * 0.6f; vly = (vly + (tly - ly) * 0.2f) * 0.6f;
  lx += vlx; ly += vly;
  bounce *= 0.8f;
  if (now > nextBlink && c != SUENO) { blinkT0 = now; nextBlink = now + random(2000, 6000); }
}

// =====================================================================================
// CARAS EN PANTALLA: el motor de Isa (caras.cpp) con lo que Cubi siente
// =====================================================================================
uint16_t *tmpPanel = nullptr;
// Dos memorias como Lumi: mientras la tarea "pantalla" (núcleo 0) manda un cuadro al panel, el loop dibuja el otro.
// Antes se dibujaba y después se mandaba, uno tras otro (~65 ms por cuadro, ~15 cuadros/s).
uint16_t *memorias[2];
struct Envio { uint16_t *mem; dib::Rects rs; };
QueueHandle_t colaPantalla = nullptr;
SemaphoreHandle_t pantallaLibre = nullptr;
volatile uint32_t envioUs = 0, envioMax = 0, envioPx = 0;
volatile bool envioPausa = false;   // "p" por el cable: no manda nada al panel (para medir si el envío frena el dibujo)   // cuánto tarda mandar un cuadro al panel (sale en el "t" del cable)
// Gigi en la redonda se puede girar de a 90° (giro175: 0, 1, 2 o 3 cuartos de vuelta) según dónde quede el USB-C. El
// dibujo no cambia: al mandar cada pedazo al panel se acomoda girado, renglón por renglón, en una fila de la RAM interna.
volatile uint8_t giro175 = 0;
static uint16_t filaGiro[dib::MAXD];
static void mandarGirado(uint16_t *mem, const dib::Rect &r, int k) {
  const int N = dib::RW, w = r.x1 - r.x0, h = r.y1 - r.y0;
  int dx0, dy0, dw, dh;                                         // a dónde va el pedazo en el panel, ya girado
  if (k == 2) { dx0 = N - r.x1; dy0 = N - r.y1; dw = w; dh = h; }
  else if (k == 1) { dx0 = N - r.y1; dy0 = r.x0; dw = h; dh = w; }
  else { dx0 = r.y0; dy0 = N - r.x1; dw = h; dh = w; }
  panel->startWrite();
  panel->writeAddrWindow(panX + dx0, panY + dy0, dw, dh);
  for (int f = 0; f < dh; f++) {
    if (k == 2) { const uint16_t *s = mem + (uint32_t)(r.y1 - 1 - f) * N + r.x1 - 1; for (int i = 0; i < dw; i++) filaGiro[i] = *(s - i); }
    else if (k == 1) { const int x = r.x0 + f; for (int i = 0; i < dw; i++) filaGiro[i] = mem[(uint32_t)(r.y1 - 1 - i) * N + x]; }
    else { const int x = r.x1 - 1 - f; for (int i = 0; i < dw; i++) filaGiro[i] = mem[(uint32_t)(r.y0 + i) * N + x]; }
    bus->writePixels(filaGiro, dw);
  }
  panel->endWrite();
}
void tareaPantalla(void *) {
  Envio e;
  for (;;) {
    if (xQueueReceive(colaPantalla, &e, portMAX_DELAY) != pdTRUE) continue;
    const uint32_t t0 = micros(); uint32_t px = 0;
    for (int k = 0; k < (envioPausa ? 0 : e.rs.n); k++) {   // cada pedazo que cambió (dib::terminar ya los deja en pares)
      const dib::Rect &r = e.rs.r[k];
      const int w = r.x1 - r.x0, h = r.y1 - r.y0;
      if (w <= 0 || h <= 0) continue;
      const int gk = placa175 ? giro175 & 3 : 0;
      if (gk) mandarGirado(e.mem, r, gk);
      else if (w == dib::RW) panel->draw16bitRGBBitmap(panX, panY + r.y0, e.mem + (uint32_t)r.y0 * dib::RW, dib::RW, h);
      else {   // se abre la ventana una vez y se manda renglón por renglón desde la memoria (antes se copiaba a otra: PSRAM a PSRAM)
        panel->startWrite();
        panel->writeAddrWindow(panX + r.x0, panY + r.y0, w, h);
        for (int f = 0; f < h; f++) bus->writePixels(e.mem + (uint32_t)(r.y0 + f) * dib::RW + r.x0, w);
        panel->endWrite();
      }
      px += w * h;
    }
    if (px) { envioUs = micros() - t0; envioPx = px; if (envioUs > envioMax) envioMax = envioUs; }
    xSemaphoreGive(pantallaLibre);
  }
}
// todo lo demás que le habla al panel espera a que no se esté mandando un cuadro
void brilloPanel(uint8_t b) {
  if (pantallaLibre) xSemaphoreTake(pantallaLibre, portMAX_DELAY);
  panel->setBrightness(b);
  if (pantallaLibre) xSemaphoreGive(pantallaLibre);
}
int ritmoFijo = -1;  // un baile pedido desde la app para probarlo

// Cada estilo que detecta el micrófono tiene su familia de bailes; elige uno al empezar la música y no lo cambia a mitad
uint8_t elegirRitmo(uint32_t now) {
  using namespace caras;
  static const uint8_t BAL[] = { R_DISFRUTA, R_PIANO, R_JAZZ, R_GUITARRA, R_CORAZON }, TRO[] = { R_TROPICAL, R_TROPICAL, R_GUITARRA },
    REG[] = { R_DJ, R_KPOP, R_DJ }, ELE[] = { R_ELECTRO, R_DJ, R_BARRAS }, ROC[] = { R_ROCK, R_ROCK, R_GROOVE };   // la batería ya no por defecto
  static uint8_t r = R_KPOP, estR = NADA;
  if (ritmoFijo >= 0) return ritmoFijo;
  // con el celular en play: el instrumento que dijo Haiku; si no se sabe, no improvisa: micrófono y ojos cerrados
  // con el celular manda la canción (su género, y el piano de la intro): la captura mostró que el oído cambia de
  // instrumento según el parlante (sin bajos todo le suena a rock), así que solo decide cuando no hay celular
  if (musicaCel && celPlay && (!IPHONE || celRitmo >= 0)) {   // el iPhone no dice el género: si no conoce al artista, escoge el oído
    const uint8_t base = celRitmo >= 0 ? celRitmo : R_KPOP;
    if (!hibrido) return base;
    // Punto medio (prueba): el género pone el instrumento de la canción y el oído lo ajusta. Si oye distorsión sostenida
    // (el oído ya pide lo mismo 6 s seguidos y no cambia más de una vez cada 30 s), guitarra eléctrica; en una parte suave
    // (intro, puente: más de 4 s con poco nivel), el micrófono; al volver fuerte, otra vez el de la canción.
    static uint32_t suaveDesde = 0;
    if (aNivel < 0.22f) { if (!suaveDesde) suaveDesde = now; } else suaveDesde = 0;
    if (suaveDesde && now - suaveDesde > 4000) return R_KPOP;
    if (instrumentoOido == R_ROCK) return R_ROCK;
    return base;
  }
  if (instrumentoOido >= 0 && est >= BALADA) return instrumentoOido;   // solo el oído: lo que domina ahora
  if (est < BALADA) estR = NADA;
  if (musicaCel && celPlay && estR != NADA) return r;  // con el celular en play no cambia de baile a mitad de la canción
  if (est >= BALADA && est != estR) {
    const uint8_t *f = BAL; int n = 5;
    if (est == TROPICAL) { f = TRO; n = 3; } else if (est == REGGAETON) { f = REG; n = 3; }
    else if (est == ELECTRO) { f = ELE; n = 3; } else if (est == ROCK) { f = ROC; n = 3; }
    int i = random(n);
    if (f[i] == r) i = (i + 1) % n;  // que no repita el mismo baile
    r = f[i]; estR = est;
  }
  return r;
}

// ---------- Panel que baja desde arriba: batería, Bluetooth, versión y botones ----------
extern volatile bool bleOn;
bool panelAbierto = false;
int climaT = 0; String climaE;  // lo último que contó el celular del clima
uint32_t panelHasta = 0;
const float PANEL_BY = 300;                       // fila de botones (en lo que se ve, 448 x 368)
float panelBx(int i) { return dib::W / 2 + (i - 1) * 146; }

#if IPHONE
const char *IPH_B[6] = {"Volumen", "Brillo", "Ojos", "Girar", "Música", "Olvidar"};
const struct { const char *n; uint32_t c; } IPH_OJOS[6] = {{"blancos", 0xFFFFFF}, {"azules", 0x50B4FF}, {"verdes", 0x5AE68C}, {"amarillos", 0xFFD23C}, {"rosados", 0xFF78B4}, {"morados", 0xB482FF}};
int iphOjos() { for (int i = 0; i < 6; i++) if (IPH_OJOS[i].c == colorOjos) return i; return 0; }
float iphBx(int i) { return dib::W / 2 + (i % 3 - 1) * 120; }
float iphBy(int i) { return i < 3 ? 232 : 304; }
uint32_t olvidaHasta = 0;   // "Olvidar" pide un segundo toque
#endif
void dibujarPanel(uint32_t now) {
  using dib::Col; using dib::figura; using dib::solido; using dib::dCaja; using dib::texto; using dib::BLANCO;
  static uint32_t tLee = 0; static int bat = -1; static bool carga = false, usb = false;
  if (pmuOk && (!tLee || now - tLee > 1000)) { tLee = now; bat = pmuPct; carga = pmuCarga; usb = pmuUsb; }
  const Col gris{170, 180, 200}, celeste{120, 190, 255};
  // pila: contorno, puntita y relleno según la carga
  const float bx = W / 2 - 40, by = 70, nivel = bat < 0 ? 0 : bat / 100.f;
  Col c = bat > 50 ? Col{90, 220, 120} : bat > 20 ? Col{255, 200, 60} : Col{255, 90, 80};
  figura(bx - 70, by - 36, bx + 80, by + 36, solido(Col{200, 205, 220}), [=](float px, float py) {
    return fminf(fabsf(dCaja(px, py, bx, by, 64, 32, 12)) - 3.5f, dCaja(px, py, bx + 70, by, 6, 12, 3));
  });
  float w = 112 * nivel;
  if (w > 2) figura(bx - 56, by - 22, bx - 56 + w, by + 22, solido(c), [=](float px, float py) { return dCaja(px, py, bx - 56 + w / 2, by, w / 2, 22, 7); });
  char s[16];
  if (bat < 0) snprintf(s, sizeof(s), "?"); else snprintf(s, sizeof(s), "%d%%", bat);
  texto(s, bx + 150, by, 44, BLANCO);
  texto(usb ? (carga ? "Cargando" : "Conectado al USB") : "Con batería", W / 2, by + 62, 24, gris);
#if IPHONE
  char ip[40]; if (iph::conectado && iph::pila >= 0) snprintf(ip, sizeof ip, "iPhone conectado, %d%%", (int)iph::pila); else strcpy(ip, iph::conectado ? "iPhone conectado" : bleOn ? "Emparejando..." : "Sin iPhone");
  texto(ip, W / 2, 162, 24, gris);
  texto("Gigi iPhone v" VERSION, W / 2, 186, 16, gris);
  for (int i = 0; i < 6; i++) {
    const float x = iphBx(i), y = iphBy(i); char v[16];
    if (i == 0) { if (sonidoOn) snprintf(v, sizeof v, "%d%%", volumen); else strcpy(v, "no"); }
    else if (i == 1) snprintf(v, sizeof v, "%d%%", brillo * 100 / 255);
    else if (i == 2) strlcpy(v, IPH_OJOS[iphOjos()].n, sizeof v);
    else strcpy(v, i == 3 ? "pantalla" : i == 4 ? musicaCel ? "del iPhone" : "micrófono" : now < olvidaHasta ? "¿seguro?" : "iPhone");
    figura(x - 58, y - 35, x + 58, y + 35, solido(i == 5 && now < olvidaHasta ? Col{120, 40, 44} : Col{40, 46, 64}), [=](float px, float py) { return dCaja(px, py, x, y, 56, 33, 16); });
    texto(IPH_B[i], x, y - 12, 21, BLANCO); texto(v, x, y + 14, 18, celeste);
  }
  return;
#endif
  texto(bleOn ? "Celular conectado" : "Sin celular", W / 2, 172, 24, bleOn ? celeste : gris);
  texto("Cubi v" VERSION, W / 2, 206, 18, Col{110, 120, 140});
  if (climaE.length()) {
    char c[40]; snprintf(c, sizeof(c), "%s, %d grados", climaE.c_str(), climaT); c[0] = toupper(c[0]);
    texto(c, W / 2, 238, 22, celeste);
  }
  // botones
  const char *nombre[3] = {"Sonido", "Brillo", "Gemini"};
  char valor[3][12];
  snprintf(valor[0], 12, sonidoOn ? "sí" : "no");
  snprintf(valor[1], 12, "%d%%", brillo * 100 / 255);
  snprintf(valor[2], 12, "hablar");
  for (int i = 0; i < 3; i++) {
    float x = panelBx(i);
    figura(x - 66, PANEL_BY - 42, x + 66, PANEL_BY + 42, solido(Col{40, 46, 64}), [=](float px, float py) { return dCaja(px, py, x, PANEL_BY, 64, 40, 18); });
    texto(nombre[i], x, PANEL_BY - 13, 22, BLANCO);
    texto(valor[i], x, PANEL_BY + 17, 20, celeste);
  }
  texto("Desliza hacia arriba para cerrar", W / 2, H - 14, 14, Col{90, 100, 120});
}

// toque con el panel abierto: un botón o, fuera de ellos, cerrar
void tocarPanel(int x, int y, uint32_t now) {
  panelHasta = now + 8000;
#if IPHONE
  for (int i = 0; i < 6; i++) {
    if (abs(x - (int)iphBx(i)) > 60 || abs(y - (int)iphBy(i)) > 36) continue;
    if (i == 0) {
      volumen = !sonidoOn ? 40 : volumen < 70 ? 70 : volumen < 100 ? 100 : 40; sonidoOn = !(sonidoOn && volumen == 40);   // no, 40, 70, 100
      if (es) es8311_voice_volume_set(es, volumen, NULL);
      guardar(); sonar(S_WHATSAPP);
    } else if (i == 1) { brillo = brillo < 100 ? 150 : brillo < 200 ? 255 : 60; brilloPanel(brillo); }
    else if (i == 2) { const uint32_t c = IPH_OJOS[(iphOjos() + 1) % 6].c; ponerColor(c); prefs.putUInt("ojos", c); }
    else if (i == 3) {
      xSemaphoreTake(pantallaLibre, portMAX_DELAY);
      if (placa175) giro175 = (giro175 + 1) & 3;
      else { rotacion = rotacion == 3 ? 1 : 3; cv->setRotation(rotacion); memset(memorias[0], 0, dib::RW * dib::RH * 2); memset(memorias[1], 0, dib::RW * dib::RH * 2); }
      dib::todo(); xSemaphoreGive(pantallaLibre); guardar();
    } else if (i == 4) { musicaCel = !musicaCel; guardar(); }   // baila con lo que oye o solo con lo que suena en el iPhone (Siri: doble toque)
    else if (now < olvidaHasta) { olvidaHasta = 0; panelAbierto = false; iph::pedir(iph::P_OLVIDA); iph::letrero("iPhone olvidado", "Bórrala también en Ajustes > Bluetooth", 9000); }
    else olvidaHasta = now + 4000;
    return;
  }
  panelAbierto = false;
  return;
#endif
  for (int i = 0; i < 3; i++) {
    if (abs(x - (int)panelBx(i)) > 68 || abs(y - (int)PANEL_BY) > 46) continue;
    if (i == 0) { sonidoOn = !sonidoOn; guardar(); sonar(S_ESCUCHA); }
    else if (i == 1) { brillo = brillo < 100 ? 150 : brillo < 200 ? 255 : 60; brilloPanel(brillo); }
    else { panelAbierto = false; llamarAsistente(); }
    return;
  }
  panelAbierto = false;
}

void pintar(uint32_t now) {
  static uint32_t antes = now, proxGesto = 30000;
  float t = now / 1000.f, dt = min(0.1f, (now - antes) / 1000.f);
  antes = now;
  if (now > demoHasta) ritmoFijo = -1;
  caras::Base b = caras::REPOSO;
  if (modo == ENLLAMADA) b = caras::TELEFONO;
  else if (asis == HABLA) b = caras::HABLA;
  else if (asis == ESCUCHA) b = caras::ESCUCHA;
  else if (hayMusica) b = caras::CANTA;
  else if (emoBase == SUENO) b = caras::DUERME;
  caras::base(b);
  caras::Entradas en;
  // La boca se suaviza aquí con el tiempo real del cuadro (Gemini lo vio): antes salía de animar(), que a ~40 ms por
  // cuadro avanzaba unas veces 1 paso de 33 ms y otras 2, y la boca abría a saltos desparejos. Mismo suavizado por 33 ms.
  static float bocaD = 0, anchoD = 0.5f;
  bocaD += (bocaObj - bocaD) * (1 - powf(0.4f, dt / 0.033f));
  anchoD += (anchoObj - anchoD) * (1 - powf(0.7f, dt / 0.033f));
  en.boca = bocaD; en.ancho = anchoD; en.canta = cantando && labios; en.nivel = aNivel; en.curva = curvaLook / 60; en.voz = aVoz; en.emocion = emocion;
  if (b == caras::CANTA) {
    float bpm = now < demoHasta ? 126 : aBpm > 60 ? aBpm : 110;
    static float fase = 0; static uint32_t antesF = now, golpeVisto = 0; static uint8_t fuera = 0;
    fase += (now - antesF) * bpm / 60000.f; antesF = now;
    if (tGolpe != golpeVisto) {           // oyó un golpe: si cae cerca del pulso lo acerca; si no, quizá es un contratiempo
      golpeVisto = tGolpe;
      float err = fase - roundf(fase);
      if (fabsf(err) < 0.3f) { fase -= 0.4f * err; fuera = 0; }
      else if (++fuera >= 4) { fase -= err; fuera = 0; }   // 4 golpes seguidos fuera del pulso: se re-engancha a ellos
    }
    fase = fmodf(fase, 1000.f);
    const float fv = fase + ADELANTO_GOLPE * bpm / 60;   // adelantado: que el golpe se vea cuando suena, no despues
    en.bpm = bpm; en.pulso = fv - floorf(fv); en.ritmo = elegirRitmo(now);
  }
  bool libreR = caras::reaccionActual() == caras::NINGUNA;
  if (b == caras::REPOSO && libreR && now > proxGesto) {  // en reposo, de vez en cuando un guiño o cara de curiosa
    // en reposo también pica algo: papas, crispetas, un juguito o la consolita (estaban hechas y no salían nunca)
    static const caras::Reac GESTOS[] = { caras::GUINO, caras::CURIOSA, caras::PAPAS, caras::CRISPETAS, caras::BEBIDA, caras::CONSOLA };
    reac(GESTOS[random(6)]); proxGesto = now + random(25000, 50000);
  }
  if (modo == RING && libreR) caras::reaccion(caras::LLAMADA);

  dib::fb = memorias[dib::cual]; dib::giro = rotacion == 3;
  uint32_t m0 = micros();
  dib::empezar();
  tBorra = micros() - m0; m0 = micros();
  if (panelAbierto && now > panelHasta) panelAbierto = false;
  if (otaTotal || reinicioEn) caras::progreso(t, otaTotal ? float(otaHecho) / otaTotal : 1);
  else if (panelAbierto) dibujarPanel(now);
  else caras::cuadro(t, dt, en);
#if IPHONE
  if (!panelAbierto && !otaTotal && !reinicioEn) iph::pintarLetrero(now);
#endif
  tCara = micros() - m0;
  static bool saludo = true;  // al prender saluda (después del primer cuadro: así arranca con el reloj de las caras al día)
  if (saludo) { saludo = false; reac(caras::SALUDO); }
  // solo se manda al panel lo que cambió (este cuadro y el anterior)
  Envio env{ memorias[dib::cual], dib::terminar() };   // (varios pedazos)
  m0 = micros();
  xSemaphoreTake(pantallaLibre, portMAX_DELAY);   // espera a que termine de mandarse el cuadro anterior
  tFlush = micros() - m0;
  xQueueSend(colaPantalla, &env, portMAX_DELAY);
  dib::cual ^= 1;
}

// ---------- IMU QMI8658 ----------
V acc{ 0, 0, 1 }, gyr{ 0, 0, 0 }, gLP{ 0, 0, 1 };
float lon = 0, vert = 0, yaw = 0;
int8_t adelante = ADELANTE_SIGNO;  // se invierte desde la app si al frenar se pone feliz
uint32_t cdEvento = 0, mareoDesde = 0, lastImu = 0;
V izqAcum{ 0, 0, 0 }; float pesoIzq = 0, pesoGuardado = 0;   // la "izquierda" del carro aprendida en las curvas (segundos)
float dot(V a, V b) { return a.x * b.x + a.y * b.y + a.z * b.z; }

bool imuLeer(V &acc, V &gyr) {
  uint8_t b[12];
  if (!imuAddr || !i2cR(imuAddr, 0x35, b, 12)) return false;
  int16_t v[6];
  for (int i = 0; i < 6; i++) v[i] = int16_t(b[2 * i] | (b[2 * i + 1] << 8));
  acc = { v[0] / 8192.f, v[1] / 8192.f, v[2] / 8192.f };
  gyr = { v[3] / 64.f, v[4] / 64.f, v[5] / 64.f };
  return true;
}

void imuInit() {
  for (uint8_t a : { 0x6B, 0x6A }) { uint8_t id; if (i2cR(a, 0x00, &id, 1) && id == 0x05) { imuAddr = a; break; } }
  if (!imuAddr) { Serial.println("IMU no encontrada"); return; }
  i2cW(imuAddr, 0x02, 0x40); i2cW(imuAddr, 0x03, 0x15); i2cW(imuAddr, 0x04, 0x55); i2cW(imuAddr, 0x08, 0x03);
  delay(50);
  V s{ 0, 0, 0 };
  int n = 0;
  for (int i = 0; i < 50; i++) { if (imuLeer(acc, gyr)) { s.x += acc.x; s.y += acc.y; s.z += acc.z; n++; } delay(5); }
  if (n) gLP = { s.x / n, s.y / n, s.z / n };
}

void despertar(uint32_t now) {
  lastMotion = now;
  if (emoBase == SUENO) { emoBase = NEUTRAL; setEmo(SORPRESA, 900); }
}

// El sensor se lee a 100 Hz en su propia tarea: el loop tarda ~65 ms dibujando cada cuadro, y a ese ritmo (15 Hz) se
// perdían los baches y los filtros (pensados para 100 Hz) aplastaban los frenones. El loop procesa las muestras en orden.
struct MuestraImu { V a, w; uint32_t t; };
QueueHandle_t colaImu = nullptr;
// Todo lo que el loop necesita del I2C se lee aquí (sensor, táctil y pila): si el bus se cuelga, se cuelga esta tarea
// y no la cara. Lo de la pila queda en estas variables para el loop.
void tactilLeer(uint32_t now);
void tareaImu(void *) {
  uint32_t tPmu = 0;
  for (;;) {
    MuestraImu m;
    if (!otaTotal && imuLeer(m.a, m.w)) { m.t = millis(); xQueueSend(colaImu, &m, 0); }
    const uint32_t now = millis();
    tactilLeer(now);
    if (pmuOk && !otaTotal && now - tPmu >= 1000) {
      tPmu = now;
      pmuUsb = pmu.isVbusIn(); pmuPila = pmu.isBatteryConnect(); pmuCarga = pmu.isCharging();
      pmuPct = pmu.getBatteryPercent(); pmuMv = pmu.getBattVoltage(); pmuLeido = true;
    }
    vTaskDelay(pdMS_TO_TICKS(10));
  }
}
void imuPaso(uint32_t now);
void imuUpdate(uint32_t) {
  MuestraImu m;
  while (colaImu && xQueueReceive(colaImu, &m, 0)) { acc = m.a; gyr = m.w; lastImu = m.t; imuPaso(m.t); }
}

void imuPaso(uint32_t now) {
  static uint32_t manoseado = 0;
  float gmag = sqrtf(dot(gyr, gyr));
  // ponytail: gravedad por filtro lento (~8 s); en aceleraciones muy largas se "come" la señal. Fusión completa si hace falta.
  if (gmag < 20) { gLP.x += (acc.x - gLP.x) * 0.0012f; gLP.y += (acc.y - gLP.y) * 0.0012f; gLP.z += (acc.z - gLP.z) * 0.0012f; }
  float gn = sqrtf(dot(gLP, gLP)); if (!(gn > 1e-3f)) return;   // sin gravedad medida no hay cuentas
  V g{ gLP.x / gn, gLP.y / gn, gLP.z / gn };
  V d{ acc.x - gLP.x, acc.y - gLP.y, acc.z - gLP.z };
  float v = dot(d, g);
  V hz{ d.x - v * g.x, d.y - v * g.y, d.z - v * g.z };
  V f{ -g.z * g.x, -g.z * g.y, 1 - g.z * g.z };
  float fn = sqrtf(dot(f, f));
  // adelante, como Lumi: en una curva la fuerza apunta hacia adentro; con eso se aprende la izquierda del carro y
  // adelante = izquierda × arriba. Así no importa cómo esté puesto Cubi ni hacia dónde mire el sensor. Mientras no ha
  // aprendido (los primeros segundos de curvas) supone que la pantalla mira hacia atrás del carro.
  static V hzS{ 0, 0, 0 };
  hzS.x += (hz.x - hzS.x) * 0.07f; hzS.y += (hz.y - hzS.y) * 0.07f; hzS.z += (hz.z - hzS.z) * 0.07f;   // ~0,15 s
  const float giroR = dot(gyr, g);                       // + gira a la izquierda (°/s)
  if (now - manoseado > 2000 && fabsf(giroR) > 11 && sqrtf(dot(hzS, hzS)) > 0.08f) {
    const float s = giroR > 0 ? 0.01f : -0.01f;
    izqAcum.x += hzS.x * s; izqAcum.y += hzS.y * s; izqAcum.z += hzS.z * s; pesoIzq += 0.01f;
    if (pesoIzq > pesoGuardado * 2 + 3) {
      pesoGuardado = pesoIzq;
      prefs.putFloat("izx", izqAcum.x); prefs.putFloat("izy", izqAcum.y); prefs.putFloat("izz", izqAcum.z); prefs.putFloat("izp", pesoIzq);
    }
  }
  float l = 0;
  if (pesoIzq >= 3) {
    const float pi = dot(izqAcum, g); V iz{ izqAcum.x - pi * g.x, izqAcum.y - pi * g.y, izqAcum.z - pi * g.z };
    V ad{ iz.y * g.z - iz.z * g.y, iz.z * g.x - iz.x * g.z, iz.x * g.y - iz.y * g.x };   // izquierda × arriba
    const float na = sqrtf(dot(ad, ad));
    if (na > 0.05f) l = dot(hz, ad) / na;
  } else if (fn > 0.3f) l = dot(hz, f) / fn * adelante;
  // la vibración (motor, carretera, su propio parlante) sube y baja muy rápido: se promedia ~0,4 s y se va;
  // un frenón de verdad dura más que eso
  lon += (l - lon) * 0.025f;
  vert += (v - vert) * 0.3f;
  yaw = dot(gyr, g) * GIRO_SIGNO;
  curvaLook = constrain(-yaw * 1.5f, -60.f, 60.f);

  if (sqrtf(dot(d, d)) > 0.06f || gmag > 6) despertar(now);
  if (emoBase != SUENO && now - lastMotion > MINUTOS_SUENO * 60000UL && modo == NORMAL) { emoBase = SUENO; setEmo(SUENO, 0); }

  // Frenón y arranque: deben durar 0,3 s (un hueco no cuenta) y le ganan a la música un ratico.
  static uint32_t frenaDesde = 0, aceleraDesde = 0, ultimoBache = 0;
  static float vibra = 0.05f;                 // vibración normal del camino (~1 s): un bache es un salto muy por encima
  vibra += (fabsf(vert) - vibra) * 0.01f;
  // Quieto en la mesa o recién acomodado no es arrancar ni frenar: lo que queda fijo (la gravedad todavía mal estimada
  // tras moverlo de sitio) se descuenta, y si lo inclinan con la mano (giro que no es de curva) se espera 8 s.
  static float lonBase = 0;
  lonBase += (lon - lonBase) * 0.001f;                     // ~10 s
  const float lonN = lon - lonBase;
  const float yawG = dot(gyr, g);
  const float inclina = sqrtf(fmaxf(0.f, dot(gyr, gyr) - yawG * yawG));   // giro que no es alrededor de la vertical
  if (inclina > 140) manoseado = now;                      // con la mano de verdad (la vibración del carro pasa de 25 °/s)
  const bool calmo = now - manoseado > 8000;
  if (calmo && lonN < -umbralFreno) { if (!frenaDesde) frenaDesde = now; } else if (!calmo || lonN > -umbralFreno * 0.75f) frenaDesde = 0;
  aceleraDesde = calmo && lonN > UMBRAL_ACEL ? (aceleraDesde ? aceleraDesde : now) : 0;
  // mientras suena su parlante (y un ratico después) la caja vibra: no cuenta como movimiento
  static uint32_t parlanteHasta = 0;
  if (sonando) parlanteHasta = now + 700;
  if (modo == NORMAL && !asis && now > cdEvento && now > parlanteHasta) {
    static uint32_t ultimoEvento = 0;
    // frenazo: medio segundo frenando duro, y no más de uno cada 20 s (el vidrio rajado cansa)
    static uint32_t ultimoFrenazo = 0;
    if (frenaDesde && now - frenaDesde > 300 && (!ultimoFrenazo || now - ultimoFrenazo > 8000)) { reac(caras::FRENAZO); cdEvento = now + 4500; ultimoEvento = ultimoFrenazo = now; }
    // cantando, sin acelerones: con el bajo de la música salían de la nada
    else if (aceleraDesde && now - aceleraDesde > 300 && !hayMusica) {  // arrancar después de un buen rato quieto: entra "a toda velocidad"
      reac(now - ultimoEvento > 60000 ? caras::ARRANQUE : caras::ACELERON); cdEvento = now + 4000; ultimoEvento = now;
    } else if (fabsf(v) > fmaxf(UMBRAL_BACHE, vibra * 5) && now - ultimoBache > 3000) {   // también con música
      reac(caras::BACHE); cdEvento = now + 3000; ultimoEvento = ultimoBache = now;
    }
  }
  // curva (también con música, como Lumi): 0,6 s girando y mira y se inclina hacia la curva
  static uint32_t curvaDesde = 0;
  if (fabsf(yaw) > 20 && fabsf(yaw) < GIRO_MAREO) {
    if (!curvaDesde) curvaDesde = now;
    if (now - curvaDesde > 600 && now > cdEvento && !asis && modo == NORMAL && caras::reaccionActual() == caras::NINGUNA) {
      reac(yaw > 0 ? caras::GIRO_IZQ : caras::GIRO_DER); cdEvento = now + 4000;
    }
  } else curvaDesde = 0;
  if (fabsf(yaw) > GIRO_MAREO) {
    if (!mareoDesde) mareoDesde = now;
    if (now - mareoDesde > 1000 && modo == NORMAL && !asis && !hayMusica && caras::reaccionActual() != caras::MAREO) reac(caras::MAREO);
  } else mareoDesde = 0;
#if DEBUG_IMU
  static uint32_t dbg; if (now - dbg > 300) { dbg = now; Serial.printf("lon=%.2f vert=%.2f giro=%.0f\n", lon, vert, yaw); }
#endif
}

// ---------- Táctil ----------
uint32_t tDown = 0, nextDemo = 0; bool tPrev = false; int demoIdx = 0;
// El táctil se lee en la tarea del I2C (tareaImu), nunca en el loop: el bus a veces se cuelga ~1 s y, si el que lo
// usaba era el loop, la cara entera se congelaba (se medía "toque 1000000 us" cada 2-3 s). El loop usa lo último leído.
volatile bool tchT = false; volatile int tchX = 0, tchY = 0;
void tactilLeer(uint32_t now) {
  if (placa175) {   // la redonda: el punto viene en 466 x 466 y en espejo (como en Mapi)
    // ponytail: el espejo sale del ejemplo de Waveshare; si el toque sale al revés con Gigi en la mano, se quita aquí
    // Solo se le pregunta cuando avisa por su pin (GPIO 11 baja); mientras siga avisando (cada ~10 ms con el dedo
    // puesto) se considera tocado; si deja de avisar 80 ms, se soltó.
    static uint32_t tAviso = 0;
    if (tpAddr && digitalRead(11) == LOW) {
      int16_t xs[1], ys[1];
      bool t = tactil175.getPoint(xs, ys, 1); tAviso = now;
      if (t) { tchX = constrain(465 - xs[0], 0, dib::RW - 1); tchY = constrain(465 - ys[0], 0, dib::RH - 1); }
      tchT = t;
    } else if (now - tAviso > 80) tchT = false;
  } else {
    uint8_t b[5];
    bool t = tpAddr && i2cR(tpAddr, 0x02, b, 5) && (b[0] & 0x0F) && (b[0] & 0x0F) < 3;
    if (t) { tchX = ((b[1] & 0x0F) << 8) | b[2]; tchY = ((b[3] & 0x0F) << 8) | b[4]; }
    tchT = t;
  }
}
void touchUpdate(uint32_t now) {
  bool t = tchT; int px = tchX, py = tchY;
  // dónde: el táctil da el punto en el panel vertical (368 x 448); se pasa a lo que se ve (acostado, 448 x 368)
  static int x0, y0, x, y; static bool arrastre;
  if (t) { x = (rotacion == 3 ? dib::RH - 1 - py : py) + dib::X0; y = (rotacion == 3 ? px : dib::RW - 1 - px) + dib::Y0; }
  if (t && placa175 && (giro175 & 3)) {
    const int N = dib::RW, qx = x - dib::X0, qy = y - dib::Y0, k = giro175 & 3;
    const int mx = k == 1 ? qy : k == 2 ? N - 1 - qx : N - 1 - qy, my = k == 1 ? N - 1 - qx : k == 2 ? N - 1 - qy : qx;
    x = mx + dib::X0; y = my + dib::Y0;
  }
  if (t && !tPrev) { tDown = now; nextDemo = now + 1500; despertar(now); x0 = x; y0 = y; arrastre = false; }
  if (t && (abs(x - x0) > 40 || abs(y - y0) > 40)) arrastre = true;
  if (t && now > nextDemo && !arrastre && !panelAbierto) { reac(caras::CARICIA); nextDemo = now + 3000; }  // dejar el dedo: caricia
  // deslizar desde arriba hacia abajo abre el panel; hacia arriba lo cierra
  if (!t && tPrev && arrastre) {
    if (!panelAbierto && y0 < 120 && y - y0 > 90) { panelAbierto = true; panelHasta = now + 8000; }
    else if (panelAbierto && y0 - y > 90) panelAbierto = false;
#if IPHONE
    else if (!panelAbierto) {   // en llamada: derecha contesta, izquierda cuelga. Si no, maneja la música
      const int dx = x - x0, dy = y - y0; const bool lado = abs(dx) > 80 && abs(dx) > abs(dy);
      if (lado && (modo == RING || modo == ENLLAMADA)) { if (dx < 0 || modo == RING) iph::pedir(dx > 0 ? iph::P_CONTESTA : iph::P_CUELGA); }
      else if (lado) { if (iph::pedir(dx < 0 ? iph::P_SIGUE : iph::P_ANTES)) iph::letrero(dx < 0 ? "Siguiente" : "Anterior", "", 1500); }
      else if (dy < -80) { if (iph::pedir(iph::P_PLAY)) iph::letrero(celPlay ? "Pausa" : "Play", "", 1500); }
    }
#endif
    tPrev = t;
    return;
  }
  if (!t && tPrev && panelAbierto) { tocarPanel(x0, y0, now); tPrev = t; return; }
  // toque corto: se ríe. Dos toques seguidos: llama al asistente del celular (Gemini).
  // El primer toque espera 350 ms para saber si viene el segundo.
  static uint32_t toque1 = 0;
  if (!t && tPrev && now - tDown < 600 && asis) {   // está escuchando o hablando: un toque lo corta
    toque1 = 0; ponerAsistente(NO_ASIS, 0); sordoHasta = now + 5000; bleEvento("cancelar");
  } else if (!t && tPrev && now - tDown < 600) {
    if (toque1 && now - toque1 < 350) { toque1 = 0; llamarAsistente(); }
    else toque1 = now;
  }
  if (toque1 && now - toque1 >= 350) {
    toque1 = 0;
    if (modo == RING || modo == WHATSAPP) setModo(NORMAL, 0);
    static uint32_t toques[4];  // el 4.º toque en 5 s ya no le da risa: se enoja (idea de Lumo)
    memmove(toques, toques + 1, sizeof(toques) - sizeof(toques[0])); toques[3] = now;
    if (toques[0] && now - toques[0] < 5000) { setEmo(ENOJADO, 2500); memset(toques, 0, sizeof(toques)); }
    else reac(emoBase == SUENO ? caras::SALUDO : caras::RISA);
  }
  tPrev = t;
}

// ---------- Energía (AXP2101) ----------
void energiaInit() {
  i2cR(0x34, 0x20, &pwrOn, 1); i2cR(0x34, 0x21, &pwrOff, 1);  // leer ANTES de tocar nada: causa del último apagado
  pmuOk = pmu.begin(Wire, AXP2101_SLAVE_ADDRESS, P_SDA, P_SCL);
  if (!pmuOk) { Serial.println("AXP2101 no encontrado"); return; }
  pmu.setPowerKeyPressOffTime(XPOWERS_POWEROFF_10S);  // que no se apague por un toque largo accidental
  pmu.disableTSPinMeasure();                           // sin termistor: si no, puede negarse a cargar la batería
  pmu.setChargeTargetVoltage(XPOWERS_AXP2101_CHG_VOL_4V2);
  pmu.setChargerConstantCurr(XPOWERS_AXP2101_CHG_CUR_500MA);
  pmu.setSysPowerDownVoltage(3000);
  pmu.enableBattDetection(); pmu.enableBattVoltageMeasure(); pmu.enableVbusVoltageMeasure();
  Serial.printf("PMU ok  encendido=0x%02X  apagado_anterior=0x%02X  bat=%d%%\n", pwrOn, pwrOff, pmu.getBatteryPercent());
}

void energiaUpdate(uint32_t now) {
  static uint32_t t, sinUsb;
  if (!pmuOk || !pmuLeido || otaTotal || now - t < 1000) return;
  t = now;
  static int8_t usbAntes = -1;  // al conectarlo "come" energía feliz; al desconectarlo se sorprende (idea de Lumo)
  bool usb = pmuUsb;   // lo leyó la tarea del I2C (el loop no toca el bus)
  if (usbAntes >= 0 && usb != usbAntes && modo == NORMAL && !asis && !hayMusica) { despertar(now); reac(usb ? caras::AMOR : caras::SORPRESA); }
  usbAntes = usb;
  static bool usbVisto = false;  // si lo prendieron con batería sin USB (pruebas en la oficina), no se apaga por eso
  if (usb) usbVisto = true;
  if (usb || !pmuPila) { sinUsb = 0; return; }
  static uint32_t avisoBat = 0;
  // El porcentaje del chip no es de fiar (recién desconectado marcaba <5 % y se apagaba a los 3 s con la pila buena):
  // se mira el voltaje de la pila. 0 = todavía no hay medida.
  uint16_t mv = pmuMv;
  if (mv > 0 && mv < BAT_AVISO_MV && !hayMusica && (!avisoBat || now - avisoBat > 600000)) { avisoBat = now; reac(caras::BATERIA); }
  if (!sinUsb) sinUsb = now;
  static uint8_t bajas = 0;                       // segundos seguidos con la pila por debajo del mínimo (un bajón al sonar el parlante no cuenta)
  bajas = mv > 0 && mv < BAT_VACIA_MV ? bajas + 1 : 0;
  bool vacia = bajas >= 10;
  if (vacia || (apagarConCarro && usbVisto && now - sinUsb > APAGAR_SIN_USB_SEG * 1000UL)) {   // se apagó el carro: se despide y se apaga
    // Se apaga del todo para cuidar la batería; el AXP2101 lo vuelve a prender al conectar el USB (o con el botón PWR).
    emoBase = SUENO; setEmo(SUENO, 0); sonar(S_SUENO);
    for (uint32_t t0 = millis(); millis() - t0 < 2500;) { animar(millis()); pintar(millis()); delay(30); }
    brilloPanel(0);
    pmu.shutdown();
  }
}

void guardar() {
  prefs.putUChar("rot", rotacion); prefs.putUChar("vol", volumen); prefs.putBool("son", sonidoOn); prefs.putBool("mus", musicaOn); prefs.putBool(IPHONE ? "mci" : "mc", musicaCel); prefs.putUChar("tam", tamCara); prefs.putBool("carro", apagarConCarro); prefs.putBool("lab", labios); prefs.putBool("hib", hibrido); prefs.putUChar("gir", giro175); prefs.putBool("bmic", bocaMic); prefs.putUInt("ojos", colorOjos);
  prefs.putFloat("uv", umbralVoz); prefs.putFloat("gb", ganBoca); prefs.putFloat("sk", sensK); prefs.putUChar("mg", micGan); prefs.putUChar("wkg", ganVoz); prefs.putChar("adl", adelante); prefs.putFloat("fr", umbralFreno);
}

// ---------- Órdenes de la app: "ruta?clave=valor&..." -> texto o JSON ----------
String urlDec(const String &s) {
  String o;
  for (int i = 0; i < s.length(); i++) {
    char c = s[i];
    if (c == '+') o += ' ';
    else if (c == '%' && i + 2 < s.length()) { o += char(strtol(s.substring(i + 1, i + 3).c_str(), nullptr, 16)); i += 2; }
    else o += c;
  }
  return o;
}

String atender(const String &ruta, const Params &p, int &cod) {
  cod = 200;
  if (otaTotal && !ruta.startsWith("/ota")) { cod = 409; return "actualizando"; }  // durante la actualización no se toca nada
  if (ruta == "/r") {  // una reacción de caricatura por su nombre (saludo, frenazo, amor, lluvia...)
    String n = p.get("n");
    for (int i = 1; i < caras::N_REAC; i++) if (n == caras::NOMBRE_REAC[i]) {
      despertar(millis());
      if (p.get("q") == "1") caras::reaccion(caras::Reac(i)); else reac(caras::Reac(i));   // q=1: sin sonido (el modo mapa manda muchas)
      caras::mostrarGiro(p.get("f").toInt());
      caras::mostrarCalle(p.get("t").c_str());   // la calle del giro, si viene
      if (n.startsWith("maps_")) caras::mostrarDestino(p.get("d").length() ? p.get("d").toInt() : -1, p.get("h").c_str());   // a cuánto está el destino y la hora de llegada, si Maps las dio
      if (p.get("m").length()) caras::mostrarGrados(p.get("m").toInt(), fmaxf(caras::duracion(caras::Reac(i)), 4), true);   // la altitud en metros, 4 s para alcanzar a leerla
      return "ok";
    }
    cod = 400; return "reaccion desconocida";
  }
  if (ruta == "/e") {
    String n = p.get("n");
    for (int i = 0; i < N_EMO; i++) if (n == EMO_NOM[i]) { despertar(millis()); emoBase = NEUTRAL; demoHasta = 0; setEmo(Emo(i), 5000); emoForzada = true; return "ok"; }
    cod = 400; return "emocion desconocida";
  }
  if (ruta == "/evento") { despertar(millis()); evento(p.get("tipo")); return "ok"; }
  if (ruta == "/sonar") {
    String n = p.get("n");
    for (auto &s : SONIDOS) if (n == s.n) { sonar(s.s); return "ok"; }
    cod = 400; return "sonido desconocido";
  }
  if (ruta == "/asistente") {  // el celular avisa en qué va Gemini: escucha, habla o fin
    String e = p.get("estado");
    if (e == "escucha") ponerAsistente(ESCUCHA, 15000);
    else if (e == "habla") ponerAsistente(HABLA, 60000);
    else ponerAsistente(NO_ASIS, 0);
    return "ok";
  }
  if (ruta == "/demo") {  // probar sin música; r = un baile (jazz, dj, piano...)
    despertar(millis()); emoHasta = 0; demo(p.get("t") != "baile");
    ritmoFijo = -1;
    for (int i = 0; i < caras::N_RITMO; i++) if (p.get("r") == caras::NOMBRE_RITMO[i]) ritmoFijo = i;
    return "ok";
  }
  if (ruta == "/mapa") {   // mini mapa: el celular manda las calles de alrededor (por partes) y, cada segundo, dónde va el carro
    if (p.has("w")) caras::mapaVias(p.get("w").c_str(), p.get("n") == "1", p.get("f") == "1");
    if (p.has("g")) caras::mapaVias(p.get("g").c_str(), false, false);   // agua, ríos y parques (el Cubi viejo no los conoce y los ignora)
    if (p.has("v")) caras::mapaVista(p.get("v") == "1");
    if (p.has("k")) caras::mapaVel(p.get("k").toInt());
    if (p.has("d")) caras::mapaDia(p.get("d") == "1");
    if (p.has("x")) caras::mapaPos(p.get("x").toFloat(), p.get("y").toFloat(), p.get("r").toFloat());
    return "ok";
  }
  if (ruta == "/pum") { despertar(millis()); caras::cuentaPum(); sonar(S_CUENTA); return "ok"; }   // 3, 2, 1, ¡pum! y risa
  if (ruta == "/musica") {  // el celular avisa play o pausa (con play baila de una) y, por la letra, si el artista canta
    if (p.has("let")) caras::mostrarLetra(p.get("let").c_str());
    if (p.has("tit")) caras::mostrarCancion(p.get("tit").c_str(), p.get("art").c_str());
    if (p.has("play")) { celPlay = p.get("play") == "1"; if (!celPlay) { estilo = NADA; celVozHasta = 0; } }
    if (p.has("voz")) { celVoz = p.get("voz") == "1"; celVozHasta = millis() + 6000; }
    if (p.has("s")) {   // empezó una línea: s = sus vocales, d = cuánto dura cantarla, o = cuánto lleva, c = es del coro
      strlcpy(silabas, p.get("s").c_str(), sizeof silabas); nSil = strlen(silabas);
      silDur = max(1L, p.get("d").toInt()); silT0 = millis() - p.get("o").toInt(); coro = p.get("c") == "1";
    }
    if (p.has("video")) celVideo = p.get("video") == "1";
    if (p.has("ritmo")) { celRitmo = -1; for (int i = 0; i < caras::N_RITMO; i++) if (p.get("ritmo") == caras::NOMBRE_RITMO[i]) celRitmo = i; }
    if (p.has("play") && !celPlay) celRitmo = -1;
    return "ok";
  }
  if (ruta == "/clima") {  // el celular cuenta el clima (cada 20 min): reacciona cuando cambia
    int t = p.get("t").toInt(); String e = p.get("e"); bool dia = p.get("d") == "1";
    caras::mapaClima(e == "tormenta" ? 4 : e == "lluvia" ? 3 : e == "nieve" ? 5 : e == "nubes" || e == "niebla" ? 2 : dia ? 0 : 1, t);   // el Cubi del clima del mapa
    caras::Reac r = caras::NINGUNA;
    if (e == "lluvia" || e == "tormenta") r = caras::LLUVIA;
    else if (e == "nieve" || t <= 12) r = caras::FRIO;
    else if (t >= 30) r = caras::CALOR;
    else if (e == "despejado" && dia) r = caras::SOL;
    static caras::Reac antes = caras::N_REAC;
    if (p.get("ver") == "1") {                     // se lo preguntaron a Cubi: animación del clima y los grados en pantalla
      despertar(millis());
      if (r == caras::NINGUNA) r = caras::CURIOSA;  // nublado y templado: se asoma a mirar
      reac(r); caras::mostrarGrados(t, caras::duracion(r));
    } else {
      // solito: si empezó a llover o cambió el cielo, o la temperatura subió o bajó 3 grados desde la última vez que
      // reaccionó, hace la animación y muestra los grados (así se entiende por qué, también con música)
      static int tRef = -100;
      caras::Reac q = caras::NINGUNA;
      if ((r != antes || r == caras::LLUVIA) && r != caras::NINGUNA) q = r;   // mientras llueva, cada vez
      else if (tRef > -100 && t - tRef >= 3) q = caras::CALOR;
      else if (tRef > -100 && tRef - t >= 3) q = caras::FRIO;
      if (tRef == -100) tRef = t;
      if (q != caras::NINGUNA && modo == NORMAL && !asis && caras::reaccionActual() == caras::NINGUNA) {
        despertar(millis()); reac(q); caras::mostrarGrados(t, caras::duracion(q)); tRef = t;
      }
    }
    antes = r; climaT = t; climaE = e;
    return "ok";
  }
  if (ruta == "/brillo") { despertar(millis()); brillo = constrain(p.get("v").toInt(), 0, 255); brilloPanel(brillo); return "ok"; }
  if (ruta == "/ajuste") {
    if (p.has("vol")) { volumen = constrain(p.get("vol").toInt(), 0, 100); if (es) es8311_voice_volume_set(es, volumen, NULL); sonar(S_WHATSAPP); }
    if (p.has("son")) sonidoOn = p.get("son") == "1";
    if (p.has("reloj")) caras::reloj(p.get("reloj").toInt());
    if (p.has("carro")) apagarConCarro = p.get("carro") == "1";
    if (p.has("lab")) labios = p.get("lab") == "1";
    if (p.has("hib")) hibrido = p.get("hib") == "1";
    if (p.has("bm")) bocaMic = p.get("bm") == "1";
    if (p.has("ojos")) ponerColor(strtoul(p.get("ojos").c_str(), nullptr, 16) & 0xFFFFFF);
    if (p.has("tam")) { tamCara = constrain(p.get("tam").toInt(), 50, 150); caras::tamano(tamCara / 100.f); dib::todo(); }
    if (p.has("mus")) musicaOn = p.get("mus") == "1";
    if (p.has("mc")) musicaCel = p.get("mc") == "1";
    if (p.has("fr")) umbralFreno = constrain(p.get("fr").toFloat(), 0.15f, 0.9f);
    if (p.has("adl")) adelante = -adelante;  // al frenar se pone feliz: se invierte
    if (p.has("gir")) { xSemaphoreTake(pantallaLibre, portMAX_DELAY); giro175 = p.get("gir").toInt() & 3; dib::todo(); xSemaphoreGive(pantallaLibre); }   // girar la redonda de a 90°
    if (p.has("rot")) { rotacion = rotacion == 3 ? 1 : 3; xSemaphoreTake(pantallaLibre, portMAX_DELAY); cv->setRotation(rotacion); memset(memorias[0], 0, dib::RW * dib::RH * 2); memset(memorias[1], 0, dib::RW * dib::RH * 2); dib::todo(); xSemaphoreGive(pantallaLibre); }
    if (p.has("uv")) umbralVoz = constrain(p.get("uv").toFloat(), 0.05f, 0.95f);
    if (p.has("gb")) ganBoca = constrain(p.get("gb").toFloat(), 0.3f, 3.f);
    if (p.has("sk")) sensK = constrain(p.get("sk").toFloat(), 1.3f, 8.f);
    if (p.has("paq")) { caras::paquete(p.get("paq").toInt()); prefs.putUChar("paq", p.get("paq").toInt()); dib::todo(); }
    if (p.has("wkg")) ganVoz = constrain(p.get("wkg").toInt(), 0, 6);   // sensibilidad de "Hi Lili" (0 = no oye su nombre)
    if (p.has("mg")) { micGan = constrain(p.get("mg").toInt(), 0, 7); if (es) es8311_microphone_gain_set(es, (es8311_mic_gain_t)micGan); if (placa175) es7210Gan(); }
    guardar(); return "ok";
  }
  if (ruta == "/estado") {
    int bat = pmuOk && pmuPila ? pmuPct : -1;
    return String("{\"emo\":\"") + EMO_NOM[emo] + "\",\"modo\":" + modo + ",\"estado\":" + estado +
      ",\"estilo\":\"" + EST_NOM[estilo] + "\",\"bpm\":" + int(aBpm) + ",\"bat\":" + bat + ",\"usb\":" + (pmuOk && pmuUsb ? 1 : 0) +
      ",\"carga\":" + (pmuOk && pmuCarga ? 1 : 0) + ",\"vol\":" + volumen + ",\"son\":" + sonidoOn + ",\"mus\":" + musicaOn + ",\"mc\":" + musicaCel + ",\"tam\":" + tamCara + ",\"carro\":" + apagarConCarro + ",\"lab\":" + labios + ",\"hib\":" + hibrido + ",\"gir\":" + giro175 + ",\"bm\":" + bocaMic + ",\"ojos\":" + colorOjos +
      ",\"bri\":" + brillo + ",\"ver\":\"" VERSION "\"" + ",\"uv\":" + String(umbralVoz, 2) + ",\"gb\":" + String(ganBoca, 2) +
      ",\"sk\":" + String(sensK, 1) + ",\"mg\":" + micGan + ",\"adl\":" + int(adelante) + ",\"fr\":" + String(umbralFreno, 2) + ",\"curvas\":" + int(pesoIzq) + ",\"wk\":" + int(vozEstado) + ",\"wkg\":" + ganVoz + ",\"wkus\":" + vozUs + ",\"fw\":" + VERSION_FW +
      ",\"cps\":" + String(1000000UL / max((uint32_t)33000, frameUs)) + ",\"paq\":" + String(caras::paqueteAhora()) + "}";  // cuadros por segundo del último cuadro
  }
  if (ruta == "/audio") {  // en vivo, para ver y calibrar el canto desde la app
    char b[420];
    snprintf(b, sizeof b, "{\"estado\":%u,\"estilo\":\"%s\",\"bpm\":%.0f,\"nivel\":%.2f,\"voz\":%.2f,\"canta\":%d,\"boca\":%.2f,\"ancho\":%.2f,"
      "\"abre\":%.2f,\"bajo\":%.2f,\"rms\":%.0f,\"piso\":%.0f,\"golpes\":%lu,\"reg\":%.2f,\"ins\":\"%s\",\"ruido\":%.2f,\"gps\":%.1f,\"emo\":%.2f}",
      estado, EST_NOM[estilo], aBpm, aNivel, aVoz, cantando ? 1 : 0, bocaV, aAncho, aAbre, aBajoP, aRms, aPiso, (unsigned long)beatCnt, aReg,
      instrumentoOido >= 0 ? caras::NOMBRE_RITMO[instrumentoOido] : "", aInsF, aInsO, emocion);
    return b;
  }
  // Actualización por Bluetooth: inicio (tamaño y MD5), los datos llegan por la característica OTA, y fin (verifica y reinicia).
  if (ruta == "/ota/inicio") {
    uint32_t tam = p.get("tam").toInt();
    if (tam < 100000 || !Update.begin(tam)) { cod = 400; return String("no se puede actualizar: ") + Update.errorString(); }
    if (p.has("md5")) Update.setMD5(p.get("md5").c_str());
    otaHecho = 0; otaError = false; otaTotal = tam;
    return "ok";
  }
  if (ruta == "/ota/fin") {
    uint32_t tam = otaTotal, hecho = otaHecho;
    otaTotal = 0;
    if (otaError || hecho != tam) { Update.abort(); cod = 400; return String("llegaron ") + hecho + " de " + tam + " bytes"; }
    if (!Update.end()) { cod = 400; return String("el archivo no pasó la verificación: ") + Update.errorString(); }
    reinicioEn = millis() + 1500;  // da tiempo de mandar la respuesta
    return "ok";
  }
  if (ruta == "/ota/cancelar") { if (otaTotal) { otaTotal = 0; Update.abort(); } return "ok"; }
  cod = 404; return "no existe";
}

// ---------- Bluetooth (BLE): la app se conecta sin quitarle el internet al celular ----------
// Estilo "UART de Nordic": la app escribe "id|ruta?args" en RX y el robot responde "id|respuesta\n" por TX (en pedazos).
// La característica OTA recibe el firmware en pedazos, cada uno con confirmación (no se pierde ninguno).
#define BLE_SRV "6e400001-b5a3-f393-e0a9-e50e24dcca9e"
#define BLE_RX  "6e400002-b5a3-f393-e0a9-e50e24dcca9e"
#define BLE_TX  "6e400003-b5a3-f393-e0a9-e50e24dcca9e"
#define BLE_OTA "6e400004-b5a3-f393-e0a9-e50e24dcca9e"
struct OrdenBle { char t[240]; };
QueueHandle_t bleCola;
BLECharacteristic *bleTx;
volatile bool bleOn = false;

class BleRx : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic *c) override {  // corre en la tarea del Bluetooth: solo encola, loop() atiende
    OrdenBle o{}; String v = c->getValue();
    strlcpy(o.t, v.c_str(), sizeof o.t);
    xQueueSend(bleCola, &o, 0);
  }
};
class BleOta : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic *c) override {  // escribe directo en la memoria: llegan en orden, uno por uno
    if (!otaTotal || otaError) return;
    size_t n = c->getLength();
    if (Update.write(c->getData(), n) != n) otaError = true;
    otaHecho += n;
  }
};
static int bleN = 0;
class BleSrv : public BLEServerCallbacks {
  // pueden estar el celular y el panel del PC a la vez: se sigue anunciando y se cuentan las conexiones
#if IPHONE
  void onConnect(BLEServer *s) override { bleN++; bleOn = true; }   // un solo iPhone: conectado, deja de anunciarse
  void onConnect(BLEServer *, ble_gap_conn_desc *d) override { iph::entra(d->conn_handle); }
  void onDisconnect(BLEServer *, ble_gap_conn_desc *d) override { iph::sale(d->conn_handle); }
#else
  void onConnect(BLEServer *s) override { bleN++; bleOn = true; s->startAdvertising(); }
#endif
  void onDisconnect(BLEServer *s) override {
    bleOn = --bleN > 0;
    if (otaTotal) { otaTotal = 0; Update.abort(); }  // se cortó a mitad: sigue con la versión que tenía
    s->startAdvertising();
  }
};

void bleInit() {
  bleCola = xQueueCreate(8, sizeof(OrdenBle));
  BLEDevice::init(NOMBRE_BLE);
  BLEDevice::setMTU(247);
  BLEServer *s = BLEDevice::createServer();
  s->setCallbacks(new BleSrv());
  BLEService *sv = s->createService(BLE_SRV);
  BLECharacteristic *rx = sv->createCharacteristic(BLE_RX, BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_NR);
  rx->setCallbacks(new BleRx());
  bleTx = sv->createCharacteristic(BLE_TX, BLECharacteristic::PROPERTY_NOTIFY);
  bleTx->addDescriptor(new BLE2902());
  BLECharacteristic *ota = sv->createCharacteristic(BLE_OTA, BLECharacteristic::PROPERTY_WRITE);
  ota->setCallbacks(new BleOta());
  sv->start();
  BLEAdvertising *a = BLEDevice::getAdvertising();
#if IPHONE
  iph::iniciar(s);
#else
  a->addServiceUUID(BLE_SRV);
  a->setScanResponse(true);
#endif
  BLEDevice::startAdvertising();
  Serial.printf("BLE listo: %s  %s\n", NOMBRE_BLE, BLEDevice::getAddress().toString().c_str());
}

// Aviso que Cubi le manda al celular sin que se lo pidan: "ev|nombre"
void bleEvento(const char *nombre) {
  if (!bleOn) return;
  String m = String("ev|") + nombre + "\n";
  bleTx->setValue((uint8_t *)m.c_str(), m.length());
  bleTx->notify();
}

// Doble toque o "Hola Cubi": cara de escuchar y le pide al celular que abra el asistente
void llamarAsistente() {
  despertar(millis());
#if IPHONE
  if (!iph::pedir(iph::P_SIRI)) { reac(caras::SALUDO); return; }   // sin iPhone, solo saluda
  ponerAsistente(ESCUCHA, 8000); sonar(S_ESCUCHA); return;
#endif
  ponerAsistente(ESCUCHA, 15000);
  sonar(S_ESCUCHA);
  bleEvento("asistente");
}

// lo que frena al loop (sale en el "t" del cable): el peor hueco entre cuadros, y cuánto se llevan las órdenes del celular
uint32_t mxHueco = 0, mxBle = 0, nBle = 0, nLento = 0, mxToque = 0, mxEnergia = 0, mxImu = 0; String rutaLenta;
void bleAtender() {
  OrdenBle o;
  while (xQueueReceive(bleCola, &o, 0)) {
    const uint32_t b0 = micros(); nBle++;
    String t = o.t;
    int bar = t.indexOf('|'), q = t.indexOf('?');
    String id = t.substring(0, bar), ruta = q < 0 ? t.substring(bar + 1) : t.substring(bar + 1, q);
    Params p;
    if (q >= 0) {
      String qs = t.substring(q + 1);
      while (qs.length()) {
        int amp = qs.indexOf('&');
        String par = amp < 0 ? qs : qs.substring(0, amp);
        int eq = par.indexOf('=');
        p.add(urlDec(eq < 0 ? par : par.substring(0, eq)), eq < 0 ? String() : urlDec(par.substring(eq + 1)));
        qs = amp < 0 ? String() : qs.substring(amp + 1);
      }
    }
    int cod; String r = atender(ruta, p, cod);
    String msg = id + "|" + (cod == 200 ? "" : "!") + r + "\n";
    for (int i = 0; bleOn && i < msg.length(); i += 180) {
      String parte = msg.substring(i, i + 180);
      bleTx->setValue((uint8_t *)parte.c_str(), parte.length());
      bleTx->notify();
      delay(4);
    }
    const uint32_t bu = micros() - b0;
    if (bu > 30000) nLento++;
    if (bu > mxBle) { mxBle = bu; rutaLenta = ruta; }
  }
}

#if IPHONE
// Lo que va contando el iPhone (iphone.h): aquí se vuelve cara, sonido y letrero
void iphoneAtender(uint32_t now) {
  static iph::Suceso s; static char tit[96] = "", maniobra[260] = ""; static uint32_t saludo = 0; static bool avisoPila = false;
  while (xQueueReceive(iph::sucesos, &s, 0)) {
    if (s.t != iph::HORA && s.t != iph::PILA) despertar(now);
    switch (s.t) {
      case iph::CONECTO: {
        if (saludo && now - saludo < 600000) break;                  // si se cae y vuelve, no saluda otra vez
        saludo = now; const int h = iph::minutos() / 60;
        iph::letrero("iPhone conectado", iph::minutos() < 0 ? "Hola" : h >= 5 && h < 12 ? "Buenos días" : h >= 12 && h < 19 ? "Buenas tardes" : "Buenas noches", 5000); reac(caras::SALUDO); break;
      }
      case iph::SE_FUE:
        celPlay = celVideo = false; celRitmo = -1; estilo = NADA; tit[0] = maniobra[0] = 0; caras::mostrarCancion("", "");
        if (modo != NORMAL) { setModo(NORMAL, 0); iph::lHasta = 0; }
        break;
      case iph::HORA: caras::reloj(s.n); break;
      case iph::PILA:
        if (s.n > 20) avisoPila = false;
        else if (s.n <= 15 && !avisoPila) { avisoPila = true; char b[32]; snprintf(b, sizeof b, "iPhone al %d%%", s.n); iph::letrero(b, "Ponlo a cargar", 6000); reac(caras::BATERIA); }
        break;
      case iph::SUENA: celPlay = s.n == 1; celVideo = s.n == 2; if (!celPlay) { if (musicaCel) estilo = NADA; celRitmo = -1; } break;
      case iph::CANCION:
        if (!celPlay) break;
        celRitmo = iph::ritmoDe(s.b);
        if (!strcmp(tit, s.a)) break;
        strlcpy(tit, s.a, sizeof tit); caras::mostrarCancion(s.a, s.b);
        if (s.a[0] && modo == NORMAL) iph::letrero(s.a, s.b, 6000);
        break;
      case iph::LLAMA: evento("llamada"); iph::letrero(s.a[0] ? s.a : "Llamada", "Desliza: derecha contesta, izquierda cuelga", 60000, true); break;
      case iph::LLAMA_FIN: iph::lHasta = 0; if (s.n) evento("colgar"); else if (modo == RING) { setModo(NORMAL, 0); caras::reaccion(caras::RISA); } break;
      case iph::EN_LLAMADA: iph::lHasta = 0; evento("encurso"); break;
      case iph::MENSAJE: {
        if (modo == RING || modo == ENLLAMADA) break;
        const String app = iph::llano(s.app);
        if (app.indexOf("whatsapp") >= 0) evento("whatsapp");
        else if (s.n == 2 || s.n == 5 || iph::tiene(app, {"mobilesms", "telegram", "messenger", "instagram", "mobilecal", "reminders"})) reac(caras::CURIOSA);   // 2 llamada perdida, 5 agenda
        else break;                                                  // correo, noticias, juegos: ni se entera
        iph::letrero(s.a, s.b, app.indexOf("whatsapp") >= 0 ? 6000 : 7000, app.indexOf("whatsapp") >= 0); break;
      }
      case iph::MAPA: {
        char m[260]; snprintf(m, sizeof m, "%s %s", s.a, s.b);
        if (!strcmp(m, maniobra) || modo == RING) break;             // el mismo aviso repetido
        strlcpy(maniobra, m, sizeof maniobra);
        const int g = iph::giroDe(iph::llano(m)); if (!g) break;
        const int metros = iph::metrosDe(iph::llano(m)); char calle[22]; iph::calleDe(m, calle, sizeof calle);
        if (!calle[0] && metros < 0) iph::limpiar(calle, sizeof calle, s.a);
        caras::mostrarGiro(0); caras::mostrarCalle(calle); caras::mostrarDestino(-1, "");
        reac(g == 1 ? caras::MAPS_IZQ : g == 2 ? caras::MAPS_DER : g == 3 ? caras::MAPS_RECTO : caras::LLEGAMOS);
        if (g < 4 && metros >= 0) caras::mostrarGrados(metros, caras::duracion(caras::reaccionActual()), true);   // en la tarjeta del giro, como con la app
        break;
      }
    }
  }
}
#endif

// ---------- Depuración por el cable USB ----------
// c = captura de pantalla (FB + ancho, alto + RGB565 crudo), 0..8 = emoción, s = simular canto, m = simular baile, t = tiempo por cuadro
// "b" por el cable: dibuja lo mismo en la memoria lenta (PSRAM) y en la rápida (interna) y dice cuánto tarda cada una.
// Es para decidir si vale la pena dibujar por pedazos en la memoria rápida. Usa las primeras 60 columnas de la pantalla.
void banco() {
  Serial.printf("interna libre %u, bloque mayor %u, CPU %lu MHz\n", (unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL), (unsigned)heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL), (unsigned long)getCpuFrequencyMhz());
  uint16_t *rap = (uint16_t *)heap_caps_malloc((size_t)50 * dib::RW * 2, MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT);
  if (!rap) { Serial.println("no cabe en la interna"); return; }
  xSemaphoreTake(pantallaLibre, portMAX_DELAY);
  uint32_t t[10] = {0};
  caras::banco(memorias[dib::cual], rap, t);
  free(rap); dib::todo();
  xSemaphoreGive(pantallaLibre);
  Serial.printf("LENTA : relleno %lu, opaca %lu, transparente %lu, brillo %lu us\n", (unsigned long)t[0], (unsigned long)t[1], (unsigned long)t[2], (unsigned long)t[3]);
  Serial.printf("RAPIDA: relleno %lu, opaca %lu, transparente %lu, brillo %lu us\n", (unsigned long)t[4], (unsigned long)t[5], (unsigned long)t[6], (unsigned long)t[7]);
  Serial.printf("100k sqrtf: %lu us; 100k distancias a caja: %lu us\n", (unsigned long)t[8], (unsigned long)t[9]);
}

void serialDebug() {
  while (Serial.available()) {
    char ch = Serial.read();
    if (ch == 'c') {
      uint16_t dim[2] = { (uint16_t)dib::RW, (uint16_t)dib::RH };
      Serial.write("FB"); Serial.write((uint8_t *)dim, 4); Serial.write((uint8_t *)memorias[dib::cual ^ 1], dib::RW * dib::RH * 2); Serial.flush();
    } else if (ch >= '0' && ch <= '8') { emoBase = NEUTRAL; demoHasta = 0; setEmo(Emo(ch - '0'), 8000); emoForzada = true; }
    else if (ch == 's' || ch == 'm') { emoHasta = 0; demo(ch == 's'); }
    else if (ch == 'p') envioPausa = !envioPausa;
    else if (ch == 'b') banco();
#if IPHONE
    else if (ch == 'L') iph::cajaVer();       // lo que anotó en el carro
    else if (ch == 'X') { iph::cajaBorrar(); Serial.println("caja borrada"); }
    else if (ch == 'i') iph::probar();
    else if (strchr("CVWREFGH", ch)) iph::simular(ch);
    else if (ch == 'M') Serial.printf("musica=%s oye=%d baila=%d play=%d nivel=%.0f piso=%.0f bpm=%.0f parejo=%.2f\n", musicaCel ? "iphone" : "mic", (int)estilo, (int)est, celPlay, (float)aRms, (float)aPiso, (float)aBpm, (float)aReg);
    else if (ch == 'P') { panelAbierto = true; panelHasta = millis() + 15000; }
#endif
    else if (ch == 't') Serial.printf("cuadro %lu us (animar %lu, dibujar %lu, flush %lu)  ble=%d\n", (unsigned long)frameUs,
      (unsigned long)tAnim, (unsigned long)tDib, (unsigned long)tFlush, (int)bleOn),
      Serial.printf("  envio %lu us (%lu px, max %lu)\n", (unsigned long)envioUs, (unsigned long)envioPx, (unsigned long)envioMax), Serial.printf("  borra %lu  cara %lu (detras %lu ojos %lu boca %lu delante %lu manos %lu brillos %lu)\n", (unsigned long)tBorra, (unsigned long)tCara,
        (unsigned long)caras::prof[0], (unsigned long)caras::prof[1], (unsigned long)caras::prof[2], (unsigned long)caras::prof[3], (unsigned long)caras::prof[4], (unsigned long)caras::prof[5]), envioMax = 0,
      Serial.printf("  hueco max %lu ms | ble %lu ordenes, max %lu us (%s), %lu lentas | toque %lu energia %lu imu %lu us\n", (unsigned long)mxHueco,
        (unsigned long)nBle, (unsigned long)mxBle, rutaLenta.c_str(), (unsigned long)nLento, (unsigned long)mxToque, (unsigned long)mxEnergia, (unsigned long)mxImu),
      Serial.printf("  peor %lu us: borra %lu cara %lu espera %lu px %lu | detras %lu ojos %lu boca %lu delante %lu manos %lu brillos %lu\n",
        (unsigned long)peor[0], (unsigned long)peor[1], (unsigned long)peor[2], (unsigned long)peor[3], (unsigned long)peor[4], (unsigned long)peor[5],
        (unsigned long)peor[6], (unsigned long)peor[7], (unsigned long)peor[8], (unsigned long)peor[9], (unsigned long)peor[10]),
      memset(peor, 0, sizeof(peor)),
      mxHueco = mxBle = nBle = nLento = mxToque = mxEnergia = mxImu = 0;
  }
}

// ---------- Setup / loop ----------
void setup() {
  Serial.begin(115200);
  Wire.begin(P_SDA, P_SCL, 400000);
  Wire.setTimeOut(25);   // si un chip no contesta, que el bus no espere más (todo lo de este bus responde en <2 ms)
  energiaInit();
  prefs.begin("robot");
  rotacion = prefs.getUChar("rot", ROTACION_INICIAL); volumen = prefs.getUChar("vol", VOLUMEN_INICIAL);
  sonidoOn = prefs.getBool("son", true); musicaOn = prefs.getBool("mus", true); musicaCel = prefs.getBool(IPHONE ? "mci" : "mc", !IPHONE);
  tamCara = prefs.getUChar("tam", 120); caras::tamano(tamCara / 100.f);
  apagarConCarro = prefs.getBool("carro", true);
  labios = prefs.getBool("lab", true); hibrido = prefs.getBool("hib", false); giro175 = prefs.getUChar("gir", 0) & 3; bocaMic = prefs.getBool("bmic", true); ponerColor(prefs.getUInt("ojos", 0xFFFFFF));
  caras::paquete(IPHONE ? caras::MINIMALISTA : prefs.getUChar("paq", caras::MINIMALISTA));   // la del iPhone es siempre Gigi, la de los ojos
  umbralVoz = prefs.getFloat("uv", UMBRAL_VOZ); ganBoca = prefs.getFloat("gb", GANANCIA_BOCA);
  sensK = prefs.getFloat("sk", SONIDO_K); micGan = prefs.getUChar("mg", GANANCIA_MIC); ganVoz = prefs.getUChar("wkg", GANANCIA_DESPERTAR); adelante = prefs.getChar("adl", ADELANTE_SIGNO); umbralFreno = UMBRAL_FRENO;
  izqAcum = { prefs.getFloat("izx", 0), prefs.getFloat("izy", 0), prefs.getFloat("izz", 0) }; pesoGuardado = pesoIzq = prefs.getFloat("izp", 0);
  // la app ya no tiene estos ajustes de prueba: vuelven a los de fábrica (la boca, el brillo y el volumen sí se guardan)
  sensK = SONIDO_K; micGan = GANANCIA_MIC;

  // Reset de pantalla y táctil por el expansor TCA9554 (pines 0..2), misma secuencia que el firmware de fábrica V2.
  // Con pulsos cortos (20 ms) el panel puede quedar trabado tras regrabar: ver github.com/waveshareteam/ESP32-S3-Touch-AMOLED-1.8/issues/12
  placa175 = i2cHay(0x40) || i2cHay(0x5A);   // los micrófonos (ES7210) o el táctil (CST9217): solo los tiene la redonda
  int pant = 2;
  if (placa175) {
    tactil175.setPins(40, 11);
    if (tactil175.begin(Wire, 0x5A)) tpAddr = 0x5A;
    pinMode(11, INPUT_PULLUP);   // su aviso de "hay toque" (ver touchUpdate)
    dib::redonda();
  } else {
    i2cW(TCA9554, 0x01, 0x07); i2cW(TCA9554, 0x03, 0xF8); delay(100);
    i2cW(TCA9554, 0x01, 0x00); delay(300);
    i2cW(TCA9554, 0x01, 0x07); delay(100);
    if (i2cHay(0x38)) tpAddr = 0x38; else if (i2cHay(0x15)) tpAddr = 0x15;
    pant = PANTALLA ? PANTALLA : (tpAddr == 0x15 ? 2 : 1);
  }
  Serial.printf("Gigi v" VERSION "  placa=%s  tactil=0x%02X  pantalla=%s\n", placa175 ? "1.75 redonda" : "1.8", tpAddr, pant == 2 ? "CO5300" : "SH8601");

  bus = new Arduino_ESP32QSPI(P_CS, placa175 ? 38 : P_SCK, P_D0, P_D1, P_D2, P_D3);
  if (placa175) panel = new Arduino_CO5300(bus, 39, 0, 466, 466, 6, 0, 0, 0);   // como lo trae Waveshare (y Mapi)
  else if (pant == 2) panel = new Arduino_CO5300(bus, -1, 0, 368, 448);
  else panel = new Arduino_SH8601(bus, -1, 0, 368, 448);
  cv = new Arduino_Canvas(368, 448, panel, 0, 0, rotacion);
  // la redonda a 80 MHz: a 40 un cuadro de la música (casi todo el círculo) tardaba ~100 ms en llegar y se veía con lag
  if (!cv->begin(placa175 ? 80000000 : GFX_NOT_DEFINED)) Serial.println("ERROR pantalla (sin PSRAM? activa OPI PSRAM)");
  // Borra TODA la memoria del panel: hay una franja fuera de los 368x448 que nunca se dibuja
  // y mostraba basura (la "línea verde" de abajo)
  if (placa175) panel->fillScreen(0);
  else {
    panel->startWrite();
    panel->writeAddrWindow(0, 0, 480, 480);
    bus->writeRepeat(0x0000, 480UL * 480UL);
    panel->endWrite();
  }
  panel->setBrightness(brillo);
  if (!placa175) { cv->fillScreen(0); cv->flush(); }   // en la redonda el lienzo caería corrido (ya se borró arriba)
  const size_t tamMem = dib::RW * dib::RH * 2;
  tmpPanel = (uint16_t *)ps_malloc(tamMem);
  memorias[0] = placa175 ? (uint16_t *)ps_calloc(1, tamMem) : cv->getFramebuffer();   // el lienzo es de 368 x 448: no le cabe la redonda
  memorias[1] = (uint16_t *)ps_malloc(tamMem);
  memset(memorias[1], 0, tamMem);
  colaPantalla = xQueueCreate(1, sizeof(Envio));
  pantallaLibre = xSemaphoreCreateBinary();
  xSemaphoreGive(pantallaLibre);
  // por encima del audio (2): con la misma prioridad se turnaban y un cuadro grande tardaba el doble en llegar
  xTaskCreatePinnedToCore(tareaPantalla, "pantalla", 4096, nullptr, 4, nullptr, 0);
  caras::iniciar(esp_random());

  imuInit();
  colaImu = xQueueCreate(40, sizeof(MuestraImu));   // la tarea va siempre: también lee el táctil y la pila
  xTaskCreatePinnedToCore(tareaImu, "imu", 4096, nullptr, 2, nullptr, 1);
  lastMotion = millis();
  audioInit();
  sonar(S_ARRANQUE);
  bleInit();  // sin WiFi: todo va por Bluetooth y la batería dura mucho más
}

void loop() {
  if (oyoNombre) { oyoNombre = false; if (asis == NO_ASIS && millis() > sordoHasta) { bleEvento("nombre"); llamarAsistente(); } }   // oyó su nombre con su propio micrófono
  uint32_t now = millis();
  serialDebug();
  bleAtender();
#if IPHONE
  iphoneAtender(now);
#endif
  if (rasgosNuevo && bleOn) {   // capturador: el celular lo guarda si está prendido
    rasgosNuevo = false;
    String m = String("rasgos|") + rasgosTxt + "\n";
    bleTx->setValue((uint8_t *)m.c_str(), m.length());
    bleTx->notify();
  }
  if (reinicioEn && now > reinicioEn) ESP.restart();
  { uint32_t a = micros(); imuUpdate(now); uint32_t b = micros(); touchUpdate(now); uint32_t c = micros(); energiaUpdate(now); uint32_t d = micros();
    mxImu = max(mxImu, b - a); mxToque = max(mxToque, c - b); mxEnergia = max(mxEnergia, d - c); }
  // Pantalla apagada tras MINUTOS_APAGAR sin nada; la despierta moverlo, tocarlo, un sonido o que se conecte el celular
  static bool bleAntes = false, pantallaOff = false;
  if (bleOn && !bleAntes) despertar(now);
  bleAntes = bleOn;
  uint32_t oyo = tSonido;
  if (now - oyo < 1000 && oyo > lastMotion) despertar(now);
  bool apagar = now - lastMotion > MINUTOS_APAGAR * 60000UL && modo == NORMAL && !asis && !otaTotal && !reinicioEn;
  if (apagar != pantallaOff) {
    pantallaOff = apagar;
    brilloPanel(apagar ? 0 : brillo);
    if (!apagar) dib::todo();  // al prender se manda la pantalla entera
  }
  if (pantallaOff) return;     // apagada no dibuja (ahorra batería); el audio, el movimiento y el Bluetooth siguen
  // El movimiento se calcula en pasos fijos de 33 ms (las animaciones están afinadas para ese ritmo)
  // y se dibuja lo más seguido que dé la pantalla (~15 cuadros/s): así todo va a la velocidad correcta.
  // ponytail: dibujar + enviar tardan ~65 ms; más cuadros pedirían dibujar en la orientación nativa del panel.
  static uint32_t tSim;
  if (now - tSim >= 33) {
    static uint32_t tUlt = 0;
    if (tUlt && now - tUlt > mxHueco) mxHueco = now - tUlt;
    tUlt = now;
    uint32_t t0 = micros();
    if (now - tSim > 200) tSim = now - 33;  // tras una pausa larga no intenta ponerse al día
    while (now - tSim >= 33) { tSim += 33; animar(tSim); }
    tAnim = micros() - t0;
    pintar(now); tDib = micros() - t0 - tAnim;  // dibuja y manda solo lo que cambió
    frameUs = micros() - t0;
    if (frameUs > peor[0]) {   // el cuadro más lento desde el último "t": en qué se fue
      peor[0] = frameUs; peor[1] = tBorra; peor[2] = tCara; peor[3] = tFlush; peor[4] = envioPx;
      for (int i = 0; i < 6; i++) peor[5 + i] = caras::prof[i];
    }
  }
}
