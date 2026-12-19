// ===== Mapi: la pantalla redonda del mapa, debajo del volante =====
// Placa: Waveshare ESP32-S3-Touch-AMOLED-1.75 (redonda 466x466, CO5300 por QSPI). Siempre muestra el mapa, con la
// estética de la pantalla grande del carro: calles azules, ruta azul y los letreros por la orilla redonda.
// Todo lo manda el celular por Bluetooth (app Cubi): las calles, dónde va el carro, el giro, la pila, el clima y la hora.
// Sin celular queda la hora y lo último que supo.
// La letra (fuente.h) es la de Cubi: la copia el taller de GitHub antes de compilar.
// ponytail: sin táctil ni actualización por Bluetooth todavía (se actualiza por el cable).
// el dibujo es casi todo cuentas con decimales: más rápido que el -Os de Arduino (como las caras de Gigi)
#pragma GCC optimize("O3", "fast-math")
#include <Arduino_GFX_Library.h>
#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLE2902.h>
#include <Wire.h>
#include <Update.h>
#include <functional>
#include "fuente.h"
#include "TouchDrvCSTXXX.hpp"           // el táctil (CST9217), de SensorLib

#if __has_include("version.h")
#include "src/st7701/barra316.h"        // la pantalla de la barra 3.16, con el driver del ejemplo de Waveshare
#include "version.h"                       // lo escribe el taller de GitHub: el número de la versión publicada
#else
#define VERSION_MAPI "sin número"
#endif
static const int P_CS = 12, P_SCK = 38, P_D0 = 4, P_D1 = 5, P_D2 = 6, P_D3 = 7, P_RST = 39, P_SDA = 15, P_SCL = 14;
#define BLE_SRV "6e400101-b5a3-f393-e0a9-e50e24dcca9e"   // distinto al de Cubi: así la app sabe cuál es cuál
#define BLE_RX  "6e400102-b5a3-f393-e0a9-e50e24dcca9e"
#define BLE_TX  "6e400103-b5a3-f393-e0a9-e50e24dcca9e"
#define BLE_OTA "6e400104-b5a3-f393-e0a9-e50e24dcca9e"
#define BLE_IMG "6e400105-b5a3-f393-e0a9-e50e24dcca9e"   // la carátula de la canción, en pedazos

constexpr int D = 466;                     // la pantalla
constexpr float C = D / 2.f;
Arduino_DataBus *bus; Arduino_GFX *panel; Arduino_OLED *oled;   // oled: las AMOLED (redonda y 1.8), que tienen brillo propio
// Mapi también corre en la 1.8 cuadrada (368 x 448): al prender mira si faltan el ES7210 (0x40) y el CST9217 (0x5A), que solo tiene la redonda
// esa placa. Allá cambian el reloj de la pantalla (GPIO11), el reset (por el expansor) y el táctil (FT3168 0x38 o CST816 0x15).
// La imagen redonda de 466 se achica a 368 x 368 y va centrada; para dejarla acostada se gira desde la app (como siempre).
// Allá se dibuja acostada (448 x 368): flecha y datos a la izquierda, mapa a la derecha (pintarCuadrada).
bool placa18 = false; uint8_t tp18 = 0; uint16_t *chico, *chicos[2];
// Y en la barra de 3.16 (Waveshare ESP32-S3-LCD-3.16, 820 x 320 acostada, ST7701 por RGB, sin táctil): el I2C va en 15/7
// (QMI8658 y el reloj PCF85063); se dibuja acostada como la 1.8 (pintarBarra) y se pasa al panel, que es vertical.
bool placa316 = false, pantallaOk = false; void *panel316;
constexpr int MAXP = 820 * 320;            // el cuadro más grande (la barra); la redonda usa 466 x 466 = 217156
// En la cuadrada el cuadro se manda en otra tarea (núcleo 0) mientras se dibuja el siguiente, como en Gigi: mandar los
// 368 x 448 tarda ~55 ms y dibujar ~50, así que uno tras otro iba a ~8 cuadros/s. Dos memorias: mientras una se
// manda, la otra se llena. ponytail: en la redonda sigue uno tras otro (ahí en la 2.0.415 se dañaba la imagen).
QueueHandle_t colaEnvio; SemaphoreHandle_t envioLibre;

constexpr int CH = 368, CHY = (448 - CH) / 2;   // el cuadro achicado y dónde cae en el panel
uint16_t *fb;                              // la memoria del cuadro (en la PSRAM)
int FW = D, FH = D;                        // el cuadro: 466 x 466 en la redonda; 448 x 368 (acostado) en la cuadrada
float mapaCx = C;                          // dónde va el carro de lado a lado en el mapa
float tAhora = 0;

// ---------------------------------------------------------------- dibujo
struct Col { float r, g, b; };
struct V { float x, y, z; };
struct Caja { float x0, y0, x1, y1, rr; };   // un rectángulo de puntas redondas (arriba: Arduino pone las declaraciones al principio)
static const Col BLANCO{255, 255, 255};
static inline float lim(float v, float a, float b) { return v < a ? a : v > b ? b : v; }
static inline uint16_t empacar(float r, float g, float b) {
  int R = (int)lim(r, 0, 255), G = (int)lim(g, 0, 255), B = (int)lim(b, 0, 255);
  return (uint16_t)(((R & 0xF8) << 8) | ((G & 0xFC) << 3) | (B >> 3));
}
int recorteY = 0;   // no se pinta arriba de esta fila (la flecha de la barra se llena de abajo arriba)
static inline void mezclar(int x, int y, const Col &c, float a) {
  if (a <= 0.004f || x < 0 || y < recorteY || x >= FW || y >= FH) return;
  uint16_t &p = fb[y * FW + x];
  if (a >= 0.996f) { p = empacar(c.r, c.g, c.b); return; }
  // en enteros sobre el 5-6-5 (con decimales tardaba ~770 ns por pixel en el ESP32, medido en Gigi)
  const int A = (int)(a * 256), cr = (int)lim(c.r, 0, 255) >> 3, cg = (int)lim(c.g, 0, 255) >> 2, cb = (int)lim(c.b, 0, 255) >> 3;
  int r = p >> 11, g = (p >> 5) & 63, b = p & 31;
  r += ((cr - r) * A) >> 8; g += ((cg - g) * A) >> 8; b += ((cb - b) * A) >> 8;
  p = (uint16_t)((r << 11) | (g << 5) | b);
}
// raíz cuadrada rápida: el ESP32-S3 la hace por software (~380 ns); esta (la de los juegos, con dos vueltas de Newton)
// tiene error < 0,001 % y es varias veces más rápida
static inline float raiz(float x) {
  if (x <= 0) return 0;
  union { float f; uint32_t i; } u{x};
  u.i = 0x5f3759dfu - (u.i >> 1);
  float y = u.f;
  y *= 1.5f - 0.5f * x * y * y;
  y *= 1.5f - 0.5f * x * y * y;
  return x * y;
}
// distancias a figuras (negativo = adentro)
static inline float dCaja(float px, float py, float cx, float cy, float hw, float hh, float r) {
  float qx = fabsf(px - cx) - hw + r, qy = fabsf(py - cy) - hh + r, ax = fmaxf(qx, 0), ay = fmaxf(qy, 0);
  return raiz(ax * ax + ay * ay) + fminf(fmaxf(qx, qy), 0) - r;
}
static inline float dCirculo(float px, float py, float cx, float cy, float r) { return raiz((px - cx) * (px - cx) + (py - cy) * (py - cy)) - r; }
static inline float dSegmento(float px, float py, float ax, float ay, float bx, float by, float r) {
  float pax = px - ax, pay = py - ay, bax = bx - ax, bay = by - ay, h = lim((pax * bax + pay * bay) / (bax * bax + bay * bay + 1e-6f), 0, 1);
  float dx = pax - bax * h, dy = pay - bay * h; return raiz(dx * dx + dy * dy) - r;
}
static float dTriangulo(float px, float py, float ax, float ay, float bx, float by, float cx, float cy) {   // con signo (negativo adentro)
  auto lado = [&](float x0, float y0, float x1, float y1) { float ex = x1 - x0, ey = y1 - y0, wx = px - x0, wy = py - y0, h = lim((wx * ex + wy * ey) / (ex * ex + ey * ey), 0, 1);
    float dx = wx - ex * h, dy = wy - ey * h; return dx * dx + dy * dy; };
  float d = fminf(lado(ax, ay, bx, by), fminf(lado(bx, by, cx, cy), lado(cx, cy, ax, ay)));
  float s1 = (bx - ax) * (py - ay) - (by - ay) * (px - ax), s2 = (cx - bx) * (py - by) - (cy - by) * (px - bx), s3 = (ax - cx) * (py - cy) - (ay - cy) * (px - cx);
  bool dentro = (s1 >= 0 && s2 >= 0 && s3 >= 0) || (s1 <= 0 && s2 <= 0 && s3 <= 0);
  return dentro ? -raiz(d) : raiz(d);
}
// pinta una figura descrita por su distancia, con borde suave; color de arriba a abajo (degradado) y transparencia
template <typename F> void figura(float bx0, float by0, float bx1, float by1, const Col &c0, const Col &c1, float a, F d) {
  int x0 = (int)fmaxf(0, bx0 - 2), y0 = (int)fmaxf(0, by0 - 2), x1 = (int)fminf(FW, bx1 + 2), y1 = (int)fminf(FH, by1 + 2);
  float inv = 1.f / fmaxf(1, by1 - by0);
  for (int y = y0; y < y1; y++) {
    float k = lim((y - by0) * inv, 0, 1); Col c{c0.r + (c1.r - c0.r) * k, c0.g + (c1.g - c0.g) * k, c0.b + (c1.b - c0.b) * k};
    for (int x = x0; x < x1; x++) { float dd = d(x + 0.5f, y + 0.5f); if (dd < 0.5f) mezclar(x, y, c, lim(0.5f - dd, 0, 1) * a); }
  }
}
template <typename F> void figura(float bx0, float by0, float bx1, float by1, const Col &c, float a, F d) { figura(bx0, by0, bx1, by1, c, c, a, d); }
// una fila de pixeles de xa a xb, con los extremos suaves
static void fila(int y, float xa, float xb, const Col &c, float a) {
  if (y < recorteY || y >= FH || xb <= 0 || xa >= FW || xb <= xa) return;
  if (xa < 0) xa = 0;
  if (xb > FW) xb = FW;
  const int i0 = (int)xa, i1 = (int)xb;
  if (i0 == i1) { mezclar(i0, y, c, (xb - xa) * a); return; }
  mezclar(i0, y, c, (1 - (xa - i0)) * a);
  uint16_t v = empacar(c.r, c.g, c.b);
  for (int x = i0 + 1; x < i1; x++) { if (a >= 0.996f) fb[y * FW + x] = v; else mezclar(x, y, c, a); }
  if (i1 < FW) mezclar(i1, y, c, (xb - i1) * a);
}
static void rellenar(const float *px, const float *py, int n, const Col &c, float a, float yDesde = -1e9f) {   // polígono, fila por fila (desde yDesde hacia abajo)
  float y0 = 1e9f, y1 = -1e9f;
  for (int i = 0; i < n; i++) { y0 = fminf(y0, py[i]); y1 = fmaxf(y1, py[i]); }
  const int iy0 = (int)fmaxf(fmaxf(0, ceilf(yDesde - 0.5f)), ceilf(y0 - 0.5f)), iy1 = (int)fminf(FH - 1, floorf(y1 - 0.5f));
  for (int iy = iy0; iy <= iy1; iy++) {
    const float yc = iy + 0.5f; float xs[16]; int m = 0;
    for (int i = 0; i < n && m < 16; i++) { const int j = i + 1 == n ? 0 : i + 1; if ((py[i] <= yc) != (py[j] <= yc)) xs[m++] = px[i] + (yc - py[i]) * (px[j] - px[i]) / (py[j] - py[i]); }
    for (int i = 1; i < m; i++) { const float v = xs[i]; int j = i; while (j > 0 && xs[j - 1] > v) { xs[j] = xs[j - 1]; j--; } xs[j] = v; }
    for (int k = 0; k + 1 < m; k += 2) fila(iy, xs[k], xs[k + 1], c, a);
  }
}
static void disco(float cx, float cy, float r, const Col &c, float a) {
  for (int iy = (int)fmaxf(0, cy - r); iy <= (int)fminf(FH - 1, cy + r); iy++) {
    const float dy = (iy + 0.5f - cy) / r;
    if (dy > -1 && dy < 1) { const float hw = r * raiz(1 - dy * dy); fila(iy, cx - hw, cx + hw, c, a); }
  }
}
// una línea gruesa: un cuadrilátero con las puntas redondas (rápido: fila por fila, sin calcular distancias)
static void grueso(float ax, float ay, float bx, float by, float w, const Col &c, float a) {
  float dx = bx - ax, dy = by - ay, l = raiz(dx * dx + dy * dy);
  if (l < 0.01f) { disco(ax, ay, w / 2, c, a); return; }
  float nx = -dy / l * w / 2, ny = dx / l * w / 2, px[4] = {ax + nx, bx + nx, bx - nx, ax - nx}, py[4] = {ay + ny, by + ny, by - ny, ay - ny};
  rellenar(px, py, 4, c, a);
}
// texto (Baloo 2 de Cubi), centrado en (cx, cy) o alineado a la izquierda si izq
static const Letra *letra(uint32_t cod) { for (int i = 0; i < FUENTE_N; i++) if (FUENTE[i].cod == cod) return &FUENTE[i]; return nullptr; }
static uint32_t sigUtf8(const char *&s) {
  uint8_t c = (uint8_t)*s++;
  if (c < 0x80) return c;
  int n = c >= 0xF0 ? 3 : c >= 0xE0 ? 2 : 1; uint32_t cod = c & (0x3F >> n);
  while (n-- && *s) cod = (cod << 6) | ((uint8_t)*s++ & 0x3F);
  return cod;
}
static inline float alfaLetra(const Letra *l, int gx, int gy) {
  if (gx < 0 || gy < 0 || gx >= l->w || gy >= l->h) return 0;
  uint32_t k = (uint32_t)gy * l->w + gx; uint8_t b = FUENTE_DATOS[l->ini + (k >> 1)];
  return ((k & 1) ? (b >> 4) : (b & 15)) * (1.f / 15);
}
static float anchoTexto(const char *s, float tam) { float esc = tam / FUENTE_ALTO, w = 0; while (*s) { const Letra *l = letra(sigUtf8(s)); if (l) w += l->avance * esc; } return w; }
static void texto(const char *s, float x, float cy, float tam, const Col &c, float alfa = 1, bool izq = false, float cabe = 1e9f) {
  float esc = tam / FUENTE_ALTO, w = anchoTexto(s, tam);
  if (w > cabe) { tam *= cabe / w; esc = tam / FUENTE_ALTO; w = cabe; }   // no cabe: más pequeña
  if (!izq) x -= w / 2;
  const float base = cy + 20.f * esc;
  while (*s) {
    const Letra *l = letra(sigUtf8(s));
    if (!l) continue;
    if (l->w) {
      float gx0 = x + l->x0 * esc, gy0 = base + l->y0 * esc;
      int ax = (int)fmaxf(0, floorf(gx0)), ay = (int)fmaxf(0, floorf(gy0)), bx = (int)fminf(FW, ceilf(gx0 + l->w * esc)), by = (int)fminf(FH, ceilf(gy0 + l->h * esc));
      for (int py = ay; py < by; py++) {
        float v = (py + 0.5f - gy0) / esc - 0.5f; int v0 = (int)floorf(v); float fv = v - v0;
        for (int px = ax; px < bx; px++) {
          float u = (px + 0.5f - gx0) / esc - 0.5f; int u0 = (int)floorf(u); float fu = u - u0;
          float a = (alfaLetra(l, u0, v0) * (1 - fu) + alfaLetra(l, u0 + 1, v0) * fu) * (1 - fv) + (alfaLetra(l, u0, v0 + 1) * (1 - fu) + alfaLetra(l, u0 + 1, v0 + 1) * fu) * fv;
          if (a > 0.01f) mezclar(px, py, c, a * alfa);
        }
      }
    }
    x += l->avance * esc;
  }
}
// texto con un filo oscuro alrededor, para leerse encima del mapa
static void textoFilo(const char *s, float x, float cy, float tam, const Col &c, bool izq = false, float cabe = 1e9f) {
  const Col o{8, 16, 52}; const float k = fmaxf(1.2f, tam * 0.045f);
  for (int i = 0; i < 8; i++) texto(s, x + k * cosf(i * PI / 4), cy + k * sinf(i * PI / 4), tam, o, 0.55f, izq, cabe);
  texto(s, x, cy, tam, c, 1, izq, cabe);
}
// un texto largo en dos renglones (cortado en el espacio más cercano a la mitad); si aún no cabe, se achica
static void dosRenglones(const char *s, float x, float cy, float tam, const Col &c, float cabe) {
  if (anchoTexto(s, tam) <= cabe) { texto(s, x, cy, tam, c, 1, true, cabe); return; }
  const int n = strlen(s); int corte = -1;
  for (int i = 0; i < n; i++) if (s[i] == ' ' && (corte < 0 || abs(i - n / 2) < abs(corte - n / 2))) corte = i;
  if (corte < 0) { texto(s, x, cy, tam, c, 1, true, cabe); return; }
  char a[48]; strlcpy(a, s, min(corte + 1, (int)sizeof a));
  texto(a, x, cy - tam * 0.6f, tam, c, 1, true, cabe); texto(s + corte + 1, x, cy + tam * 0.6f, tam, c, 1, true, cabe);
}

// texto por la orilla redonda: centrado en el ángulo a (grados; 0 a la derecha, 90 abajo, -90 arriba) a r del centro.
// abajo: se lee de izquierda a derecha por la curva de abajo; si no, por la de arriba (o por los lados: a 180 se lee
// de abajo hacia arriba, a 0 de arriba hacia abajo). Cada letra se gira para quedar parada sobre la curva.
static void arcoLetras(const char *s, float r, float a, float tam, bool abajo, const std::function<void(int, int, float)> &plot) {
  const float esc = tam / FUENTE_ALTO, w = anchoTexto(s, tam), dir = abajo ? -1 : 1;
  float pluma = 0;
  while (*s) {
    const Letra *l = letra(sigUtf8(s));
    if (!l) continue;
    const float av = l->avance * esc, th = a * PI / 180 + dir * (pluma + av / 2 - w / 2) / r;
    pluma += av;
    if (!l->w) continue;
    const float ct = cosf(th), st = sinf(th), px = C + r * ct, py = C + r * st;
    const float Xx = abajo ? st : -st, Xy = abajo ? -ct : ct, Yx = abajo ? ct : -ct, Yy = abajo ? st : -st;   // hacia donde se lee y hacia abajo de la letra
    const float R = tam * 0.8f;
    for (int y = (int)fmaxf(0, py - R); y < (int)fminf(D, py + R); y++)
      for (int x = (int)fmaxf(0, px - R); x < (int)fminf(D, px + R); x++) {
        const float dx = x + 0.5f - px, dy = y + 0.5f - py, lx = dx * Xx + dy * Xy, ly = dx * Yx + dy * Yy;
        const float u = (lx + av / 2) / esc - l->x0 - 0.5f, v = ly / esc - 20 - l->y0 - 0.5f;
        const int u0 = (int)floorf(u), v0 = (int)floorf(v);
        if (u0 < -1 || v0 < -1 || u0 >= l->w || v0 >= l->h) continue;
        const float fu = u - u0, fv = v - v0;
        const float al = (alfaLetra(l, u0, v0) * (1 - fu) + alfaLetra(l, u0 + 1, v0) * fu) * (1 - fv) + (alfaLetra(l, u0, v0 + 1) * (1 - fu) + alfaLetra(l, u0 + 1, v0 + 1) * fu) * fv;
        if (al > 0.01f) plot(x, y, al);
      }
  }
}
// Cada letrero en curva se dibuja letra por letra UNA vez en su cajita (cuánto tapa cada pixel) y en los cuadros
// siguientes solo se copia esa cajita: dibujarlo cada vez se llevaba más de la mitad del tiempo del cuadro.
struct Arco { char s[48]; float r, a, tam; bool abajo; int x0, y0, w, h, cap; uint8_t *al; uint32_t uso; };
static Arco arcos[8];
static void textoArco(const char *s, float r, float a, float tam, const Col &c, bool abajo) {
  static uint32_t reloj = 0; reloj++;
  Arco *e = nullptr, *viejo = &arcos[0];
  for (auto &x : arcos) {
    if (x.al && x.r == r && x.a == a && x.tam == tam && x.abajo == abajo && !strcmp(x.s, s)) { e = &x; break; }
    if (x.uso < viejo->uso) viejo = &x;
  }
  if (!e) {                                    // nuevo: primero dónde cae, luego la cajita
    e = viejo; strlcpy(e->s, s, sizeof e->s); e->r = r; e->a = a; e->tam = tam; e->abajo = abajo;
    int x0 = D, y0 = D, x1 = -1, y1 = -1;
    arcoLetras(s, r, a, tam, abajo, [&](int x, int y, float) { x0 = min(x0, x); y0 = min(y0, y); x1 = max(x1, x); y1 = max(y1, y); });
    if (x1 < 0) { e->w = e->h = 0; e->uso = reloj; if (!e->al) { e->al = (uint8_t *)ps_malloc(1); e->cap = 1; } return; }
    e->x0 = x0; e->y0 = y0; e->w = x1 - x0 + 1; e->h = y1 - y0 + 1;
    if (e->cap < e->w * e->h) { free(e->al); e->cap = e->w * e->h; e->al = (uint8_t *)ps_malloc(e->cap); }
    if (!e->al) { e->cap = 0; return; }
    memset(e->al, 0, e->w * e->h);
    arcoLetras(s, r, a, tam, abajo, [&](int x, int y, float al) { uint8_t &v = e->al[(y - e->y0) * e->w + (x - e->x0)]; v = max(v, (uint8_t)(al * 255)); });
  }
  e->uso = reloj;
  for (int y = 0; y < e->h; y++) { const uint8_t *f = e->al + y * e->w; for (int x = 0; x < e->w; x++) if (f[x]) mezclar(e->x0 + x, e->y0 + y, c, f[x] * (1 / 255.f)); }
}
static float angTexto(const char *s, float tam, float r) { return anchoTexto(s, tam) / r * 180 / PI; }   // cuántos grados ocupa
static void enAng(float a, float r, float &x, float &y) { x = C + r * cosf(a * PI / 180); y = C + r * sinf(a * PI / 180); }
// los íconos de los datos
static void icoArena(float cx, float cy, float r) {   // lo que falta: reloj de arena
  const float w = r * 0.75f;
  float ax[3] = {cx - w * .8f, cx + w * .8f, cx}, ay[3] = {cy - r, cy - r, cy}; rellenar(ax, ay, 3, Col{230, 236, 255}, 0.3f);
  float bx[3] = {cx - w * .8f, cx + w * .8f, cx}, by[3] = {cy + r, cy + r, cy}; rellenar(bx, by, 3, Col{255, 207, 92}, 1);
  for (int k = -1; k <= 1; k += 2) { grueso(cx + k * w * .8f, cy - r, cx, cy, 1.8f, BLANCO, 1); grueso(cx + k * w * .8f, cy + r, cx, cy, 1.8f, BLANCO, 1); }
  grueso(cx - w, cy - r, cx + w, cy - r, 2.6f, BLANCO, 1); grueso(cx - w, cy + r, cx + w, cy + r, 2.6f, BLANCO, 1);
}
static void icoLlegada(float cx, float cy, float r) {   // a qué hora se llega: bandera de meta con un relojito
  grueso(cx - r * .75f, cy + r, cx - r * .75f, cy - r, 2.4f, BLANCO, 1);
  const float q = r * .42f;
  for (int i = 0; i < 3; i++) for (int j = 0; j < 2; j++) {
    const float x0 = cx - r * .75f + i * q, y0 = cy - r + j * q;
    float px[4] = {x0, x0 + q, x0 + q, x0}, py[4] = {y0, y0, y0 + q, y0 + q};
    rellenar(px, py, 4, (i + j) % 2 ? Col{40, 52, 100} : BLANCO, 1);
  }
  const float rr = r * .52f, kx = cx + r * .45f, ky = cy + r * .45f; const Col os{10, 18, 52};
  disco(kx, ky, rr + 1.3f, os, 1); disco(kx, ky, rr, Col{255, 207, 92}, 1);
  grueso(kx, ky, kx, ky - rr * .6f, 1.6f, os, 1); grueso(kx, ky, kx + rr * .5f, ky, 1.6f, os, 1);
}
static void icoMonte(float cx, float cy, float r) {   // la altura
  float px[5] = {cx - r, cx - r * .2f, cx + r * .25f, cx + r * .5f, cx + r}, py[5] = {cy + r * .7f, cy - r * .7f, cy + r * .05f, cy - r * .3f, cy + r * .7f};
  rellenar(px, py, 5, BLANCO, 1);
}
static void icoRayo(float cx, float cy, float r) {   // la pila del carro
  float px[6] = {cx + r * .25f, cx - r * .55f, cx - r * .05f, cx - r * .25f, cx + r * .55f, cx + r * .05f}, py[6] = {cy - r, cy + r * .12f, cy + r * .12f, cy + r, cy - r * .2f, cy - r * .2f};
  rellenar(px, py, 6, Col{120, 230, 160}, 1);
}

// ---------------------------------------------------------------- lo que manda el celular
// Las calles: el mismo formato que el mini mapa de Cubi (de a 3 m, un byte por coordenada; 128 = el origen).
// Clases: 0 calle, 1 avenida, 2 la ruta, 3 agua, 4 parque, 5 río, 6 la ruta con tráfico lento, 7 la ruta trancada. Hay dos juegos: uno se dibuja mientras el otro se carga.
constexpr int MAX_VIAS = 260, MAX_PUNTOS = 2000; constexpr float MAPA_M = 3;
struct Calles { uint8_t x[MAX_PUNTOS], y[MAX_PUNTOS]; uint16_t ini[MAX_VIAS + 1]; uint8_t clase[MAX_VIAS]; int nv = 0, np = 0; };
Calles *callesHay, *callesCarga;
static int hexv(char c) { return c <= '9' ? c - '0' : (c | 32) - 'a' + 10; }
static void mapaVias(const char *w, bool primero, bool fin) {
  Calles &c = *callesCarga;
  if (primero) { c.nv = 0; c.np = 0; }
  while (*w && c.nv < MAX_VIAS) {
    c.clase[c.nv] = (uint8_t)lim(*w++ - '0', 0, 7); c.ini[c.nv] = c.np;
    while (*w && *w != '.') {
      if (!w[1] || !w[2] || !w[3]) { w += strlen(w); break; }
      if (c.np < MAX_PUNTOS) { c.x[c.np] = hexv(w[0]) * 16 + hexv(w[1]); c.y[c.np] = hexv(w[2]) * 16 + hexv(w[3]); c.np++; }
      w += 4;
    }
    if (*w == '.') w++;
    if (c.np - c.ini[c.nv] >= 2) c.nv++; else c.np = c.ini[c.nv];
  }
  c.ini[c.nv] = c.np;
  if (fin) { Calles *t = callesHay; callesHay = callesCarga; callesCarga = t; }
}
// ---------------------------------------------------------------- su giroscopio (QMI8658, el mismo de Cubi)
// Para que el mapa gire suave y al instante en las curvas: se mide el giro alrededor de la vertical. La vertical sale de
// la gravedad (el acelerómetro), así que sirve como sea que quede montada la pantalla. Un giro a la derecha visto desde
// arriba es horario: con los dos vectores en el mismo marco, el rumbo sube con -(giro · arriba).
// ponytail: si el sentido saliera al revés en esta placa, cambiar GIRO_SIGNO (se ve: el mapa gira al lado contrario).
#define GIRO_SIGNO 1
uint8_t imuAddr = 0; V gravedad{0, 0, 1}; float sesgo = 0, rumboVel = 0, dtCuadro = 0;
static void i2cW(uint8_t a, uint8_t r, uint8_t v) { Wire.beginTransmission(a); Wire.write(r); Wire.write(v); Wire.endTransmission(); }
SemaphoreHandle_t i2cLlave;                  // el bus I2C lo comparten el giroscopio (dibujo) y el táctil (su propia tarea)
static bool i2cR(uint8_t a, uint8_t r, uint8_t *b, uint8_t n) {
  Wire.beginTransmission(a); Wire.write(r);
  if (Wire.endTransmission(false) != 0 || Wire.requestFrom(a, n) != n) return false;
  for (int i = 0; i < n; i++) b[i] = Wire.read();
  return true;
}
// El loop no toca el I2C (como en Gigi): si el bus se cuelga ~1 s con el loop adentro, el mapa se congela. El sensor
// se lee en la tarea del táctil (imuBus) y el loop usa la última muestra (imuLeer).
static V imuA, imuG; static volatile bool imuHay = false;
static bool imuBus(V &acc, V &gir);
static bool imuLeer(V &acc, V &gir) { if (!imuHay) return false; acc = imuA; gir = imuG; return true; }
static bool imuBus(V &acc, V &gir) {
  uint8_t b[12]; if (!imuAddr) return false;
  if (i2cLlave && !xSemaphoreTake(i2cLlave, pdMS_TO_TICKS(20))) return false;
  const bool ok = i2cR(imuAddr, 0x35, b, 12);
  if (i2cLlave) xSemaphoreGive(i2cLlave);
  if (!ok) return false;
  int16_t v[6]; for (int i = 0; i < 6; i++) v[i] = int16_t(b[2 * i] | (b[2 * i + 1] << 8));
  acc = {v[0] / 8192.f, v[1] / 8192.f, v[2] / 8192.f}; gir = {v[3] / 64.f, v[4] / 64.f, v[5] / 64.f};   // g y grados por segundo
  return true;
}
static void imuInit() {
  for (uint8_t a : {0x6B, 0x6A}) { uint8_t id; if (i2cR(a, 0x00, &id, 1) && id == 0x05) { imuAddr = a; break; } }
  if (!imuAddr) { Serial.println("Mapi: sin giroscopio"); return; }
  i2cW(imuAddr, 0x02, 0x40); i2cW(imuAddr, 0x03, 0x15); i2cW(imuAddr, 0x04, 0x55); i2cW(imuAddr, 0x08, 0x03);   // como en Cubi
  delay(50);
}
static void imuCuadro(float dt) {
  V a, g; if (!imuLeer(a, g)) { rumboVel = 0; return; }
  gravedad.x += (a.x - gravedad.x) * 0.03f; gravedad.y += (a.y - gravedad.y) * 0.03f; gravedad.z += (a.z - gravedad.z) * 0.03f;
  const float n = raiz(gravedad.x * gravedad.x + gravedad.y * gravedad.y + gravedad.z * gravedad.z) + 1e-6f;
  const float w = (g.x * gravedad.x + g.y * gravedad.y + g.z * gravedad.z) / n;   // giro alrededor de la vertical
  if (fabsf(w - sesgo) < 1.5f) sesgo += (w - sesgo) * 0.01f;                        // quieto: aprende el corrimiento del sensor
  const float r = -(w - sesgo) * GIRO_SIGNO;
  rumboVel = fabsf(r) < 0.6f ? 0 : r;                                               // el temblor de la calle no gira el mapa
}

// dónde va el carro (metros al este y al norte del origen, rumbo en grados). Entre aviso y aviso sigue andando solo.
float mpx = 0, mpy = 0, mrumbo = 0, fijoX = 0, fijoY = 0, fijoR = 0, fijoT = -100, velX = 0, velY = 0, velR = 0, mapaT = -100;
static void mapaPos(float x, float y, float r) {
  const float dt = tAhora - fijoT;
  if (dt > 8) { mpx = x; mpy = y; mrumbo = r; velX = velY = velR = 0; }
  else if (dt > 0.2f) { velX = lim((x - fijoX) / dt, -60, 60); velY = lim((y - fijoY) / dt, -60, 60); velR = lim((fmodf(r - fijoR + 540, 360) - 180) / dt, -70, 70); }
  fijoX = x; fijoY = y; fijoR = r; fijoT = tAhora; mapaT = tAhora;
}
char giroDir[8] = "", giroCalle[40] = "", llegaTxt[8] = ""; int giroM = -1, faltaM = -1; float giroT = -100;
// la forma del giro (como la pantalla del carro, ver flecha()); -1 si la app no la manda. giroA: hacia dónde sale en grados (0 derecho, 90 derecha, -90 izquierda)
int giroF = -1, giroA = 0, giroN = 0;   // giroN: la salida de la glorieta (0 si no se sabe)
int pilaB = -1, pilaReal = -1, pilaWltp = -1; bool pilaCarga = false; float pilaKw = 0, pilaHoras = -1, pilaProm = 0;
// los km que se muestran: el WLTP del carro (pedido: el calculado con el consumo salía muy alterado); el otro si no hay WLTP
static int kmPila() { return pilaWltp >= 0 ? pilaWltp : pilaReal; }
int climaG = -1000; char climaE[12] = "", climaLugar[28] = ""; bool climaNoche = false;
int horaMin = -1; float horaT = 0;
// minutos del día (0-1439) o -1 si el celular aún no mandó la hora
static int minutosDia() { return horaMin < 0 ? -1 : (horaMin + (int)((tAhora - horaT) / 60)) % 1440; }
// la barra tiene modo día (azul más claro) y noche (el azul oscuro de siempre): de noche según el clima, o por la hora (18 a 6)
bool modoDia = false;
static bool esDeDia() { if (climaG > -1000) return !climaNoche; const int m = minutosDia(); return m >= 6 * 60 && m < 18 * 60; }
char calleAhora[40] = ""; int limV = -1; bool limX = false;
float tamLetra = 1, anchoRuta = 1, brillo = 1;   // anchoRuta: la línea de la ruta (y su tráfico), de 0,5 a 1; tamLetra: los números; brillo: de 0,1 a 1 (todo desde la app)
// el brillo: las AMOLED (redonda y 1.8) lo tienen propio; la barra no (su luz de fondo no responde al pin del ejemplo), así que
// allá se oscurecen los colores al pasar el cuadro al panel (acostar). ponytail: si aparece el pin de la luz, usarlo ahí
static void ponerBrillo(float v) {
  if (fabsf(v - brillo) < 0.01f) return; brillo = v;
  if (!oled) return;
  // en la 1.8 el cuadro se manda desde otra tarea por el mismo bus: se espera a que termine para no cruzar los comandos
  if (placa18) xSemaphoreTake(envioLibre, portMAX_DELAY);
  oled->setBrightness((uint8_t)(255 * v));
  if (placa18) xSemaphoreGive(envioLibre);
}
// colores que se escogen en la app (pestaña Mapi): la ruta, la flecha del carro y, si se quiere, un aro de color libre
Col rutaCol{76, 139, 245}, carroCol{66, 133, 244}, aroLibre{0, 0, 0}; bool hayAroLibre = false;
static bool colorHex(const String &h, Col &c) {   // "4c8bf5" -> Col; vacío o malo -> no cambia
  if (h.length() != 6) return false;
  const long v = strtol(h.c_str(), nullptr, 16); c = Col{(float)((v >> 16) & 255), (float)((v >> 8) & 255), (float)(v & 255)}; return true;
}
float zoomMapa = 1, tamFlecha = 1, giroPantalla = 180; bool estiloAbajo = false; int aroColor = 0; bool usarGiro = false;   // usarGiro: girar con su giroscopio (si no, con el rumbo que manda el celular). aro del giro: 0 verde, 1 naranja, 2 azul, 3 cian, 4 sin aro   // estilo: los datos a los lados (de fábrica) o abajo
int altura = -10000, faltaT = -1;
float pilaViaje = -1, pilaHoy = -1;   // km de este viaje y su consumo (kWh/100)
// la música que suena en el celular: nombre, artista, por dónde va y cuánto dura (s), y la carátula (120 x 120)
char musTit[48] = "", musArt[40] = ""; float musPos = 0, musDur = 0, musT = -100; bool musSuena = false;
constexpr int POR = 160;
uint16_t *portada; volatile uint32_t porN = 0, porHay = 0; volatile bool porOk = false, porNueva = false; Col porTinte{70, 30, 110};
bool rutaVisible = false;   // la ruta (y su tráfico) solo se pinta mientras se navega: al quitar la navegación se borra   // la altura sobre el mar (m) y los minutos que faltan para llegar   // los pone la app (pestaña Mapi): acercar o alejar el mapa y el tamaño de la flecha   // la calle por donde va y el límite de la vía (de Google)

static String decodificar(const String &s) {   // %XX y + -> espacio
  String o; o.reserve(s.length());
  for (unsigned i = 0; i < s.length(); i++) {
    char c = s[i];
    if (c == '+') o += ' ';
    else if (c == '%' && i + 2 < s.length()) { o += (char)(hexv(s[i + 1]) * 16 + hexv(s[i + 2])); i += 2; }
    else o += c;
  }
  return o;
}
static String valor(const String &q, const char *k) {
  String busca = String(k) + "=";
  int i = q.startsWith(busca) ? 0 : q.indexOf("&" + busca);
  if (i < 0) return "";
  if (i > 0 || !q.startsWith(busca)) i += 1;
  i += busca.length(); int j = q.indexOf('&', i);
  return decodificar(q.substring(i, j < 0 ? q.length() : j));
}
static bool tiene(const String &q, const char *k) { String b = String(k) + "="; return q.startsWith(b) || q.indexOf("&" + b) >= 0; }
float ultimoMsg = -1000;                   // cuándo habló el celular por última vez
static void orden(const String &linea) {
  ultimoMsg = tAhora;
  int s = linea.indexOf('?'); String ruta = s < 0 ? linea : linea.substring(0, s), q = s < 0 ? "" : linea.substring(s + 1);
  if (ruta == "/mapa") {
    if (tiene(q, "w")) mapaVias(valor(q, "w").c_str(), valor(q, "n") == "1", valor(q, "f") == "1");
    if (tiene(q, "g")) mapaVias(valor(q, "g").c_str(), false, false);
    if (tiene(q, "x")) mapaPos(valor(q, "x").toFloat(), valor(q, "y").toFloat(), valor(q, "r").toFloat());
    else if (tiene(q, "r")) { fijoR = valor(q, "r").toFloat(); velR = 0; }   // solo el rumbo (4 por segundo), el mismo del mapa del carro
  } else if (ruta == "/giro") {   // d: izq, der, u_izq, u_der (vuelta en U), recto, fin o vacío (sin ruta); m: metros; c: la calle
    strlcpy(giroDir, valor(q, "d").c_str(), sizeof giroDir); giroM = tiene(q, "m") ? valor(q, "m").toInt() : -1;
    strlcpy(giroCalle, valor(q, "c").c_str(), sizeof giroCalle); giroT = tAhora;
    giroF = tiene(q, "f") ? valor(q, "f").toInt() : -1; giroA = valor(q, "a").toInt(); giroN = valor(q, "n").toInt();
  } else if (ruta == "/llega") { strlcpy(llegaTxt, valor(q, "h").c_str(), sizeof llegaTxt); faltaM = tiene(q, "d") ? valor(q, "d").toInt() : -1; faltaT = tiene(q, "t") ? valor(q, "t").toInt() : -1; }
  else if (ruta == "/pila") {
    pilaViaje = tiene(q, "v") ? valor(q, "v").toFloat() : -1; pilaHoy = tiene(q, "q") ? valor(q, "q").toFloat() : -1;
    pilaB = valor(q, "b").toInt(); pilaReal = tiene(q, "r") ? valor(q, "r").toInt() : -1; pilaWltp = tiene(q, "w") ? valor(q, "w").toInt() : -1;
    pilaCarga = valor(q, "c") == "1"; pilaKw = valor(q, "k").toFloat(); pilaHoras = tiene(q, "h") ? valor(q, "h").toFloat() : -1; pilaProm = valor(q, "p").toFloat();
  } else if (ruta == "/clima") { climaG = valor(q, "t").toInt(); strlcpy(climaE, valor(q, "e").c_str(), sizeof climaE); strlcpy(climaLugar, valor(q, "l").c_str(), sizeof climaLugar); climaNoche = valor(q, "n") == "1"; }
  else if (ruta == "/hora") { horaMin = valor(q, "m").toInt(); horaT = tAhora; }
  else if (ruta == "/ajuste") { zoomMapa = lim(valor(q, "z").toFloat(), 0.5f, 2.5f); tamFlecha = lim(valor(q, "f").toFloat(), 0.6f, 2.5f); if (tiene(q, "l")) tamLetra = lim(valor(q, "l").toFloat(), 0.7f, 1.5f); if (tiene(q, "rw")) anchoRuta = lim(valor(q, "rw").toFloat(), 0.5f, 1.f); if (tiene(q, "b")) ponerBrillo(lim(valor(q, "b").toFloat(), 0.1f, 1.f));
    giroPantalla = lim(valor(q, "g").toFloat(), -180, 180); estiloAbajo = valor(q, "e") == "1"; if (tiene(q, "a")) aroColor = valor(q, "a").toInt(); usarGiro = valor(q, "i") == "1";
    if (!colorHex(valor(q, "rc"), rutaCol)) rutaCol = Col{76, 139, 245};   // sin color: los de fábrica (apps viejas no los mandan)
    if (!colorHex(valor(q, "cc"), carroCol)) carroCol = Col{66, 133, 244};
    hayAroLibre = colorHex(valor(q, "ac"), aroLibre); }
  else if (ruta == "/alt") altura = tiene(q, "m") ? valor(q, "m").toInt() : -10000;
  else if (ruta == "/musica") {
    strlcpy(musTit, valor(q, "t").c_str(), sizeof musTit); strlcpy(musArt, valor(q, "a").c_str(), sizeof musArt);
    musSuena = valor(q, "s") == "1"; musDur = valor(q, "d").toFloat(); if (tiene(q, "p")) { musPos = valor(q, "p").toFloat(); musT = tAhora; }
  }
  else if (ruta == "/calle") strlcpy(calleAhora, valor(q, "c").c_str(), sizeof calleAhora);
  else if (ruta == "/limite") { limV = valor(q, "v").toInt(); limX = valor(q, "x") == "1"; }
}

// ---------------------------------------------------------------- Bluetooth
QueueHandle_t colaBle; bool conectado = false; BLECharacteristic *tx;
volatile bool pilaPedida = false;   // la app quiere saber la pila de Mapi
volatile bool pilaLista = false, mapiCarga = false; volatile int mapiPct = -1;   // lo que leyó la tarea del táctil
struct Orden { char t[244]; };
// Actualización por Bluetooth (como la de Cubi): "/ota/inicio?tam=&md5=", el archivo en pedazos por la característica
// OTA (cada uno con confirmación, en orden) y "/ota/fin" (verifica y reinicia). Responde "ota|ok" o "ota|!por qué".
volatile uint32_t otaTotal = 0, otaHecho = 0; volatile bool otaError = false; uint32_t reinicioEn = 0;
static void avisar(const String &s) { if (conectado) { tx->setValue(s.c_str()); tx->notify(); } }
static void ota(const String &linea) {
  if (linea.startsWith("/ota/inicio")) {
    String q = linea.substring(linea.indexOf('?') + 1); uint32_t tam = valor(q, "tam").toInt();
    if (tam < 100000 || !Update.begin(tam)) { avisar(String("ota|!no se puede actualizar: ") + Update.errorString()); return; }
    if (tiene(q, "md5")) Update.setMD5(valor(q, "md5").c_str());
    otaHecho = 0; otaError = false; otaTotal = tam; avisar("ota|ok");
  } else if (linea.startsWith("/ota/fin")) {
    uint32_t tam = otaTotal, hecho = otaHecho; otaTotal = 0;
    if (otaError || hecho != tam) { Update.abort(); avisar(String("ota|!llegaron ") + hecho + " de " + tam + " bytes"); return; }
    if (!Update.end()) { avisar(String("ota|!el archivo no pasó la verificación: ") + Update.errorString()); return; }
    avisar("ota|ok"); reinicioEn = millis() + 1500;
  } else if (linea.startsWith("/ota/cancelar")) { if (otaTotal) { otaTotal = 0; Update.abort(); } }
}
class Ota : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic *c) override {             // escribe directo en la memoria
    if (!otaTotal || otaError) return;
    size_t n = c->getLength();
    if (Update.write(c->getData(), n) != n) otaError = true;
    otaHecho += n;
  }
};
class Img : public BLECharacteristicCallbacks {               // los pedazos de la carátula, directo a su memoria
  void onWrite(BLECharacteristic *c) override {
    if (!portada || !porN || porHay >= porN) return;
    size_t n = min((size_t)c->getLength(), (size_t)(porN - porHay));
    memcpy((uint8_t *)portada + porHay, c->getData(), n); porHay += n;
    if (porHay >= porN) { porOk = true; porNueva = true; }
  }
};
class Rx : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic *c) override {
    String v = c->getValue();
    if (v.startsWith("/ota/")) { ota(v); return; }           // la actualización se atiende de una (no espera al dibujo)
    if (v == "/hola") { avisar("ver|" VERSION_MAPI); pilaPedida = true; return; }   // la app pregunta qué versión tiene (y la pila va enseguida)
    if (v.startsWith("/caratula")) {                         // viene una carátula: cuántos bytes (los pedazos llegan por IMG)
      porN = min((uint32_t)valor(v.substring(v.indexOf('?') + 1), "n").toInt(), (uint32_t)(POR * POR * 2)); porHay = 0; porOk = false; return;
    }
    Orden o; strlcpy(o.t, v.c_str(), sizeof o.t);
    if (xQueueSend(colaBle, &o, 0) != pdTRUE) { Orden basura; xQueueReceive(colaBle, &basura, 0); xQueueSend(colaBle, &o, 0); }
  }
};
class Srv : public BLEServerCallbacks {
  void onConnect(BLEServer *) override { conectado = true; }
  void onDisconnect(BLEServer *s) override { conectado = false; if (otaTotal) { otaTotal = 0; Update.abort(); } s->startAdvertising(); }   // cortada a mitad: sigue la versión que tenía
};
static void bleInit() {
  colaBle = xQueueCreate(48, sizeof(Orden));
  BLEDevice::init("Mapi"); BLEDevice::setMTU(247);
  BLEServer *s = BLEDevice::createServer(); s->setCallbacks(new Srv());
  BLEService *sv = s->createService(BLE_SRV);
  BLECharacteristic *rx = sv->createCharacteristic(BLE_RX, BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_NR); rx->setCallbacks(new Rx());
  tx = sv->createCharacteristic(BLE_TX, BLECharacteristic::PROPERTY_NOTIFY); tx->addDescriptor(new BLE2902());
  sv->createCharacteristic(BLE_OTA, BLECharacteristic::PROPERTY_WRITE)->setCallbacks(new Ota());
  sv->createCharacteristic(BLE_IMG, BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_NR)->setCallbacks(new Img());   // sin respuesta: llega mucho más rápido
  sv->start();
  BLEAdvertising *a = BLEDevice::getAdvertising(); a->addServiceUUID(BLE_SRV); a->setScanResponse(true); BLEDevice::startAdvertising();
}

// ---------------------------------------------------------------- las piezas de la pantalla
uint16_t *fondoFijo; int fondoModo = -1;
static void fondo() {   // el azul de la pantalla grande, más oscuro abajo: se pinta una vez y luego solo se copia
  if (!fondoFijo) fondoFijo = (uint16_t *)ps_malloc(MAXP * 2);
  if (fondoModo != (int)modoDia) {   // se vuelve a pintar al pasar de día a noche
    fondoModo = modoDia;
    // con tramado: la pantalla tiene pocos tonos por color y sin esto el degradado se ve en rayas
    static const float T[16] = {0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5};
    for (int y = 0; y < FH; y++) for (int x = 0; x < FW; x++) {
      const float t = (T[(x & 3) | ((y & 3) << 2)] + 0.5f) / 16.f;
      // el fondo del mapa de Google de la pantalla grande (#101b38), un poco más claro arriba
      const float r = (modoDia ? 40 - 12.f * y / FH : 20 - 8.f * y / FH) / 8.f, g = (modoDia ? 62 - 16.f * y / FH : 33 - 12.f * y / FH) / 4.f, b = (modoDia ? 112 - 22.f * y / FH : 66 - 20.f * y / FH) / 8.f;
      fondoFijo[y * FW + x] = (uint16_t)(((int)(r + t) << 11) | ((int)(g + t) << 5) | (int)(b + t));
    }
  }
  memcpy(fb, fondoFijo, FW * FH * 2);
}
static void mapa(float cyCarro) {
  const float dtp = lim(tAhora - fijoT, 0, 1.6f), k = 0.5f;   // sigue andando con la velocidad que traía; se corrige suave (a 0,25 se atrasaba al acelerar)
  mpx += (fijoX + velX * dtp - mpx) * k; mpy += (fijoY + velY * dtp - mpy) * k;
  if (imuAddr && usarGiro) {   // el giro lo pone su giroscopio (al instante y suave); el rumbo del GPS solo corrige de a poco
    mrumbo += rumboVel * dtCuadro;
    // quieto, el rumbo del GPS se queda en el último y peleaba con el giroscopio: solo corrige andando (> ~11 km/h)
    const bool anda = tAhora - fijoT < 3 && velX * velX + velY * velY > 9;
    mrumbo += (fmodf(fijoR - mrumbo + 540, 360) - 180) * (anda ? 0.02f : 0);
  } else mrumbo += (fmodf(fijoR + velR * dtp - mrumbo + 540, 360) - 180) * k;
  mrumbo = fmodf(mrumbo + 720, 360);                       // siempre de 0 a 360: tras un par de vueltas la resta daba al revés
  const Calles &c = *callesHay;
  if (!c.nv) return;
  // Acostado, como los navegadores: una cámara detrás y arriba del carro mirando hacia adelante. Lo de lejos se achica
  // y sube hacia el horizonte. Medidas en metros; (x a la derecha, y hacia adelante del carro).
  const float F = 470 * zoomMapa, ALTO = 150, ATRAS = 150, IN = 0.82f, cI = cosf(IN), sI = sinf(IN), CERCA = -110, LEJOS = 560;
  const float cy0 = cyCarro + F * (ATRAS * sI - ALTO * cI) / (ATRAS * cI + ALTO * sI);
  auto proy = [&](float x, float y, float &sx, float &sy, float &kk) {
    const float prof = (y + ATRAS) * cI + ALTO * sI; kk = F / prof; sx = mapaCx + x * kk; sy = cy0 - ((y + ATRAS) * sI - ALTO * cI) * kk;
  };
  const float h = mrumbo * PI / 180, ch = cosf(h), sh = sinf(h);
  auto aCarro = [&](int i, float &x, float &y) {   // del mapa (este, norte) al carro (derecha, adelante)
    const float dx = (c.x[i] - 128) * MAPA_M - mpx, dy = (c.y[i] - 128) * MAPA_M - mpy;
    x = dx * ch - dy * sh; y = dx * sh + dy * ch;
  };
  // los colores del mapa de Google de la pantalla grande (CubiGoogle.ESTILO), con la ruta azul de Google
  const Col AGUA = modoDia ? Col{22, 64, 118} : Col{12, 42, 85}, PARQUE = modoDia ? Col{30, 72, 84} : Col{18, 48, 63},
            CALLE = modoDia ? Col{66, 88, 146} : Col{42, 58, 102}, AVENIDA = modoDia ? Col{88, 112, 172} : Col{58, 77, 128}, RIO = modoDia ? Col{26, 74, 132} : Col{16, 52, 104};
  const Col RUTA = rutaCol, RUTA_B{rutaCol.r * 0.35f, rutaCol.g * 0.62f, rutaCol.b * 0.8f};   // el borde de la ruta: el mismo color más oscuro
  for (int v = 0; v < c.nv; v++) {                 // agua y parques: lo que queda detrás de la cámara se recorta
    if (c.clase[v] != 3 && c.clase[v] != 4) continue;
    float qx[72], qy[72], kk, ax, ay; int n = 0;
    aCarro(c.ini[v + 1] - 1, ax, ay);
    for (int i = c.ini[v]; i < c.ini[v + 1]; i++) {
      float bx, by; aCarro(i, bx, by);
      const float da = ay - CERCA, db = by - CERCA;
      if ((da >= 0) != (db >= 0) && n < 71) { proy(ax + (bx - ax) * da / (da - db), CERCA, qx[n], qy[n], kk); n++; }
      if (db >= 0 && n < 71) { proy(bx, by, qx[n], qy[n], kk); n++; }
      ax = bx; ay = by;
    }
    if (n >= 3) rellenar(qx, qy, n, c.clase[v] == 3 ? AGUA : PARQUE, 0.9f);
  }
  // la ruta empieza donde va el carro: lo ya andado (antes del punto de la ruta más cercano) no se pinta. Por distancia y no
  // por hacia dónde mira el carro: parado, la ruta puede salir para atrás y debe verse. Lejos de la ruta (> 80 m) va entera.
  // ponytail: el tráfico (6 y 7) no se corta; si se ve naranja lo ya andado, cortarlo igual
  int vCerca = -1, iCerca = 0; float dMin = 80 * 80;
  for (int v = 0; v < c.nv; v++) if (c.clase[v] == 2) for (int i = c.ini[v]; i < c.ini[v + 1]; i++) {
    const float dx = (c.x[i] - 128) * MAPA_M - mpx, dy = (c.y[i] - 128) * MAPA_M - mpy, d = dx * dx + dy * dy;
    if (d < dMin) { dMin = d; vCerca = v; iCerca = i; }
  }
  struct Pasada { uint8_t clase; Col col; float ancho; };   // ancho en metros
  // el tráfico va encima de la ruta, como en Google Maps: naranja lo lento, rojo lo trancado
  const float ar = anchoRuta;   // la ruta más angosta si se escoge en la app (al 100 % era más ancha que las calles)
  const Pasada PAS[] = {{5, RIO, 6}, {0, CALLE, 8}, {1, AVENIDA, 13}, {2, RUTA_B, 19 * ar}, {2, RUTA, 12 * ar}, {6, Col{242, 153, 0}, 12 * ar}, {7, Col{232, 69, 60}, 12 * ar}};
  for (const auto &ps : PAS) for (int v = 0; v < c.nv; v++) {
    if (c.clase[v] != ps.clase) continue;
    if (!rutaVisible && (ps.clase == 2 || ps.clase >= 6)) continue;
    if (ps.clase == 2 && v < vCerca) continue;
    const int i0 = ps.clase == 2 && v == vCerca ? iCerca : c.ini[v];
    const float cerca = CERCA;
    float ax, ay; aCarro(i0, ax, ay);
    for (int i = i0 + 1; i < c.ini[v + 1]; i++) {
      float bx, by; aCarro(i, bx, by);
      float px = ax, py = ay, qx = bx, qy = by;
      ax = bx; ay = by;
      if ((py < cerca && qy < cerca) || (py > LEJOS && qy > LEJOS) || (fminf(fabsf(px), fabsf(qx)) > LEJOS && px * qx > 0)) continue;
      if (py < cerca) { const float t = (cerca - py) / (qy - py); px += (qx - px) * t; py = cerca; }   // se recorta en el borde de la cámara
      if (qy < cerca) { const float t = (cerca - qy) / (py - qy); qx += (px - qx) * t; qy = cerca; }
      float sx0, sy0, k0, sx1, sy1, k1; proy(px, py, sx0, sy0, k0); proy(qx, qy, sx1, sy1, k1);
      if (fmaxf(sx0, sx1) < -20 || fminf(sx0, sx1) > FW + 20 || fmaxf(sy0, sy1) < -20 || fminf(sy0, sy1) > FH + 20) continue;
      // un cuadrilátero que se angosta con la distancia, y la unión redonda
      const float w0 = ps.ancho * k0 / 2, w1 = ps.ancho * k1 / 2, ddx = sx1 - sx0, ddy = sy1 - sy0, l = raiz(ddx * ddx + ddy * ddy) + 1e-4f, nx = -ddy / l, ny = ddx / l;
      float X[4] = {sx0 + nx * w0, sx1 + nx * w1, sx1 - nx * w1, sx0 - nx * w0}, Y[4] = {sy0 + ny * w0, sy1 + ny * w1, sy1 - ny * w1, sy0 - ny * w0};
      rellenar(X, Y, 4, ps.col, 1);
      disco(sx1, sy1, w1, ps.col, 1);
    }
  }
}
static void carrito(float cx, float cy) {   // la flecha azul de Google, con su borde blanco
  const float t = tamFlecha;
  disco(cx, cy, 30 * t, carroCol, 0.18f);
  float px[4] = {cx, cx + 13 * t, cx, cx - 13 * t}, py[4] = {cy - 17 * t, cy + 14 * t, cy + 7 * t, cy + 14 * t};
  float ox[4], oy[4]; for (int i = 0; i < 4; i++) { ox[i] = cx + (px[i] - cx) * 1.3f; oy[i] = cy + (py[i] - cy) * 1.3f + 1; }
  rellenar(ox, oy, 4, BLANCO, 1); rellenar(px, py, 4, carroCol, 1);
}
// la orilla se oscurece y se funde con el mapa (nada en el centro): ahí van los letreros, sin tarjetas
uint8_t *vela;   // cuánto se oscurece cada pixel (de 0 a 64), calculado una vez
static void vineta() {
  if (!vela) {
    vela = (uint8_t *)ps_malloc(D * D);
    for (int y = 0; y < D; y++) for (int x = 0; x < D; x++) {
      const float t = lim((raiz((x + .5f - C) * (x + .5f - C) + (y + .5f - C) * (y + .5f - C)) - 150) / (C - 150), 0, 1);
      vela[y * D + x] = (uint8_t)(64 * 0.84f * powf(t, 1.4f));
    }
  }
  for (int i = 0; i < D * D; i++) {   // con cuentas enteras sobre el 5-6-5, hacia el azul oscuro (8, 14, 44)
    const int a = vela[i]; if (!a) continue;
    uint16_t &p = fb[i]; int r = p >> 11, g = (p >> 5) & 63, b = p & 31;
    r += ((1 - r) * a) / 64; g += ((3 - g) * a) / 64; b += ((5 - b) * a) / 64;
    p = (uint16_t)((r << 11) | (g << 5) | b);
  }
}
// toda la imagen girada (la app), por si Mapi queda puesto en diagonal; sin giro se manda tal cual
uint16_t *fbGiro;
static uint16_t *girar() {
  if (fabsf(giroPantalla) < 0.5f) return fb;
  if (!fbGiro) fbGiro = (uint16_t *)ps_malloc(D * D * 2);
  const float a = -giroPantalla * PI / 180; const int32_t c = (int32_t)(cosf(a) * 65536), s = (int32_t)(sinf(a) * 65536), m = D / 2;
  for (int y = 0; y < D; y++) {
    const int32_t dy = y - m; int32_t sx = (m << 16) - m * c - dy * s, sy = (m << 16) - m * s + dy * c;
    uint16_t *o = fbGiro + y * D;
    for (int x = 0; x < D; x++, sx += c, sy += s) { const int ix = sx >> 16, iy = sy >> 16; o[x] = (ix >= 0 && iy >= 0 && ix < D && iy < D) ? fb[iy * D + ix] : 0; }
  }
  return fbGiro;
}
// la cuadrada: el cuadro acostado (448 x 368) se pasa al panel, que es vertical (368 x 448). Con la pantalla girada
// más de 90° desde la app, se gira para el otro lado (por si Mapi queda montado de cabeza).
static uint16_t *acostar() {
  static int cual = 0; chico = chicos[cual]; cual ^= 1;   // la memoria que no se está mandando
  const bool otro = fabsf(giroPantalla) > 90;
  const int A = placa316 ? (int)(brillo * 256) : 256;   // la barra no tiene brillo propio: se oscurecen los colores
  // por cuadritos de 16 x 16: saltar de fila en fila por la PSRAM pixel a pixel se llevaba ~120 ms del cuadro
  constexpr int T = 16;
  for (int by = 0; by < FW; by += T) for (int bx = 0; bx < FH; bx += T)
    for (int py = by; py < by + T && py < FW; py++) {
      uint16_t *o = chico + py * FH;
      for (int px = bx; px < bx + T && px < FH; px++) {
        uint16_t v = otro ? fb[px * FW + (FW - 1 - py)] : fb[(FH - 1 - px) * FW + py];
        if (A < 256) v = (uint16_t)(((((v >> 11) * A) >> 8) << 11) | (((((v >> 5) & 63) * A) >> 8) << 5) | (((v & 31) * A) >> 8));
        o[px] = v;
      }
    }
  return chico;
}
// La flecha del giro, como las de Waze (igual que CubiCarro.flecha): trazo blanco grueso con la punta rellena y la vía que
// no se toma en tenue. Las medidas van en S; los dibujos de un lado se hacen hacia la derecha y para la izquierda se voltean.
struct Linea {   // un trazo de puntos; d(): distancia (sin grosor), 1e9 si no hay trazo (como método: el .ino no le arma prototipo)
  float x[12], y[12]; int n = 0;
  float d(float px, float py) const {
    if (n < 2) return 1e9f;
    float m = 1e18f;
    for (int i = 1; i < n; i++) {
      const float ax = x[i - 1], ay = y[i - 1], bx = x[i] - ax, by = y[i] - ay, qx = px - ax, qy = py - ay, h = lim((qx * bx + qy * by) / (bx * bx + by * by + 1e-6f), 0, 1), dx = qx - bx * h, dy = qy - by * h;
      m = fminf(m, dx * dx + dy * dy);
    }
    return raiz(m);
  }
};
// un arco de la flecha: desde a0 grados (0 a la derecha, 90 abajo) recorriendo s grados (negativo: contra el reloj en la pantalla)
struct ArcoF {
  float cx = 0, cy = 0, r = 0, a0 = 0, s = 0;
  float d(float px, float py) const {
    if (r <= 0) return 1e9f;
    const float t = atan2f(py - cy, px - cx) * 180 / PI, rel = fmodf((t - a0) * (s < 0 ? -1 : 1) + 720, 360);
    return rel <= fabsf(s) + 0.5f ? fabsf(dCirculo(px, py, cx, cy, r)) : 1e9f;
  }
};
// giroF: 0-2 giro por ángulo (giroA), 3 U, 4 glorieta (giroN: la salida), 5 salida, 6 bifurcación, 7 incorporarse,
// 8 mantenerse, 9 entrar a la vía rápida, 10 salir de la glorieta, 11 arrancar, 12 destino, 13 ferry
static void flecha(float cx, float cy, float k, const char *dir, float al = 1) {   // al: transparencia (la tenue de la barra)
  const float S = k * 0.55f, W = S * 0.26f, WT = S * 0.11f;
  const Col TEN{150, 160, 180};
  const bool izq = !strcmp(dir, "izq") || !strcmp(dir, "u_izq"), recto = !strcmp(dir, "recto"), fin = !strcmp(dir, "fin");
  int f = fin ? 12 : giroF >= 0 ? giroF : !strncmp(dir, "u_", 2) ? 3 : 0, a = giroA;   // sin forma (la app vieja): por la dirección
  if (recto && f != 4 && f < 10) f = 0;
  if (f <= 2) { if (recto) a = 0; else if (giroF < 0 || a == 0) a = izq ? -90 : 90; }
  const float m = izq && (f == 3 || (f >= 5 && f <= 9) || (f == 12 && !recto && !fin)) ? -1 : 1;
  Linea L0, L1, T; ArcoF A, TA; float hx[3], hy[3]; bool cab = false; float pinU = 0, pinV = 0, pinR = 0, punto = 0;
  auto P = [&](Linea &l, float u, float v) { if (l.n < 12) { l.x[l.n] = cx + m * S * u; l.y[l.n] = cy + S * v; l.n++; } };
  auto Cub = [&](Linea &l, float u0, float v0, float u1, float v1, float u2, float v2, float u3, float v3) {
    for (int i = 1; i <= 5; i++) { const float t = i / 5.f, q = 1 - t; P(l, q * q * q * u0 + 3 * q * q * t * u1 + 3 * q * t * t * u2 + t * t * t * u3, q * q * q * v0 + 3 * q * q * t * v1 + 3 * q * t * t * v2 + t * t * t * v3); } };
  auto Arc = [&](ArcoF &r, float u, float v, float R, float a0, float sw) { r.cx = cx + m * S * u; r.cy = cy + S * v; r.r = S * R; r.a0 = m < 0 ? 180 - a0 : a0; r.s = m * sw; };
  auto Cab = [&](float u, float v, float du, float dv) {   // la punta: un triángulo desde la base del trazo
    const float X[3] = {u + du * .5f, u - dv * .4f, u + dv * .4f}, Y[3] = {v + dv * .5f, v + du * .4f, v - du * .4f};
    for (int i = 0; i < 3; i++) { hx[i] = cx + m * S * X[i]; hy[i] = cy + S * Y[i]; } cab = true; };
  auto Giro = [&](float ag, bool salida) {   // por ángulo (cerrado: el tallo más a un lado y más alto, para que la vuelta no lo cruce)
    const float dx = sinf(ag * PI / 180), dy = -cosf(ag * PI / 180); const bool cerr = fabsf(ag) > 100;
    const float ox = -dx * (cerr ? .75f : .45f), py = cerr ? -.65f : -.2f, L = cerr ? .95f : .72f, bx = ox + dx * L, by = py + dy * L;
    P(L0, ox, 1); P(L0, ox, py); P(L0, bx, by); Cab(bx, by, dx, dy);
    if (salida) { P(T, ox, py + .2f); P(T, ox, -1); } };
  switch (f) {
    case 3: P(L0, -.5f, 1); P(L0, -.5f, -.3f); Arc(A, .05f, -.3f, .55f, 180, 180); P(L1, .6f, -.3f); P(L1, .6f, .15f); Cab(.6f, .15f, 0, 1); break;
    case 4: {
      const float R = .42f, oy = -.05f, ag = a >= 180 ? -150 : a, dx = sinf(ag * PI / 180), dy = -cosf(ag * PI / 180);
      Arc(TA, 0, oy, R, 0, 360); P(L0, 0, 1); P(L0, 0, oy + R); Arc(A, 0, oy, R, 90, -(180 - ag));
      P(L1, dx * R, oy + dy * R); P(L1, dx * (R + .15f), oy + dy * (R + .15f)); Cab(dx * (R + .15f), oy + dy * (R + .15f), dx, dy); break;
    }
    case 5: Giro(40, true); break;
    case 6: { const float dx = .574f, dy = -.819f; P(T, 0, .3f); P(T, -dx * .85f, .3f + dy * .85f); P(L0, 0, 1); P(L0, 0, .3f); P(L0, dx * .6f, .3f + dy * .6f); Cab(dx * .6f, .3f + dy * .6f, dx, dy); break; }
    case 7: P(T, 0, 1); P(T, 0, -.9f); P(L0, -.7f, 1); for (int i = 1; i <= 5; i++) { const float t = i / 5.f, q = 1 - t; P(L0, -.7f * (q * q + 2 * q * t), q * q + 2 * q * t * .2f + t * t * .05f); } P(L0, 0, -.35f); Cab(0, -.35f, 0, -1); break;
    case 8: P(T, -.15f, .35f); P(T, -.15f, -.95f); P(L0, -.15f, 1); P(L0, -.15f, .4f); Cub(L0, -.15f, .4f, -.15f, .1f, .3f, .15f, .3f, -.15f); P(L0, .3f, -.3f); Cab(.3f, -.3f, 0, -1); break;
    case 9: P(T, .4f, 1); P(T, .4f, -.95f); P(L0, -.4f, 1); P(L0, -.4f, .45f); Cub(L0, -.4f, .45f, -.4f, .05f, .4f, .15f, .4f, -.2f); P(L0, .4f, -.3f); Cab(.4f, -.3f, 0, -1); break;
    case 10: Arc(TA, 0, .15f, .42f, -90, -180); Arc(A, 0, .15f, .42f, 10, -90); P(L1, .073f, -.264f); P(L1, 0, -.4f); Cab(0, -.4f, 0, -1); break;
    case 11: punto = .17f; P(L0, 0, .5f); P(L0, 0, -.35f); Cab(0, -.35f, 0, -1); break;
    case 12: if (recto || fin) { pinU = 0; pinV = -.35f; pinR = .36f; } else { P(L0, -.3f, 1); P(L0, -.3f, -.35f); Cab(-.3f, -.35f, 0, -1); pinU = .45f; pinV = -.1f; pinR = .24f; } break;
    case 13: {
      float X[4] = {cx - .62f * S, cx + .62f * S, cx + .42f * S, cx - .42f * S}, Y[4] = {cy + .05f * S, cy + .05f * S, cy + .42f * S, cy + .42f * S}; rellenar(X, Y, 4, BLANCO, al);
      float X2[4] = {cx - .28f * S, cx + .2f * S, cx + .2f * S, cx - .28f * S}, Y2[4] = {cy - .38f * S, cy - .38f * S, cy - .02f * S, cy - .02f * S}; rellenar(X2, Y2, 4, BLANCO, al); return;
    }
    default: if (a == 0) { P(L0, 0, 1); P(L0, 0, -.35f); Cab(0, -.35f, 0, -1); } else Giro(a, false);
  }
  if (T.n || TA.r > 0) figura(cx - k, cy - k, cx + k, cy + k, TEN, al * 0.5f, [=](float x, float y) { return fminf(T.d(x, y), TA.d(x, y)) - WT; });
  const float pX = cx + m * S * pinU, pY = cy + S * pinV, pR = S * pinR, dX = cx, dY = cy + .72f * S, dR = S * punto;
  figura(cx - k, cy - k, cx + k, cy + k, BLANCO, al, [=](float x, float y) {
    float d = fminf(fminf(L0.d(x, y), L1.d(x, y)), A.d(x, y)) - W / 2;
    if (cab) d = fminf(d, dTriangulo(x, y, hx[0], hy[0], hx[1], hy[1], hx[2], hy[2]) - S * .03f);
    if (dR > 0) d = fminf(d, dCirculo(x, y, dX, dY, dR));
    if (pR > 0) d = fminf(d, fmaxf(fminf(dCirculo(x, y, pX, pY, pR), dTriangulo(x, y, pX - pR * .87f, pY + pR * .5f, pX + pR * .87f, pY + pR * .5f, pX, pY + pR * 2.1f)), -dCirculo(x, y, pX, pY, pR * .42f)));
    return d; });
  if (f == 4 && giroN > 0) { char b[4]; snprintf(b, sizeof b, "%d", giroN); texto(b, cx, cy - .05f * S, .6f * S, BLANCO, al); }
}
static void nube(float cx, float cy, float r) {
  const bool sol = !strcmp(climaE, "despejado") && !climaNoche, luna = !strcmp(climaE, "despejado") && climaNoche;
  if (sol) { disco(cx, cy, r * 0.62f, Col{255, 208, 64}, 1); return; }
  if (luna) { figura(cx - r, cy - r, cx + r, cy + r, Col{236, 236, 214}, 1, [=](float x, float y) { return fmaxf(dCirculo(x, y, cx, cy, r * 0.7f), -dCirculo(x, y, cx + r * 0.38f, cy - r * 0.28f, r * 0.58f)); }); return; }
  const Col nb{238, 243, 252};
  disco(cx - r * 0.38f, cy + r * 0.12f, r * 0.42f, nb, 1); disco(cx + r * 0.08f, cy - r * 0.16f, r * 0.55f, nb, 1); disco(cx + r * 0.5f, cy + r * 0.14f, r * 0.38f, nb, 1);
  figura(cx - r, cy, cx + r, cy + r * 0.6f, nb, 1, [=](float x, float y) { return dCaja(x, y, cx + r * 0.06f, cy + r * 0.32f, r * 0.62f, r * 0.2f, r * 0.18f); });
  if (!strcmp(climaE, "lluvia") || !strcmp(climaE, "tormenta")) for (int i = 0; i < 3; i++) {
    float p = fmodf(tAhora * 1.6f + i * 0.37f, 1), gx = cx + (i - 1) * r * 0.42f, gy = cy + r * (0.62f + 0.5f * p);
    grueso(gx, gy, gx - r * 0.08f, gy + r * 0.2f, r * 0.1f, Col{120, 190, 255}, 1 - p * 0.8f);
  }
}
static void horaTexto(char *b, size_t n) {
  if (horaMin < 0) { b[0] = 0; return; }
  int m = (horaMin + (int)((tAhora - horaT) / 60)) % 1440, h = m / 60 % 12; snprintf(b, n, "%d:%02d", h == 0 ? 12 : h, m % 60);
}
static void metros(int m, char *b, size_t n) {
  if (m < 15) snprintf(b, n, "ya"); else if (m < 1000) snprintf(b, n, "%d m", (m + 5) / 10 * 10); else snprintf(b, n, "%d,%d km", m / 1000, m % 1000 / 100);
}

// El aro del giro, por el borde (como un "cargando"): se va llenando con el reloj desde 300 m y queda completo en el
// giro. Sólido, con las puntas redondas y un brillo suave; por lo lleno corre un destello de la salida a la punta.
static void aroBorde(float frac, const Col &c);
static void aroCuadro(float frac, const Col &c);
static void aroGiro(float frac) {
  static const Col COLS[4] = {{70, 220, 130}, {255, 140, 40}, {76, 139, 245}, {60, 210, 240}};
  if (aroColor < 0 || aroColor > 3) return;   // 4: sin aro
  const Col &c = hayAroLibre ? aroLibre : COLS[aroColor];
  if (placa18 || placa316) aroCuadro(frac, c); else aroBorde(frac, c);   // la cuadrada: el aro va por su borde cuadrado
}
// El mismo aro, para la 1.8 cuadrada: por el borde de un rectángulo de puntas redondas, desde arriba al centro y con el
// reloj. Solo se recorren las franjas del borde (no todo el cuadro). ponytail: sin puntas redondas, la que avanza es plana.
Caja aroCaja{7, 7, 441, 361, 38};   // por dónde va el aro en la cuadrada: el borde de la pantalla, o el del panel de vidrio
static void aroCuadro(float frac, const Col &c) {
  const Caja &k = aroCaja; const float rr = k.rr, w = 4, g = 8, cx = (k.x0 + k.x1) / 2, cy = (k.y0 + k.y1) / 2, hx = (k.x1 - k.x0) / 2 - rr, hy = (k.y1 - k.y0) / 2 - rr, arc = PI / 2 * rr;
  const float per = 4 * hx + 4 * hy + 4 * arc, lleno = per * lim(frac, 0, 1), brillo = fmodf(tAhora * 0.9f, 1) * lleno;
  const int ya = max(0, (int)(k.y0 - g - 1)), yb = min(FH, (int)(k.y1 + g + 2)), xL = max(0, (int)(k.x0 - g - 1)), xR = min(FW, (int)(k.x1 + g + 2));
  const int arriba = (int)(k.y0 + rr + g + 2), abajo = (int)(k.y1 - rr - g - 2);   // filas que tocan el aro de lado a lado (con las esquinas)
  for (int y = ya; y < yb; y++) {
    const bool entera = y < arriba || y >= abajo;
    for (int lado = 0; lado < (entera ? 1 : 2); lado++) {
      const int xa = entera ? xL : lado ? (int)(k.x1 - g - 2) : xL, xb = entera ? xR : lado ? xR : (int)(k.x0 + g + 2);
      for (int x = xa; x < xb; x++) {
        const float ax = x + .5f - cx, ay = y + .5f - cy, ex = fabsf(ax) - hx, ey = fabsf(ay) - hy;
        float d, s;                                              // d: distancia al borde; s: cuánto se ha recorrido hasta ahí
        if (ex > 0 && ey > 0) {                                  // una esquina
          d = raiz(ex * ex + ey * ey) - rr;
          if (ax > 0 && ay < 0) s = hx + atan2f(ex, ey) * rr;
          else if (ax > 0) s = hx + arc + 2 * hy + atan2f(ey, ex) * rr;
          else if (ay > 0) s = 3 * hx + 2 * arc + 2 * hy + atan2f(ex, ey) * rr;
          else s = 3 * hx + 3 * arc + 4 * hy + atan2f(ey, ex) * rr;
        } else if (ex > ey) {                                    // los lados
          d = ex - rr; s = ax > 0 ? hx + arc + (ay + hy) : 3 * hx + 3 * arc + 2 * hy + (hy - ay);
        } else {                                                 // arriba y abajo
          d = ey - rr; s = ay < 0 ? (ax >= 0 ? ax : per + ax) : hx + 2 * arc + 2 * hy + (hx - ax);
        }
        const float dd = fabsf(d); if (dd > g) continue;
        const float aro = lim(w + .5f - dd, 0, 1);
        const float a = s <= lleno ? fmaxf(aro, lim(1 - (dd - w) / (g - w), 0, 1) * 0.28f) : aro * 0.18f;
        if (a > 0.01f) mezclar(x, y, c, a);
        if (s <= lleno && aro > 0) { const float atras = brillo - s; if (atras >= 0 && atras < 90) mezclar(x, y, BLANCO, aro * 0.65f * (1 - atras / 90) * lim(w + .5f - dd - 1, 0, 1)); }
      }
    }
  }
}
static void aroBorde(float frac, const Col &c) {
  const float R = C - 7, w = 4, g = 8, lleno = 2 * PI * lim(frac, 0, 1), brillo = fmodf(tAhora * 0.9f, 1) * lleno;
  for (int y = 0; y < D; y++) {
    const float dy = y + .5f - C, ro = R + g, ri = R - g;
    if (fabsf(dy) >= ro) continue;
    const float xo = raiz(ro * ro - dy * dy), xi = fabsf(dy) < ri ? raiz(ri * ri - dy * dy) : 0;
    for (int lado = 0; lado < 2; lado++) {                     // la fila cruza el aro por la izquierda y por la derecha
      const int xa = (int)(lado ? C + xi : C - xo), xb = (int)(lado ? C + xo : C - xi) + 1;
      for (int x = max(0, xa); x < min(D, xb); x++) {
        const float dx = x + .5f - C, dd = fabsf(raiz(dx * dx + dy * dy) - R);
        float desde = atan2f(dy, dx) + PI / 2; if (desde < 0) desde += 2 * PI;   // 0 arriba, crece con el reloj
        const float aro = lim(w + .5f - dd, 0, 1);
        const float a = desde <= lleno ? fmaxf(aro, lim(1 - (dd - w) / (g - w), 0, 1) * 0.28f) : aro * 0.18f;
        if (a > 0.01f) mezclar(x, y, c, a);
        if (desde <= lleno && aro > 0) {                           // el destello: una estela de ~30° que va hacia la punta
          const float atras = brillo - desde;
          if (atras >= 0 && atras < 0.5f) mezclar(x, y, BLANCO, aro * 0.65f * (1 - atras / 0.5f) * lim(w + .5f - dd - 1, 0, 1));
        }
      }
    }
  }
  if (lleno <= 0) return;
  const float a0 = -PI / 2, a1 = -PI / 2 + lleno;                 // las puntas redondas y la que avanza, más clara
  disco(C + R * cosf(a0), C + R * sinf(a0), w, c, 1); disco(C + R * cosf(a1), C + R * sinf(a1), w, c, 1);
  disco(C + R * cosf(a1), C + R * sinf(a1), 2.6f, BLANCO, 0.85f);
}
// ---------------------------------------------------------------- las pantallas de los lados (se pasan con el dedo)
int pagina = 1;                                 // 0 el carro, 1 el mapa, 2 la música
static void puntos() {                          // abajo: en cuál de las tres va
  for (int k = 0; k < 3; k++) disco(C + (k - 1) * 16, 452, k == pagina ? 4.5f : 3.5f, BLANCO, k == pagina ? 0.95f : 0.35f);
}
static void fondoColor(const Col &a, const Col &b) { for (int y = 0; y < D; y++) { const float k = y / (float)D; fila(y, 0, D, Col{a.r + (b.r - a.r) * k, a.g + (b.g - a.g) * k, a.b + (b.b - a.b) * k}, 1); } }
static void tiempoTxt(float s, char *b, size_t n) { int t = (int)fmaxf(0, s); snprintf(b, n, "%d:%02d", t / 60, t % 60); }
// la música: la carátula como un disco que gira mientras suena, el aro de por dónde va, el nombre por la curva y los botones
static void paginaMusica() {
  if (porNueva && portada) {                    // el tinte del fondo: el color promedio de la carátula, oscuro
    porNueva = false; uint32_t r = 0, g = 0, b = 0;
    for (int i = 0; i < POR * POR; i += 7) { const uint16_t p = portada[i]; r += (p >> 11) << 3; g += ((p >> 5) & 63) << 2; b += (p & 31) << 3; }
    const int n = POR * POR / 7 + 1; porTinte = Col{r / (float)n, g / (float)n, b / (float)n};
  }
  const Col t = porOk ? porTinte : Col{70, 30, 110};
  fondoColor(Col{t.r * 0.42f + 6, t.g * 0.42f + 6, t.b * 0.42f + 10}, Col{t.r * 0.16f + 4, t.g * 0.16f + 4, t.b * 0.16f + 8});
extern float biselF;
  const float pos = biselF >= 0 ? biselF * musDur : musSuena ? musPos + (tAhora - musT) : musPos, frac = musDur > 0 ? lim(pos / musDur, 0, 1) : 0;
  static float vuelta = 0; if (musSuena) vuelta += dtCuadro * 0.22f;   // gira despacio (y parejo) solo mientras suena
  if (porOk && portada) {
    if (!vela) vineta();                          // (arma la tabla de la orilla)
    const float RR = C - 1, k = (POR / 2 - 1) / RR;   // con zoom: el círculo de la pantalla cabe dentro de la carátula
    const int32_t cs = (int32_t)(cosf(vuelta) * k * 65536), sn = (int32_t)(sinf(vuelta) * k * 65536), mid = (POR / 2) << 16; const int m = D / 2;
    for (int y = 0; y < D; y++) {
      const int dy = y - m, hx = (int)(RR * RR) - dy * dy; if (hx <= 0) continue;
      const int w = (int)raiz(hx), xa = max(0, m - w), xb = min(D - 1, m + w);
      const int abajo = y > 300 ? (int)(36.f * (y - 300) / (D - 300)) : 0;   // abajo se oscurece para los botones
      int32_t u = mid + (xa - m) * cs + dy * sn, v = mid - (xa - m) * sn + dy * cs;
      uint16_t *f = fb + y * D; const uint8_t *vl = vela + y * D;
      for (int x = xa; x <= xb; x++, u += cs, v -= sn) {
        const int sx = u >> 16, sy = v >> 16;
        uint16_t p = (sx >= 0 && sy >= 0 && sx < POR && sy < POR) ? portada[sy * POR + sx] : 0;
        const int a = min(64, vl[x] + abajo);
        if (a) { const int r = (p >> 11) * (64 - a) >> 6, g = ((p >> 5) & 63) * (64 - a) >> 6, b = (p & 31) * (64 - a) >> 6; p = (uint16_t)((r << 11) | (g << 5) | b); }
        f[x] = p;
      }
    }
  } else {
    disco(C, C - 30, 100, Col{t.r * 0.6f, t.g * 0.6f, t.b * 0.6f}, 1);
    textoFilo(musTit[0] ? "Bajando la carátula" : "Pon música", C, C - 30, musTit[0] ? 18 : 24, BLANCO);
  }
  if (musDur > 0) aroBorde(frac, Col{255, 120, 200});
  if (musTit[0]) textoArco(musTit, 200, -90, 26, BLANCO, false);
  if (musArt[0]) textoArco(musArt, 176, -90, 16, Col{225, 210, 255}, false);
  if (musDur > 0) { char a[12], b[12], c[28]; tiempoTxt(pos, a, sizeof a); tiempoTxt(musDur, b, sizeof b); snprintf(c, sizeof c, "%s / %s", a, b); textoFilo(c, C, 396, 22, BLANCO); }
}
// el carro: el gato de la pila, igual al de Mascota Auto (de vidrio, con el líquido vivo) y debajo los km que quedan (WLTP)
static const float GATO[36][2] = {{16.5f, 6.2f}, {14.8f, 5.4f}, {13.4f, 5.5f}, {12.5f, 6.5f}, {12.0f, 8.4f}, {8.2f, 43.0f}, {7.8f, 50.9f}, {8.7f, 58.5f}, {10.7f, 65.6f}, {13.9f, 72.1f}, {18.0f, 77.9f}, {23.0f, 82.9f}, {28.8f, 86.9f}, {35.3f, 89.9f}, {42.4f, 91.8f}, {50.0f, 92.5f}, {57.6f, 91.8f}, {64.7f, 89.9f}, {71.2f, 86.9f}, {77.0f, 82.9f}, {82.0f, 77.9f}, {86.1f, 72.1f}, {89.3f, 65.6f}, {91.3f, 58.5f}, {92.2f, 50.9f}, {91.8f, 43.0f}, {88.0f, 8.4f}, {87.5f, 6.5f}, {86.6f, 5.5f}, {85.2f, 5.4f}, {83.5f, 6.2f}, {64.5f, 20.6f}, {57.2f, 18.7f}, {50.0f, 18.0f}, {42.8f, 18.6f}, {35.5f, 20.6f}};
static void paginaCarro() {
  fondoColor(Col{14, 26, 62}, Col{8, 16, 42});
  if (pilaB < 0) { textoFilo("Abre Mascota Auto", C, 210, 24, BLANCO); texto("para ver la pila del carro", C, 246, 17, Col{200, 212, 240}); return; }
  const int pc = (int)lim(pilaB, 0, 100), N = 36;
  const float sc = 2.6f, ox = C - 50 * sc, oy = 52; float px[N], py[N];
  for (int i = 0; i < N; i++) { px[i] = ox + GATO[i][0] * sc; py[i] = oy + GATO[i][1] * sc; }
  // los colores del líquido, los mismos del gato del carro (verde, amarillo bajo 35 %, rojo bajo 15 %)
  const Col c0 = pc < 15 ? Col{255, 154, 138} : pc < 35 ? Col{255, 224, 138} : Col{168, 255, 203}, c1 = pc < 15 ? Col{240, 68, 58} : pc < 35 ? Col{245, 165, 36} : Col{47, 196, 122};
  const float late = pilaCarga ? 0.5f + 0.5f * sinf(tAhora * 6) : 0;
  if (pilaCarga) for (int k = 3; k >= 1; k--) { float qx[N], qy[N]; for (int i = 0; i < N; i++) { qx[i] = C + (px[i] - C) * (1 + 0.025f * k); qy[i] = oy + 48 * sc + (py[i] - oy - 48 * sc) * (1 + 0.025f * k); } rellenar(qx, qy, N, c1, 0.1f + 0.08f * late); }
  { float qx[N], qy[N]; for (int i = 0; i < N; i++) { qx[i] = px[i]; qy[i] = py[i] + 6; } rellenar(qx, qy, N, Col{3, 10, 44}, 0.35f); }   // la sombra
  rellenar(px, py, N, Col{20, 48, 153}, 0.6f); rellenar(px, py, N, BLANCO, 0.18f);   // el vidrio
  // el líquido vivo: ondea, se ladea con lo que siente Mapi (su acelerómetro); cargando, más olas y burbujas
  const float nivel = oy + (92.5f - 83.5f * pc / 100.f) * sc, fondoG = oy + 93 * sc;
  static float ladeo = 0; ladeo += (lim(gravedad.x * 45, -16, 16) - ladeo) * 0.25f;
  const float fase = tAhora * (pilaCarga ? 4.2f : 2.4f), amp = pilaCarga ? 5 : 3.5f;
  auto sup = [&](float x) { return nivel + ladeo * (x - C) / 120 + amp * sinf(x * 0.045f + fase) + amp * 0.45f * sinf(x * 0.1f - fase * 1.3f); };
  for (int y = (int)fmaxf(0, nivel - 26); y < (int)fondoG && y < D; y++) {
    const float yc = y + 0.5f; float xs[16]; int m = 0;
    for (int i = 0; i < N && m < 16; i++) { const int j = (i + 1) % N; if ((py[i] <= yc) != (py[j] <= yc)) xs[m++] = px[i] + (yc - py[i]) * (px[j] - px[i]) / (py[j] - py[i]); }
    for (int i = 1; i < m; i++) { const float v = xs[i]; int j = i; while (j > 0 && xs[j - 1] > v) { xs[j] = xs[j - 1]; j--; } xs[j] = v; }
    const float k = lim((yc - oy - 20 * sc) / (76 * sc), 0, 1);
    const Col cl{c0.r + (c1.r - c0.r) * k, c0.g + (c1.g - c0.g) * k, c0.b + (c1.b - c0.b) * k};
    for (int q = 0; q + 1 < m; q += 2) for (int x = (int)ceilf(xs[q]); x <= (int)xs[q + 1] && x < D; x++) {
      const float d = yc - sup(x + 0.5f);
      if (d >= 0) mezclar(x, y, cl, lim(d + 0.5f, 0, 1));
      if (d > -2.2f && d < 1.4f) mezclar(x, y, BLANCO, 0.55f * (1 - fabsf(d + 0.4f) / 1.8f));   // el brillo de la superficie
    }
  }
  if (pilaCarga) for (int i = 0; i < 5; i++) {   // burbujas que suben
    const float alto = fondoG - 8 - nivel, sube = fmodf(tAhora * 40 + i * 31, fmaxf(10, alto)), bx = C - 60 + i * 30 + 5 * sinf(fase + i);
    disco(bx, fondoG - 8 - sube, 3 + (i % 2), BLANCO, 0.7f * (1 - sube / fmaxf(10, alto)));
  }
  // el brillo de arriba y el borde de luz
  figura(ox + 4 * sc, oy + 6 * sc, ox + 96 * sc, oy + 38 * sc, BLANCO, 0.16f, [=](float x, float y) { return (raiz((x - C) * (x - C) / (44 * sc * 44 * sc) + (y - oy - 22 * sc) * (y - oy - 22 * sc) / (16 * sc * 16 * sc)) - 1) * 16 * sc; });
  for (int i = 0; i < N; i++) { const int j = (i + 1) % N; grueso(px[i], py[i], px[j], py[j], 5, BLANCO, 0.95f); }
  // el número adentro (más arriba), el % debajo y abajo del gato los km que quedan
  char b[24]; snprintf(b, sizeof b, "%d", pc);
  textoFilo(b, C - (pilaCarga ? 12 : 0), oy + 60 * sc, pc == 100 ? 66 : 78, BLANCO);
  texto("%", C, oy + 79 * sc, 28, BLANCO, 0.92f);
  if (pilaCarga) {                                   // el rayito, que late
    const float rx = C + anchoTexto(b, 78) / 2 + 4, ry = oy + 56 * sc, z = 2.2f * (0.92f + 0.14f * late);
    float qx[6] = {rx + 2.5f * z, rx - 6.5f * z, rx - z, rx - 3.5f * z, rx + 6.5f * z, rx + z}, qy[6] = {ry - 11 * z, ry + 2 * z, ry + 2 * z, ry + 11 * z, ry - 3 * z, ry - 3 * z};
    rellenar(qx, qy, 6, Col{255, 247, 194}, 1);
  }
  if (pilaWltp >= 0) { snprintf(b, sizeof b, "%d km", pilaWltp); textoFilo(b, C, fondoG + 40, 34, BLANCO); }
  else if (kmPila() >= 0) { snprintf(b, sizeof b, "%d km", kmPila()); textoFilo(b, C, fondoG + 40, 34, BLANCO); }
  if (pilaCarga && pilaKw > 0.3f) { snprintf(b, sizeof b, "%.1f kW", pilaKw); for (char *q = b; *q; q++) if (*q == '.') *q = ','; texto(b, C, fondoG + 76, 20, Col{255, 236, 150}); }
}
static void altTexto(char *b, size_t n) { if (altura >= 1000) snprintf(b, n, "%d.%03d m", altura / 1000, altura % 1000); else snprintf(b, n, "%d m", altura); }
// abajo, en las dos pantallas: lo que alcanza la pila con el consumo de ahora (o la carga) y la altura por la curva
static void datosAbajo(bool conKm) {
  char b[40];
  if (pilaCarga) {
    snprintf(b, sizeof b, pilaKw > 0.3f ? "Cargando %.1f kW" : "Cargando", pilaKw); for (char *p = b; *p; p++) if (*p == '.') *p = ',';
    const float w = anchoTexto(b, 21), x0 = C - (w + 24) / 2; icoRayo(x0 + 8, 392, 11); texto(b, x0 + 24, 392, 21, BLANCO, 1, true);
  } else if (conKm && kmPila() >= 0) {
    char p[16] = ""; if (pilaProm > 0) { snprintf(p, sizeof p, "%.1f kWh", pilaProm); for (char *q = p; *q; q++) if (*q == '.') *q = ','; }
    snprintf(b, sizeof b, "%d km", kmPila());
    const float w1 = anchoTexto(b, 22), w2 = p[0] ? anchoTexto(p, 15) + 8 : 0, x0 = C - (w1 + w2 + 24) / 2;
    icoRayo(x0 + 8, 392, 11); texto(b, x0 + 24, 392, 22, BLANCO, 1, true);
    if (p[0]) texto(p, x0 + 32 + w1, 393, 15, Col{205, 218, 255}, 1, true);
  }
  if (altura > -1000) {
    altTexto(b, sizeof b); float x, y;
    textoArco(b, 200, 85, 19, Col{205, 218, 255}, true); enAng(85 + angTexto(b, 19, 200) / 2 + 6, 200, x, y); icoMonte(x, y, 10);
  }
}
uint32_t tFondo, tMapa, tVela;   // cuánto tarda cada parte del cuadro (se ve mandando t por el cable)
// La 1.8 cuadrada, acostada (448 x 368): a la izquierda una franja con la flecha, los metros y los datos; a la derecha
// el mapa. Solo el mapa: las pantallas del carro y de la música son redondas (ponytail: pasarlas a la cuadrada si se usan).
// una letra con sombrita (una copia oscura corrida 2 px): para leerse sobre el mapa sin franja de fondo; mucho más barata que textoFilo
static void textoS(const char *s, float x, float cy, float tam, const Col &c, float alfa = 1, bool izq = false, float cabe = 1e9f) {
  texto(s, x + 2, cy + 2, tam, Col{0, 0, 0}, alfa * 0.65f, izq, cabe); texto(s, x, cy, tam, c, alfa, izq, cabe);
}
// El panel de vidrio de la cuadrada (estilo liquid glass): el mapa de detrás desenfocado, un poco aclarado, con un brillo
// arriba y el borde fino claro. El desenfoque es una caja de 13 x 13 en dos pasadas (de lado y de alto), en enteros sobre
// el 5-6-5 y con sumas que corren: cuesta lo mismo con cualquier tamaño. ponytail: una sola caja (se nota algo cuadrada);
// si sobra tiempo, repetirla se parece más a un desenfoque de verdad.
uint16_t *vidrioTmp; uint32_t tVidrio;
static void vidrio(const Caja &k) {
  const int x0 = max(0, (int)k.x0), y0 = max(0, (int)k.y0), x1 = min(FW, (int)k.x1), y1 = min(FH, (int)k.y1), w = x1 - x0, h = y1 - y0, R = 6, inv = 65536 / (2 * R + 1);
  if (w <= 0 || h <= 0 || w > 448) return;
  if (!vidrioTmp) vidrioTmp = (uint16_t *)ps_malloc(448 * 448 * 2);
  if (!vidrioTmp) return;
  auto cl = [](int v, int n) { return v < 0 ? 0 : v >= n ? n - 1 : v; };
  for (int y = 0; y < h; y++) {                                  // de lado: del cuadro a la memoria aparte
    const uint16_t *f = fb + (y0 + y) * FW + x0; uint16_t *o = vidrioTmp + y * w; int r = 0, g = 0, b = 0;
    for (int i = -R; i <= R; i++) { const uint16_t p = f[cl(i, w)]; r += p >> 11; g += (p >> 5) & 63; b += p & 31; }
    for (int x = 0; x < w; x++) {
      o[x] = (uint16_t)((((r * inv) >> 16) << 11) | (((g * inv) >> 16) << 5) | ((b * inv) >> 16));
      const uint16_t q = f[cl(x - R, w)], p = f[cl(x + R + 1, w)];
      r += (p >> 11) - (q >> 11); g += ((p >> 5) & 63) - ((q >> 5) & 63); b += (p & 31) - (q & 31);
    }
  }
  static int sr[448], sg[448], sb[448];                          // de alto: una suma por columna, avanzando fila por fila
  for (int x = 0; x < w; x++) { sr[x] = sg[x] = sb[x] = 0; for (int i = -R; i <= R; i++) { const uint16_t p = vidrioTmp[cl(i, h) * w + x]; sr[x] += p >> 11; sg[x] += (p >> 5) & 63; sb[x] += p & 31; } }
  const float rr = k.rr;
  for (int y = 0; y < h; y++) {
    const float dy = y < rr ? rr - y - .5f : y >= h - rr ? y - (h - rr) + .5f : 0;   // las puntas redondas: allá no se desenfoca
    const int in = dy > 0 ? (int)ceilf(rr - raiz(rr * rr - dy * dy)) : 0;
    const int A = (int)(256 * (0.07f + 0.16f * fmaxf(0, 1 - y / 110.f) + 0.05f * fmaxf(0, 1 - (h - y) / 40.f)));   // aclarado: más arriba (el brillo) y un poco abajo
    uint16_t *f = fb + (y0 + y) * FW + x0;
    for (int x = in; x < w - in; x++) {
      int r = (sr[x] * inv) >> 16, g = (sg[x] * inv) >> 16, b = (sb[x] * inv) >> 16;
      r += ((31 - r) * A) >> 8; g += ((63 - g) * A) >> 8; b += ((31 - b) * A) >> 8;
      f[x] = (uint16_t)((r << 11) | (g << 5) | b);
    }
    const uint16_t *q = vidrioTmp + cl(y - R, h) * w, *p = vidrioTmp + cl(y + R + 1, h) * w;
    for (int x = 0; x < w; x++) { sr[x] += (p[x] >> 11) - (q[x] >> 11); sg[x] += ((p[x] >> 5) & 63) - ((q[x] >> 5) & 63); sb[x] += (p[x] & 31) - (q[x] & 31); }
  }
  // el borde fino (1,5 px), más claro arriba; solo se recorren las franjas del borde
  const float cx = (k.x0 + k.x1) / 2, cy = (k.y0 + k.y1) / 2, hw = (k.x1 - k.x0) / 2, hh = (k.y1 - k.y0) / 2;
  for (int y = max(0, y0 - 1); y < min(FH, y1 + 1); y++) {
    const bool entera = y < y0 + rr + 2 || y >= y1 - rr - 2;
    const float alfa = y < cy ? 0.32f + 0.36f * fmaxf(0, 1 - (y - k.y0) / hh) : 0.32f;
    for (int lado = 0; lado < (entera ? 1 : 2); lado++) {
      const int xa = entera ? max(0, x0 - 1) : lado ? x1 - 3 : max(0, x0 - 1), xb = entera ? min(FW, x1 + 1) : lado ? min(FW, x1 + 1) : x0 + 3;
      for (int x = xa; x < xb; x++) {
        const float d = dCaja(x + .5f, y + .5f, cx, cy, hw, hh, rr), cob = lim(1.25f - fabsf(d + .75f), 0, 1);
        if (cob > 0) mezclar(x, y, BLANCO, cob * alfa);
      }
    }
  }
}
static void pintarCuadrada() {
  const int L = 172; const Col BARRA{30, 42, 108}, TENUE{170, 185, 230};
  uint32_t t0 = millis(); fondo(); tFondo = millis() - t0;
  if (otaTotal) {
    char p[24]; snprintf(p, sizeof p, "%d %%", (int)(100.f * otaHecho / otaTotal));
    textoFilo("Actualizando", FW / 2, 150, 40, BLANCO); textoFilo(p, FW / 2, 210, 56, BLANCO); return;
  }
  const bool nav = giroDir[0] && tAhora - ultimoMsg < 180;
  rutaVisible = nav;
  mapaCx = L + (FW - L) * 0.5f; const float cyCarro = FH * 0.72f;
  t0 = millis(); mapa(cyCarro); tMapa = millis() - t0;
  carrito(mapaCx, cyCarro);
  // los datos van en un panel de vidrio: el mapa se sigue viendo detrás (desenfocado) y las letras llevan su sombrita (textoS)
  const Caja panel{8, 8, L - 4.f, FH - 8.f, 22}; aroCaja = panel;   // el aro del giro va por el borde del panel
  t0 = millis(); vidrio(panel); tVidrio = millis() - t0;
  const float cx = L / 2.f; char b[40];
  // cada dato en dos renglones: el nombre chiquito y debajo el número grande (se lee de reojo)
  const float k = tamLetra, paso = 20 + 30 * k;   // los números con el tamaño que se escoja en la app (si no caben, texto los achica)
  auto dato = [&](float y, const char *e, const char *v) { textoS(e, 18, y, 14, TENUE, 1, true); textoS(v, 18, y + 9 + 15 * k, 30 * k, BLANCO, 1, true, L - 30); };
  auto alto = [&](float y, const char *v) { icoMonte(30, y, 13); textoS(v, 50, y, 30 * k, BLANCO, 1, true, L - 60); };   // la altura: el montecito basta, sin la palabra
  if (nav) {
    const int gm = giroM >= 0 ? max(0, giroM - (int)(raiz(velX * velX + velY * velY) * (tAhora - giroT))) : -1;
    if (!strcmp(giroDir, "fin")) snprintf(b, sizeof b, giroM >= 0 && giroM > 15 ? "Llegando" : "Llegaste"); else if (gm >= 0) metros(gm, b, sizeof b); else b[0] = 0;
    if (gm >= 0 && gm <= 300 && strcmp(giroDir, "fin")) aroGiro(1 - gm / 300.f);   // el aro cuadrado: se llena desde 300 m del giro
    flecha(cx, 72, 110, giroDir);   // la flecha grande: ocupa casi todo el ancho del panel
    if (b[0]) textoS(b, cx, 162, 44 * k, BLANCO, 1, false, L - 24);
    // la calle o la instrucción ("Dirígete al nordeste…") no se alcanzaba a leer en el carro: la flecha basta
    fila(190, 22, L - 22, BLANCO, 0.28f);
    char t[24] = ""; if (faltaT >= 0) { if (faltaT < 60) snprintf(t, sizeof t, "%d min", faltaT); else snprintf(t, sizeof t, "%d h %02d", faltaT / 60, faltaT % 60); }
    char km[16] = ""; if (faltaM >= 15) metros(faltaM, km, sizeof km);
    // los km que faltan con número grande, luego los minutos y la hora de llegada; abajo el marco tapa unos píxeles:
    // cada renglón entra solo si cabe entero
    const float fondoUtil = FH - 24; float y = 204;
    auto cabe = [&](float y) { return y + 9 + 30 * k <= fondoUtil; };
    if (km[0]) { dato(y, "Faltan", km); y += paso; }
    if (t[0] && cabe(y)) { dato(y, "Llegas en", t); y += paso; }
    if (llegaTxt[0] && cabe(y)) dato(y, "Llegada", llegaTxt);
    if (altura > -1000) {   // la altura abajo a la derecha del mapa, lejos del carrito y del panel
      char a[16]; altTexto(a, sizeof a);
      const float s = 26, x = FW - 16 - anchoTexto(a, s), ya = FH - (conectado ? 26 : 50);
      icoMonte(x - 20, ya, 12); textoS(a, x, ya, s, BLANCO, 1, true);
    }
  } else {                                                   // sin ruta: la hora grande, el clima, la calle, la pila y la altura
    horaTexto(b, sizeof b);
    if (b[0]) textoS(b, cx, 66, 58 * k, BLANCO, 1, false, L - 16);
    if (climaG > -1000) { snprintf(b, sizeof b, "%d°", climaG); nube(cx - 36, 132, 24); textoS(b, cx + 22, 132, 38 * k, BLANCO, 1, false, L / 2.f); }
    if (climaLugar[0]) textoS(climaLugar, cx, 172, 21, Col{205, 218, 255}, 1, false, L - 16);
    fila(196, 22, L - 22, BLANCO, 0.28f);
    float y = 224;
    if (calleAhora[0]) { textoS(calleAhora, cx, y, 16, Col{205, 218, 255}, 1, false, L - 20); y += 40; }
    if (pilaCarga) { snprintf(b, sizeof b, pilaKw > 0.3f ? "%.1f kW" : "Sí", pilaKw); for (char *q = b; *q; q++) if (*q == '.') *q = ','; dato(y, "Cargando", b); y += paso; }
    else if (kmPila() >= 0) { snprintf(b, sizeof b, "%d km", kmPila()); dato(y, "Alcanza", b); y += paso; }
    if (altura > -1000) { altTexto(b, sizeof b); alto(y + 12, b); }
  }
  if (limV > 0) {   // el límite de velocidad, arriba a la derecha del mapa
    const float sx = FW - 40, sy = 40, r = 27, late = limX ? 0.5f + 0.5f * sinf(tAhora * 9) : 0;
    if (limX) disco(sx, sy, r + 8, Col{232, 69, 60}, 0.25f + 0.35f * late);
    disco(sx, sy, r, Col{232, 40, 40}, 1); disco(sx, sy, r - 5.5f, BLANCO, 1);
    char v[6]; snprintf(v, sizeof v, "%d", limV); texto(v, sx, sy, limV >= 100 ? 20 : 24, Col{20, 20, 24});
  }
  if (!conectado) textoFilo("buscando el celular…", mapaCx, FH - 18, 15, Col{200, 210, 235});
}
// el clima como parte del paisaje (sobre el mapa, antes del panel): sol, nubes que pasan, lluvia, tormenta con relámpagos,
// niebla, nieve y estrellas de noche. Todo suave para no tapar el mapa. ponytail: se ajusta a ojo con la barra en la mano.
uint8_t *solVela;   // cuánto aclara el sol cada pixel de la franja de arriba (se calcula una vez)
static void velo(int y0, int y1, const Col &c, float a0, float a1) {   // una franja que se desvanece de a0 (arriba) a a1 (abajo)
  for (int y = y0; y < y1; y++) fila(y, 0, 574, c, a0 + (a1 - a0) * (y - y0) / (float)(y1 - y0));
}
static void gotas(int n, float vel, float largo, float a) {
  for (int i = 0; i < n; i++) {
    const float v = vel + (i * 37) % 120, x0 = (i * 97) % 640, y = fmodf(tAhora * v + i * 53, 340) - 20, x = x0 - (y + 20) * 0.25f;
    for (int j = 0; j < largo; j++) mezclar((int)(x - j * 0.25f), (int)(y + j), Col{190, 210, 255}, a * (1 - j / largo));
  }
}
static void nubes(float a) {   // tres nubes grandes y suaves que cruzan despacio por arriba
  for (int i = 0; i < 3; i++) {
    const float x = fmodf(tAhora * (6 + i * 3) + i * 230, 760) - 120, y = 26 + i * 22;
    disco(x, y, 34, Col{200, 210, 230}, a); disco(x + 40, y - 12, 42, Col{200, 210, 230}, a); disco(x + 86, y, 32, Col{200, 210, 230}, a);
  }
}
static void climaBarra() {
  const char *e = climaE;
  if (!strcmp(e, "despejado") && !climaNoche) {   // el sol: asomado arriba a la izquierda (lejos de la calle del centro) y su resplandor
    // el sol cruza de izquierda (6 a. m.) a derecha (6 p. m.) por arriba: más alto al mediodía, más abajo al amanecer y la tarde
    const int m = minutosDia(); const float f = m < 0 ? 0.1f : lim((m - 360) / 720.f, 0, 1), sx = 20 + f * 534, sy = 34 - 46 * sinf(PI * f);
    constexpr int SW = 600, SH = 170;
    if (!solVela) {   // el resplandor, centrado en la columna 300 de la franja: se corre con el sol
      solVela = (uint8_t *)ps_malloc(SW * SH);
      if (solVela) for (int y = 0; y < SH; y++) for (int x = 0; x < SW; x++) {
        const float dx = (x - 300) / 300.f, dy = y / 170.f, d = raiz(dx * dx + dy * dy);
        solVela[y * SW + x] = (uint8_t)(255 * fmaxf(0, 1 - d) * fmaxf(0, 1 - d) * 0.5f);
      }
    }
    const int ox = (int)sx - 300, oy = (int)sy;
    if (solVela) for (int y = max(0, oy); y < min(FH, oy + SH); y++) for (int x = max(0, ox); x < min(574, ox + SW); x++) {
      const uint8_t v = solVela[(y - oy) * SW + (x - ox)]; if (v) mezclar(x, y, Col{255, 190, 100}, v / 255.f);
    }
    disco(sx, sy, 42, Col{255, 214, 90}, 0.95f);
  } else if (!strcmp(e, "nubes")) nubes(0.16f);
  else if (!strcmp(e, "lluvia")) { nubes(0.12f); gotas(60, 260, 18, 0.5f); }
  else if (!strcmp(e, "tormenta")) {
    nubes(0.18f); gotas(90, 320, 22, 0.55f);
    const float t = fmodf(tAhora, 7.f); if (t < 0.12f || (t > 0.25f && t < 0.33f)) velo(0, 200, BLANCO, 0.35f, 0);   // el relámpago: dos destellos cada 7 s
  } else if (!strcmp(e, "niebla")) velo(0, 220, Col{170, 180, 200}, 0.45f, 0);
  else if (!strcmp(e, "nieve")) {
    for (int i = 0; i < 50; i++) {   // copos que caen despacio y se mecen
      const float y = fmodf(tAhora * (28 + i % 17) + i * 41, 330) - 10, x = (i * 113) % 570 + 8 * sinf(tAhora * 1.3f + i);
      disco(x, y, 2.2f, BLANCO, 0.7f);
    }
  }
  if (climaNoche && strcmp(e, "niebla") && strcmp(e, "nubes"))   // de noche: unas estrellas quietas arriba
    for (int i = 0; i < 22; i++) { const int x = (i * 131) % 570, y = 6 + (i * 47) % 70; mezclar(x, y, BLANCO, 0.6f); mezclar(x + 1, y, BLANCO, 0.35f); }
}
// La barra de 3.16 (820 x 320 acostada). Diseño aprobado el 30 nov y revisado el 9 dic con Neon y las ideas del usuario
// (Drive: Mapi 3.16 (diseño), propuesta_v3.png): el mapa en todo el ancho con el clima como paisaje; a la izquierda la
// flecha grande, que en los últimos 300 m se llena de abajo arriba, y los metros; arriba al centro la calle; a la derecha
// un panel de vidrio con un dato por puesto fijo (la batería no cambia de renglón). Sin ruta: la hora a la izquierda y el
// clima grande arriba al centro con la zona.
static void icoPin(float cx, float cy, float r) {   // los km que faltan al destino
  const Col c{150, 190, 255}; disco(cx, cy - r * .25f, r * .62f, c, 1);
  float px[3] = {cx - r * .55f, cx + r * .55f, cx}, py[3] = {cy, cy, cy + r}; rellenar(px, py, 3, c, 1);
  disco(cx, cy - r * .25f, r * .25f, Col{10, 14, 32}, 1);
}
static void pintarBarra() {
  modoDia = esDeDia();
  uint32_t t0 = millis(); fondo(); tFondo = millis() - t0;
  if (otaTotal) {   // actualizando: solo el fondo oscuro y el número (mientras graba, la pantalla salta; así casi no se nota)
    char p[24]; snprintf(p, sizeof p, "%d %%", (int)(100.f * otaHecho / otaTotal));
    textoFilo("Actualizando", FW / 2, 120, 40, BLANCO); textoFilo(p, FW / 2, 190, 56, BLANCO); return;
  }
  const bool nav = conectado && giroDir[0] && tAhora - ultimoMsg < 180;   // sin el celular la ruta no se queda congelada
  rutaVisible = nav;
  mapaCx = 428; const float cyCarro = FH * 0.84f;
  t0 = millis(); mapa(cyCarro); tMapa = millis() - t0;
  climaBarra();
  carrito(mapaCx, cyCarro);
  const Caja panel{574, 14, FW - 14.f, FH - 14.f, 20};
  t0 = millis(); vidrio(panel); tVidrio = millis() - t0;
  const float k = tamLetra, xi = 602, xt = 628, cabe = FW - 26 - xt; char b[40];
  const Col TENUE{195, 210, 238}, CLARO{238, 244, 255};
  auto renglon = [&](float y, void (*ico)(float, float, float), const char *v, float tam, const Col &c) {
    if (!v[0]) return; ico(xi, y, 14 * k); textoS(v, xt, y, tam * k, c, 1, true, cabe);
  };
  if (nav) {
    const int gm = giroM >= 0 ? max(0, giroM - (int)(raiz(velX * velX + velY * velY) * (tAhora - giroT))) : -1;
    const bool fin = !strcmp(giroDir, "fin");
    if (fin) snprintf(b, sizeof b, gm > 15 ? "Llegando" : "Llegaste"); else if (gm >= 0) metros(gm, b, sizeof b); else b[0] = 0;
    // la flecha: lejos, entera; en los últimos 300 m queda tenue y se llena de abajo arriba hasta el giro
    const float FK = 190, FY = 126;
    if (!fin && gm >= 0 && gm <= 300) {
      flecha(150, FY, FK, giroDir, 0.3f); const float sube = 1 - gm / 300.f;
      recorteY = (int)(FY + FK * 0.55f - FK * 1.17f * sube);
      flecha(150, FY, FK, giroDir); recorteY = 0;
    } else flecha(150, FY, FK, giroDir);
    if (b[0]) textoS(b, 150, 280, 52 * k, BLANCO, 1, false, 268);
    if (giroCalle[0]) textoS(giroCalle, 428, 30, 28, CLARO, 1, false, 280);
    char t[24] = ""; if (faltaT >= 0) { if (faltaT < 1) snprintf(t, sizeof t, "1 min"); else if (faltaT < 60) snprintf(t, sizeof t, "%d min", faltaT); else snprintf(t, sizeof t, "%d h %02d", faltaT / 60, faltaT % 60); }
    char ll[12]; strlcpy(ll, llegaTxt, sizeof ll); for (char *q = ll; *q; q++) if (*q == ' ') { *q = 0; break; }   // "4:32 p. m." → "4:32"
    char km[16] = ""; if (faltaM >= 15) metros(faltaM, km, sizeof km);
    char pk[16] = ""; if (pilaCarga && pilaKw > 0.3f) { snprintf(pk, sizeof pk, "%.1f kW", pilaKw); for (char *q = pk; *q; q++) if (*q == '.') *q = ','; }
    else if (kmPila() >= 0) snprintf(pk, sizeof pk, "%d km", kmPila());
    // cada dato en su puesto: si uno falta, el renglón queda vacío y los demás no se mueven
    renglon(58, icoArena, t, 36, BLANCO); renglon(126, icoLlegada, ll, 36, BLANCO); renglon(194, icoPin, km, 30, TENUE); renglon(262, icoRayo, pk, 34, BLANCO);
  } else {
    horaTexto(b, sizeof b);
    if (b[0]) textoS(b, 150, 132, 76 * k, BLANCO, 1, false, 268);
    if (calleAhora[0]) textoS(calleAhora, 150, 212, 28, CLARO, 1, false, 268);
    if (climaG > -1000 && conectado) {   // el clima grande arriba al centro, con la zona debajo
      char c[16]; snprintf(c, sizeof c, "%d°", climaG);
      const float w = anchoTexto(c, 44), x0 = 428 - (w + 44) / 2;
      nube(x0 + 18, 42, 20); textoS(c, x0 + 44, 42, 44, BLANCO, 1, true);
      if (climaLugar[0]) textoS(climaLugar, 428, 88, 22, CLARO, 1, false, 280);
    }
    char pk[16] = ""; if (pilaCarga) { snprintf(pk, sizeof pk, pilaKw > 0.3f ? "%.1f kW" : "Carga", pilaKw); for (char *q = pk; *q; q++) if (*q == '.') *q = ','; }
    else if (kmPila() >= 0) snprintf(pk, sizeof pk, "%d km", kmPila());
    char a[16] = ""; if (altura > -1000) altTexto(a, sizeof a);
    renglon(110, icoRayo, pk, 40, BLANCO); renglon(210, icoMonte, a, 34, TENUE);
  }
  if (limV > 0) {   // el límite de velocidad, al lado del carro (más grande; el latido lento para que a 5 cuadros/s no parpadee)
    const float sx = 528, sy = 262, r = 34, late = limX ? 0.5f + 0.5f * sinf(tAhora * 3.5f) : 0;
    if (limX) disco(sx, sy, r + 8, Col{232, 69, 60}, 0.25f + 0.35f * late);
    disco(sx, sy, r, Col{232, 40, 40}, 1); disco(sx, sy, r - 6.5f, BLANCO, 1);
    char v[6]; snprintf(v, sizeof v, "%d", limV); texto(v, sx, sy, limV >= 100 ? 25 : 30, Col{20, 20, 24});
  }
  if (!conectado) textoFilo("buscando el celular…", 428, 30, 22, Col{220, 230, 255});
}
static void pintar() {
  if (placa316) { pintarBarra(); return; }
  if (placa18) { pintarCuadrada(); return; }
  uint32_t t0 = millis();
  fondo();
  tFondo = millis() - t0;
  // el giro se queda hasta que el celular diga que ya no hay ruta (parado, Maps no manda avisos nuevos); sin celular, 3 min
  const bool nav = giroDir[0] && tAhora - ultimoMsg < 180;
  if (otaTotal) {                                            // actualizándose por Bluetooth
    char p[24]; snprintf(p, sizeof p, "%d %%", (int)(100.f * otaHecho / otaTotal));
    textoFilo("Actualizando", C, 200, 40, BLANCO); textoFilo(p, C, 260, 56, BLANCO);
    return;
  }
  if (pagina != 1) { if (pagina == 0) paginaCarro(); else paginaMusica(); puntos(); return; }
  const float cyCarro = 292;
  rutaVisible = nav;
  t0 = millis(); mapa(cyCarro); tMapa = millis() - t0;
  t0 = millis(); vineta(); tVela = millis() - t0;
  carrito(C, cyCarro);
  char b[40];
  if (nav) {
    // arriba, por la curva: cuánto falta para el giro; debajo la flecha y la calle
    const int gm = giroM >= 0 ? max(0, giroM - (int)(raiz(velX * velX + velY * velY) * (tAhora - giroT))) : -1;   // entre aviso y aviso descuenta lo andado
    if (gm >= 0 && gm <= 300 && strcmp(giroDir, "fin")) aroGiro(1 - gm / 300.f);   // el aro: se llena desde 300 m del giro
    if (!strcmp(giroDir, "fin")) snprintf(b, sizeof b, giroM >= 0 && giroM > 15 ? "Llegando" : "Llegaste"); else if (gm >= 0) metros(gm, b, sizeof b); else b[0] = 0;
    if (b[0]) textoArco(b, 195, -90, 46, BLANCO, false);
    flecha(C, b[0] ? 96 : 82, b[0] ? 54 : 62, giroDir);
    if (giroCalle[0]) texto(giroCalle, C, 136, b[0] ? 19 : 22, b[0] ? Col{205, 218, 255} : BLANCO, 1, false, 290);
    char t[32] = ""; if (faltaT >= 0) { if (faltaT < 60) snprintf(t, sizeof t, "%d min", faltaT); else snprintf(t, sizeof t, "%d h %02d", faltaT / 60, faltaT % 60); }
    if (faltaM >= 0) { char km[16]; metros(faltaM, km, sizeof km); const size_t n = strlen(t); snprintf(t + n, sizeof t - n, "%s%s", n ? " · " : "", km); }   // y a cuánto está el destino
    float x, y;
    if (!estiloAbajo) {
      // a los lados, por la orilla: a la izquierda lo que falta (de abajo hacia arriba), a la derecha la hora de llegada
      if (t[0]) { textoArco(t, 205, 184, 27, BLANCO, false); enAng(184 - angTexto(t, 27, 205) / 2 - 8, 203, x, y); icoArena(x, y, 12); }
      if (llegaTxt[0]) { textoArco(llegaTxt, 205, 6, 30, BLANCO, false); enAng(6 - angTexto(llegaTxt, 30, 205) / 2 - 9, 203, x, y); icoLlegada(x, y, 14); }
      datosAbajo(true);
    } else {
      // la otra opción: abajo, lo que falta y la altura en una fila y la hora de llegada por la curva
      char a[16] = ""; if (altura > -1000) altTexto(a, sizeof a);
      const float w1 = t[0] ? anchoTexto(t, 21) + 22 : 0, w2 = a[0] ? anchoTexto(a, 21) + 22 : 0; float xx = C - (w1 + w2 + (t[0] && a[0] ? 18 : 0)) / 2;
      if (t[0]) { icoArena(xx + 8, 362, 11); texto(t, xx + 22, 362, 21, BLANCO, 1, true); xx += w1 + 18; }
      if (a[0]) { icoMonte(xx + 8, 362, 11); texto(a, xx + 22, 362, 21, BLANCO, 1, true); }
      if (llegaTxt[0]) { textoArco(llegaTxt, 188, 86, 32, BLANCO, true); enAng(86 + angTexto(llegaTxt, 32, 188) / 2 + 9, 190, x, y); icoLlegada(x, y, 16); }
    }
  } else {                                                   // sin ruta: la hora grande, el clima, la calle y abajo la pila y la altura
    horaTexto(b, sizeof b);
    if (b[0]) textoFilo(b, C, 92, 80, BLANCO);
    if (climaG > -1000) {
      char g[40]; snprintf(g, sizeof g, "%d°  %s", climaG, climaLugar);
      const float w = fminf(200, anchoTexto(g, 22)), x0 = C - (w + 40) / 2;
      nube(x0 + 14, 152, 15); texto(g, x0 + 36, 152, 22, BLANCO, 1, true, 200);
    }
    if (calleAhora[0]) texto(calleAhora, C, 186, 18, Col{205, 218, 255}, 1, false, 290);   // la calle por donde va
    if (kmPila() >= 0 && !pilaCarga) {                       // a los lados: a la izquierda lo que alcanza la pila, a la derecha el consumo
      float x, y; snprintf(b, sizeof b, "%d km", kmPila());
      textoArco(b, 205, 184, 27, BLANCO, false); enAng(184 - angTexto(b, 27, 205) / 2 - 8, 203, x, y); icoRayo(x, y, 12);
      if (pilaProm > 0) {
        snprintf(b, sizeof b, "%.1f kWh/100", pilaProm); for (char *q = b; *q; q++) if (*q == '.') *q = ',';
        textoArco(b, 205, 6, 21, Col{205, 218, 255}, false);
      }
    }
    datosAbajo(false);                                       // abajo: la carga (si está cargando) y la altura
  }
  // el límite de velocidad de la vía, como la señal de tránsito; si va pasado, el aro rojo late
  if (limV > 0) {
    float sx, sy; enAng(140, 168, sx, sy); const float r = 27, late = limX ? 0.5f + 0.5f * sinf(tAhora * 9) : 0;
    if (limX) disco(sx, sy, r + 8, Col{232, 69, 60}, 0.25f + 0.35f * late);
    disco(sx, sy, r, Col{232, 40, 40}, 1); disco(sx, sy, r - 5.5f, BLANCO, 1);
    char v[6]; snprintf(v, sizeof v, "%d", limV); texto(v, sx, sy, limV >= 100 ? 20 : 24, Col{20, 20, 24});
  }
  if (!conectado) texto("buscando el celular…", C, 440, 15, Col{170, 184, 214}, 0.9f);
  puntos();
}

// ---------------------------------------------------------------- el táctil
// El CST9217 de la placa (I2C 0x5A, reset GPIO40, aviso GPIO11). Da las coordenadas en espejo (como en el ejemplo de
// Waveshare); si la pantalla está girada desde la app, el toque se gira igual.
// ponytail: el espejo y el sentido del deslizar se ajustan con Mapi en la mano si salen al revés (TACTIL_ESPEJO).
#define TACTIL_ESPEJO 1
TouchDrvCST92xx tactil; bool hayTactil = false, tocando = false, bisel = false; float tx0, ty0, txN, tyN, tocaT, biselF = -1;
// el bisel: en la música, el dedo dando la vuelta por el borde lleva la canción a ese punto (arriba = el principio)
static float fraccionDe(float x, float y) { float a = atan2f(y - C, x - C) + PI / 2; if (a < 0) a += 2 * PI; return a / (2 * PI); }
static void tocar(float x, float y) {   // ponytail: Mapi solo muestra la música (el usuario no quiere que la controle); se deja por si vuelve
  return;
  if (pagina != 2) return;
  auto cerca = [&](float bx, float by, float r) { return (x - bx) * (x - bx) + (y - by) * (y - by) < r * r; };
  if (cerca(C - 78, 362, 38)) avisar("tecla|-1");
  else if (cerca(C, 362, 44)) { avisar("tecla|0"); if (musSuena) musPos += tAhora - musT; musT = tAhora; musSuena = !musSuena; }
  else if (cerca(C + 78, 362, 38)) avisar("tecla|1");
}
static void tactilTarea(void *) {
  uint32_t inicio = 0, ultimoLog = 0;
  uint32_t tPilaT = 0;
  for (;;) {
    vTaskDelay(pdMS_TO_TICKS(10));
    { V a, g; if (imuBus(a, g)) { imuA = a; imuG = g; imuHay = true; } }   // el sensor de giro, para el loop
    if (conectado && !otaTotal && (pilaPedida || millis() - tPilaT > 30000) && xSemaphoreTake(i2cLlave, pdMS_TO_TICKS(30))) {
      pilaPedida = false; tPilaT = millis();   // la pila (AXP2101, 0x34): el loop la manda a la app
      uint8_t st0 = 0, st1 = 0, pc = 0, g = 0; bool ok = i2cR(0x34, 0x00, &st0, 1) && i2cR(0x34, 0x01, &st1, 1) && i2cR(0x34, 0xA4, &pc, 1);
      if (ok && i2cR(0x34, 0x18, &g, 1) && !(g & 0x08)) i2cW(0x34, 0x18, g | 0x08);   // el medidor de la pila, por si viene apagado
      xSemaphoreGive(i2cLlave);
      mapiPct = ok && (st0 & 0x08) ? min((int)pc, 100) : -1; mapiCarga = ok && ((st1 >> 5) & 3) == 1;   // 0x00 bit 3: hay pila; 0x01 bits 5-6 = 01: cargando
      pilaLista = true;
    }
    if (!hayTactil) continue;
    int16_t xs[2] = {0, 0}, ys[2] = {0, 0}; uint8_t np = 0;
    float px = 0, py = 0;
    if (placa18) {   // la cuadrada: el punto viene en el panel de 368 x 448; se pasa a la imagen de 466
      uint8_t b[5];
      if (xSemaphoreTake(i2cLlave, pdMS_TO_TICKS(30))) { np = i2cR(tp18, 0x02, b, 5) && (b[0] & 0x0F) && (b[0] & 0x0F) < 3; xSemaphoreGive(i2cLlave); }
      if (np) { px = (((b[1] & 0x0F) << 8) | b[2]) * (float)D / CH; py = ((((b[3] & 0x0F) << 8) | b[4]) - CHY) * (float)D / CH; }
    } else {
      if (xSemaphoreTake(i2cLlave, pdMS_TO_TICKS(30))) { np = tactil.getPoint(xs, ys, 1); xSemaphoreGive(i2cLlave); }
      if (np) { px = TACTIL_ESPEJO ? D - xs[0] : xs[0]; py = TACTIL_ESPEJO ? D - ys[0] : ys[0]; }
    }
    if (np) {
      if (fabsf(giroPantalla) >= 0.5f) { const float a = -giroPantalla * PI / 180, dx = px - C, dy = py - C; px = C + dx * cosf(a) - dy * sinf(a); py = C + dx * sinf(a) + dy * cosf(a); }
      if (!tocando) { tocando = true; tx0 = px; ty0 = py; inicio = millis(); bisel = false; }   // sin bisel: Mapi no controla la música
      txN = px; tyN = py;
      if (bisel) biselF = fraccionDe(px, py);
    } else if (tocando) {
      tocando = false;
      if (millis() - ultimoLog > 100) { ultimoLog = millis(); Serial.printf("solto: de %.0f,%.0f a %.0f,%.0f (pagina %d)\n", tx0, ty0, txN, tyN, pagina); }
      if (bisel) {                                     // soltó el bisel: la canción va a ese punto
        bisel = false; char b[24]; snprintf(b, sizeof b, "ir|%.3f", biselF); avisar(b);
        musPos = biselF * musDur; musT = tAhora; biselF = -1; continue;
      }
      const float dx = txN - tx0, dy = tyN - ty0;
      if (!placa18 && fabsf(dx) > 60 && fabsf(dx) > fabsf(dy) * 1.4f) pagina = constrain(pagina + (dx < 0 ? 1 : -1), 0, 2);   // el dedo a la izquierda: la de la derecha
      else if (fabsf(dx) < 28 && fabsf(dy) < 28 && millis() - inicio < 900) tocar(tx0, ty0);
    }
  }
}

// ---------------------------------------------------------------- arranque y vuelta
// (va aquí abajo: el Arduino pone las declaraciones antes de la primera función, y arriba aún no existe Col)
static void tareaEnvio(void *) {
  uint16_t *m;
  for (;;) {
    if (xQueueReceive(colaEnvio, &m, portMAX_DELAY) != pdTRUE) continue;
    if (placa316) { if (panel316) barra316_mandar(panel316, m); }
    else panel->draw16bitRGBBitmap(0, 0, m, FH, FW);   // el panel es vertical: el cuadro acostado ya va girado
    xSemaphoreGive(envioLibre);
  }
}
void setup() {
  Serial.begin(115200);
  Wire.begin(P_SDA, P_SCL, 400000);
  fb = (uint16_t *)ps_malloc(MAXP * 2);
  callesHay = (Calles *)ps_calloc(1, sizeof(Calles)); callesCarga = (Calles *)ps_calloc(1, sizeof(Calles));
  auto hay = [](uint8_t a) { Wire.beginTransmission(a); return Wire.endTransmission() == 0; };
  placa18 = !hay(0x40) && !hay(0x5A);   // la redonda tiene el ES7210 (0x40) y el CST9217 (0x5A); también responde en 0x20, así que eso no sirve
  if (placa18 && !hay(0x20) && !hay(0x34)) {   // ni el expansor ni la pila de la 1.8: ¿es la barra? Su I2C va en 15/7
    Wire.end(); Wire.begin(15, 7, 400000);
    placa316 = hay(0x51) || hay(0x6B) || hay(0x6A);   // el reloj PCF85063 o el QMI8658
    if (placa316) placa18 = false; else { Wire.end(); Wire.begin(P_SDA, P_SCL, 400000); }
  }
  if (placa316) {
    FW = 820; FH = 320;
    colaEnvio = xQueueCreate(1, sizeof(uint16_t *)); envioLibre = xSemaphoreCreateBinary(); xSemaphoreGive(envioLibre);
    panel316 = barra316_iniciar();
    if (panel316) barra316_memorias(panel316, &chicos[0], &chicos[1]);   // acostar() escribe directo en la memoria del panel que no se ve
    else { chicos[0] = (uint16_t *)ps_malloc(MAXP * 2); chicos[1] = (uint16_t *)ps_malloc(MAXP * 2); }
    ledcAttach(6, 50000, 8); ledcWrite(6, 0);   // la luz de fondo (GPIO6) va al revés: 0 = toda la luz, 255 = apagada
  } else if (placa18) {   // reset de pantalla y táctil por el expansor, la misma secuencia que usa Gigi en esta placa
    i2cW(0x20, 0x01, 0x07); i2cW(0x20, 0x03, 0xF8); delay(100);
    i2cW(0x20, 0x01, 0x00); delay(300);
    i2cW(0x20, 0x01, 0x07); delay(100);
    for (uint8_t a : {0x38, 0x15}) { Wire.beginTransmission(a); if (Wire.endTransmission() == 0) { tp18 = a; break; } }
    chicos[0] = (uint16_t *)ps_malloc(368 * 448 * 2); chicos[1] = (uint16_t *)ps_malloc(368 * 448 * 2); FW = 448; FH = 368;
    colaEnvio = xQueueCreate(1, sizeof(uint16_t *)); envioLibre = xSemaphoreCreateBinary(); xSemaphoreGive(envioLibre);
    bus = new Arduino_ESP32QSPI(P_CS, 11, P_D0, P_D1, P_D2, P_D3);
    if (tp18 == 0x38) panel = new Arduino_SH8601(bus, -1, 0, 368, 448);   // la V1 (FT3168) trae SH8601; la V2 (CST816), CO5300
    // ponytail: el ejemplo de Waveshare dice 16 columnas de margen (V2_PANEL_X_GAP); con 0 sobraba una franja negra a un
    // lado y con 16 al otro, así que en esta placa va en la mitad. Si vuelve a salir franja, ajustar este 8 (par).
    else panel = new Arduino_CO5300(bus, -1, 0, 368, 448, 8, 0, 0, 0);
  } else {
    bus = new Arduino_ESP32QSPI(P_CS, P_SCK, P_D0, P_D1, P_D2, P_D3);
    panel = new Arduino_CO5300(bus, P_RST, 0, D, D, 6, 0, 0, 0);   // el 6: así lo trae el ejemplo de Waveshare para esta placa
  }
  pantallaOk = placa316 ? panel316 != nullptr : panel->begin(); if (!pantallaOk) Serial.println("Mapi: la pantalla no arrancó");
  if (!placa316) { panel->fillScreen(0); oled = (Arduino_OLED *)panel; oled->setBrightness((uint8_t)(255 * brillo)); }
  if (placa18) { oled->startWrite(); oled->writeAddrWindow(0, 0, 480, 480); bus->writeRepeat(0, 480UL * 480UL); oled->endWrite(); }   // la franja fuera de los 368 x 448 (en Gigi salía una línea verde)
  if (placa18 || placa316) xTaskCreatePinnedToCore(tareaEnvio, "envio", 4096, nullptr, 3, nullptr, 0);
  Serial.printf("Mapi: placa %s (táctil 0x%02X)\n", placa316 ? "barra 3.16" : placa18 ? "1.8 cuadrada" : "1.75 redonda", tp18);
  imuInit();
  portada = (uint16_t *)ps_malloc(POR * POR * 2);
  if (placa18) hayTactil = tp18 != 0;
  else if (placa316) hayTactil = false;
  else { tactil.setPins(40, 11); hayTactil = tactil.begin(Wire, 0x5A); }
  i2cLlave = xSemaphoreCreateMutex();
  xTaskCreatePinnedToCore(tactilTarea, "tactil", 4096, nullptr, 1, nullptr, 0);   // siempre: también lee el giro y la pila
  Serial.println(hayTactil ? "Mapi: táctil listo" : "Mapi: sin táctil");
  bleInit();
  Serial.println("Mapi v" VERSION_MAPI " lista");
}

void loop() {
  static uint32_t antes = millis();
  const uint32_t ahora = millis(); dtCuadro = (ahora - antes) / 1000.f; tAhora += dtCuadro; antes = ahora;
  imuCuadro(dtCuadro);
  if (reinicioEn && (int32_t)(ahora - reinicioEn) > 0) ESP.restart();   // actualizado: arranca con la versión nueva
  // la pila de Mapi para la app: del AXP2101 de la placa (0x34), cada 30 s. "bat|-1" si no tiene batería puesta.
  if (pilaLista) {   // la leyó la tarea del táctil
    pilaLista = false;
    char b[24]; snprintf(b, sizeof b, "bat|%d|%d", (int)mapiPct, mapiCarga ? 1 : 0);
    avisar(b);
  }
  Orden o; int n = 0;
  while (n++ < 12 && xQueueReceive(colaBle, &o, 0) == pdTRUE) orden(String(o.t));
  if (placa18 || placa316) pagina = 1;                     // la cuadrada solo tiene el mapa
  static int paginaVista = 1; static float transT = -100; static int transDir = 1; static uint16_t *fbAntes;
  if (pagina != paginaVista) {                  // cambió de pantalla: se guarda la de antes para deslizarla
    if (!fbAntes) fbAntes = (uint16_t *)ps_malloc(D * D * 2);
    if (fbAntes) memcpy(fbAntes, fb, D * D * 2);
    transDir = pagina > paginaVista ? 1 : -1; paginaVista = pagina; transT = tAhora;
  }
  pintar();
  if (fbAntes && tAhora - transT < 0.45f) {     // la nueva entra por el lado y empuja a la de antes (0,45 s, frenando al final)
    const float p = (tAhora - transT) / 0.45f, e = 1 - (1 - p) * (1 - p) * (1 - p);
    const int k = (int)((1 - e) * D);
    for (int y = 0; y < D && k > 0; y++) {
      uint16_t *f = fb + y * D, *o = fbAntes + y * D;
      if (transDir > 0) { memmove(f + k, f, (D - k) * 2); memcpy(f, o + (D - k), k * 2); }
      else { memmove(f, f + k, (D - k) * 2); memcpy(f + (D - k), o, k * 2); }
    }
  }
  const uint32_t pintado = millis();
  // ponytail: dibujar y mandar en paralelo (dos memorias, otro núcleo) dañó la pantalla en la 2.0.415 (sin calles, fondo
  // en rayas): se volvió a uno tras otro. Reintentarlo solo con Mapi en el cable para ver qué dice.
  if (placa316) { xSemaphoreTake(envioLibre, portMAX_DELAY); uint16_t *m = acostar(); xQueueSend(colaEnvio, &m, portMAX_DELAY); }   // la barra: se llena la memoria del panel que ya no se ve
  else if (placa18) { uint16_t *m = acostar(); xSemaphoreTake(envioLibre, portMAX_DELAY); xQueueSend(colaEnvio, &m, portMAX_DELAY); }   // se manda mientras se dibuja el siguiente
  else panel->draw16bitRGBBitmap(0, 0, girar(), D, D);
  if (Serial.available() && Serial.peek() == 't' && Serial.read())
    Serial.printf("cuadro %lu ms (dibujo %lu: fondo %lu, calles %lu, velo %lu, vidrio %lu, letreros %lu; pantalla %lu, giro %d)\n", (unsigned long)(millis() - ahora), (unsigned long)(pintado - ahora),
                  (unsigned long)tFondo, (unsigned long)tMapa, (unsigned long)tVela, (unsigned long)tVidrio, (unsigned long)(pintado - ahora - tFondo - tMapa - tVela - tVidrio), (unsigned long)(millis() - pintado), (int)giroPantalla);
  if (Serial.available() && Serial.peek() == 'k') { Serial.read(); Serial.printf("tactil=%d int=%d\n", hayTactil, digitalRead(11)); }
  // la barra: 'b' cambia la luz de fondo (por si sale al revés), 'i' dice cómo arrancó la pantalla
  static int luz = 0;
  if (placa316 && Serial.available() && Serial.peek() == 'b') { Serial.read(); luz = luz == 255 ? 0 : luz == 0 ? 128 : 255; ledcWrite(6, luz); Serial.printf("luz %d\n", luz); }
  // 'f': manda por el cable el cuadro tal cual se dibujó (FW x FH, 5-6-5), para ver si una falla viene del dibujo o del panel
  if (Serial.available() && Serial.peek() == 'f') { Serial.read(); Serial.printf("CUADRO %d %d\n", FW, FH); Serial.write((const uint8_t *)fb, FW * FH * 2); Serial.flush(); }
  // 'p' + número + 'h'/'l': pone un pin fijo en alto o bajo (para encontrar la luz de fondo); solo en la barra
  if (placa316 && Serial.available() && Serial.peek() == 'p') { Serial.read(); delay(20); int pin = Serial.parseInt(); char n = Serial.read();
    ledcDetach(pin); pinMode(pin, OUTPUT); digitalWrite(pin, n == 'h'); Serial.printf("pin %d %s\n", pin, n == 'h' ? "alto" : "bajo"); }
  if (Serial.available() && Serial.peek() == 'i') { Serial.read(); Serial.printf("placa316=%d placa18=%d pantalla=%d FW=%d FH=%d fb=%p\n", placa316, placa18, pantallaOk, FW, FH, fb); }
}
