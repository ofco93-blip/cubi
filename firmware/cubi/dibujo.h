#pragma once
// Dibujo con bordes suaves sobre la memoria de la pantalla. Todo se dibuja "acostado" (448 x 368) y se
// guarda girado en el panel vertical (368 x 448). Las figuras se describen con su distancia al borde.
#include <Arduino.h>
#include <math.h>
#include "fuente.h"

namespace dib {

constexpr int W = 448, H = 368;          // las medidas de la cara (Isa acostada): todo se describe en estas medidas
// Lo que se ve, en esas mismas medidas: en la 1.8 es justo 0..W x 0..H; en la redonda (466 x 466) sobra pantalla
// por todos lados y va de X0..X1 x Y0..Y1 (con negativos). Lo que llena la pantalla (fondos, lluvia, luces del borde)
// usa X0..X1 x Y0..Y1; la cara sigue en el centro (W/2, H/2), que en la redonda cae en el centro del círculo.
extern int X0, Y0, X1, Y1;
extern int RW, RH;                       // el panel: 368 x 448 en la 1.8, 466 x 466 en la redonda
constexpr int MAXD = 466;                // lo más grande que puede ser un lado
void redonda();                          // pasa todo a la pantalla redonda (llamar antes de pedir las memorias)
// qué tan lejos del centro de la pantalla está un punto, para lo que va pegado a la orilla redonda (-1 = cuadrada)
inline float radioPantalla() { return RW == RH ? RW / 2.f : -1; }
extern uint16_t *fb;
extern uint8_t giro;                     // 0 o 1: hacia qué lado está acostada

struct Col { float r, g, b; };
inline Col mezcla(const Col &a, const Col &b, float t) { return {a.r + (b.r - a.r) * t, a.g + (b.g - a.g) * t, a.b + (b.b - a.b) * t}; }
constexpr Col BLANCO{255, 255, 255};

inline float lim(float v, float a, float b) { return v < a ? a : (v > b ? b : v); }
// Raíz cuadrada rápida. El ESP32-S3 no la tiene en su unidad de decimales: sqrtf iba por software (~380 ns, medido) y el
// dibujo la pide en cada pixel de cada borde. Esta es la de los juegos (inversa con el número mágico) con dos vueltas de
// Newton: error < 0,001 %, de sobra para medir distancias en pixeles. ~10 veces más rápida.
inline float raiz(float x) {
  if (x <= 0) return 0;
  union { float f; uint32_t i; } u{x};
  u.i = 0x5f3759dfu - (u.i >> 1);
  float y = u.f;
  y *= 1.5f - 0.5f * x * y * y;
  y *= 1.5f - 0.5f * x * y * y;
  return x * y;
}

// lo tocado en este cuadro (para mandar a la pantalla solo lo que cambió): varios rectángulos, no uno solo. Con uno
// solo, dos lucecitas en orillas opuestas marcaban el círculo entero y cada cuadro de la música tardaba ~80 ms en llegar.
void marcar(int x0, int y0, int x1, int y1);
extern uint32_t usBrillo;   // cuánto se fue en los brillos de las figuras en este cuadro (para el "t" del cable)

inline uint32_t idx(int x, int y) {
  x -= X0; y -= Y0;
  return giro ? (uint32_t)(RH - 1 - x) * RW + y : (uint32_t)x * RW + (RW - 1 - y);
}

inline uint16_t empacar(float r, float g, float b) {
  int R = (int)lim(r, 0, 255), G = (int)lim(g, 0, 255), B = (int)lim(b, 0, 255);
  return (uint16_t)(((R & 0xF8) << 8) | ((G & 0xFC) << 3) | (B >> 3));
}

inline void mezclar(uint32_t i, const Col &c, float a) {
  if (a <= 0.004f) return;
  if (a >= 0.996f) { fb[i] = empacar(c.r, c.g, c.b); return; }
  // en enteros sobre el 5-6-5 (con decimales tardaba ~770 ns por pixel en el ESP32, medido)
  const int A = (int)(a * 256), cr = (int)lim(c.r, 0, 255) >> 3, cg = (int)lim(c.g, 0, 255) >> 2, cb = (int)lim(c.b, 0, 255) >> 3;
  const uint16_t p = fb[i];
  int r = p >> 11, g = (p >> 5) & 63, b = p & 31;
  r += ((cr - r) * A) >> 8; g += ((cg - g) * A) >> 8; b += ((cb - b) * A) >> 8;
  fb[i] = (uint16_t)((r << 11) | (g << 5) | b);
}

// ---------------------------------------------------------------- distancias a figuras (negativo = adentro)
inline float dCaja(float px, float py, float cx, float cy, float hw, float hh, float r) {
  float qx = fabsf(px - cx) - hw + r, qy = fabsf(py - cy) - hh + r;
  float ax = fmaxf(qx, 0), ay = fmaxf(qy, 0);
  return raiz(ax * ax + ay * ay) + fminf(fmaxf(qx, qy), 0) - r;
}
inline float dCirculo(float px, float py, float cx, float cy, float r) {
  float dx = px - cx, dy = py - cy;
  return raiz(dx * dx + dy * dy) - r;
}
inline float dElipse(float px, float py, float cx, float cy, float rx, float ry) {
  const float irx = 1.f / rx, iry = 1.f / ry;   // dos divisiones en vez de cuatro (el ESP32-S3 no divide por hardware)
  float x = (px - cx) * irx, y = (py - cy) * iry;
  float k0 = raiz(x * x + y * y);
  float x2 = x * irx, y2 = y * iry;
  float k1 = raiz(x2 * x2 + y2 * y2);
  if (k1 < 1e-6f) return -fminf(rx, ry);
  return k0 * (k0 - 1.f) / k1;
}
inline float dSegmento(float px, float py, float ax, float ay, float bx, float by, float r) {
  float pax = px - ax, pay = py - ay, bax = bx - ax, bay = by - ay;
  float h = lim((pax * bax + pay * bay) / (bax * bax + bay * bay + 1e-6f), 0, 1);
  float dx = pax - bax * h, dy = pay - bay * h;
  return raiz(dx * dx + dy * dy) - r;
}
// corazón (centro cx,cy; s = medio ancho aprox.)
inline float dCorazon(float px, float py, float cx, float cy, float s) {
  float x = fabsf(px - cx) / (s * 1.25f), y = (cy - py) / (s * 1.25f) + 0.55f;
  float d;
  if (y + x > 1.f) {
    float dx = x - 0.25f, dy = y - 0.75f;
    d = raiz(dx * dx + dy * dy) - 0.35355f;
  } else {
    float dx1 = x, dy1 = y - 1.f;
    float m = 0.5f * fmaxf(x + y, 0.f);
    float dx2 = x - m, dy2 = y - m;
    d = raiz(fminf(dx1 * dx1 + dy1 * dy1, dx2 * dx2 + dy2 * dy2)) * (x - y > 0 ? 1.f : -1.f);
  }
  return d * s * 1.25f;
}
// gota: círculo abajo y punta arriba
inline float dGota(float px, float py, float cx, float cy, float s) {
  float x = fabsf(px - cx), y = py - cy;            // y hacia abajo
  float r1 = s, r2 = s * 0.12f, h = s * 1.6f;       // abajo grande, arriba punta
  float yy = -y;                                     // hacia arriba positivo
  float b = (r1 - r2) / h, a = raiz(1.f - b * b);
  float k = -x * b + yy * a;                         // (x,yy)·(-b,a)
  if (k < 0) return raiz(x * x + yy * yy) - r1;
  if (k > a * h) { float dy = yy - h; return raiz(x * x + dy * dy) - r2; }
  return x * a + yy * b - r1;
}

// ---------------------------------------------------------------- pintar una figura
struct Pintura {
  Col arriba{255, 255, 255}, abajo{255, 255, 255};
  float y0 = 0, y1 = 1;      // dónde va el degradado
  float halo = 0;            // ancho del brillo alrededor (px)
  float haloA = 0.35f;       // fuerza del brillo
  Col haloCol{255, 255, 255};
  float alfa = 1;
  bool exacta = true;        // false: la distancia de la figura no es de fiar (elipses muy aplastadas): pixel por pixel
};
// paquete "Robot minimalista": todo en blanco (se quita el color y se deja qué tan claro es)
extern bool blanco;
extern Col tinte;   // el color de los ojos (blanco = como siempre): lo toma todo lo que se dibuja en el minimalista
inline Col sinColor(const Col &c) { float v = fmaxf(c.r, fmaxf(c.g, c.b)) * (1.f / 255); return {v * tinte.r, v * tinte.g, v * tinte.b}; }
// fondo de color (degradado de arriba a abajo) en vez de negro: se pinta al borrar, así no cuesta más que el negro.
// Después de cambiarlo hay que llamar todo() para que se pinte la pantalla entera una vez.
void ponerFondo(const Col &arriba, const Col &abajo);
extern uint16_t *fondoImg;   // un fondo dibujado (la escena de la gata): al borrar se repone de aquí; nullptr = negro o el degradado
void sinFondo();
// zoom de la cara (para el acrílico que la agranda): lo que se dibuja se escala alrededor de (zx, zy).
// Las figuras se siguen describiendo en las medidas de siempre; figura() y texto() hacen la cuenta.
extern float zoom, zx, zy;
extern float sube;   // corre hacia abajo lo que se dibuje (para que algo entre subiendo desde fuera de la pantalla)
extern float corre, baja;   // el paseo de la cara por la pantalla (a lo ancho y a lo alto); baja se suma a sube

inline Pintura solido(const Col &c, float alfa = 1, float halo = 0) {
  Pintura p; p.arriba = p.abajo = p.haloCol = c; p.alfa = alfa; p.halo = halo; return p;
}

// se recorre en cuadritos de 8x8: los que quedan del todo adentro se pintan sin calcular nada y los de afuera
// se saltan; solo los del borde (y el brillo) se calculan pixel por pixel
template <typename F>
void figura1(float bx0, float by0, float bx1, float by1, const Pintura &p0, F d) {
  if (p0.alfa <= 0.01f) return;
  Pintura p = p0;
  if (blanco) { p.arriba = sinColor(p.arriba); p.abajo = sinColor(p.abajo); p.haloCol = sinColor(p.haloCol); }
  float m = p.halo + 1.5f;
  int x0 = (int)fmaxf(X0, floorf(bx0 - m)), y0 = (int)fmaxf(Y0, floorf(by0 - m));
  int x1 = (int)fminf(X1, ceilf(bx1 + m)), y1 = (int)fminf(Y1, ceilf(by1 + m));
  if (x0 >= x1 || y0 >= y1) return;
  marcar(x0, y0, x1, y1);
  const float inv = 1.f / fmaxf(1.f, p.y1 - p.y0);
  const bool opaco = p.alfa >= 0.996f;
  const int st = giro ? 1 : -1;                           // de un pixel al de abajo, en la memoria (ver idx)
  const int Atodo = (int)(lim(p.alfa, 0, 1) * 256 + 0.5f);
  constexpr int T = 8;
  for (int ty = y0; ty < y1; ty += T) {
    int ty1 = ty + T < y1 ? ty + T : y1;
    for (int tx = x0; tx < x1; tx += T) {
      int tx1 = tx + T < x1 ? tx + T : x1;
      float rt = 0.5f * raiz((float)((tx1 - tx) * (tx1 - tx) + (ty1 - ty) * (ty1 - ty)));
      float dc = d((tx + tx1) * 0.5f, (ty + ty1) * 0.5f);
      if (dc > p.halo + rt + 2) continue;                 // todo afuera
      bool lleno = dc < -rt - 2;                           // todo adentro
      // en la memoria del panel las y seguidas quedan juntas: se recorre x por fuera e y por dentro
      // el color de cada fila (degradado) ya en 5-6-5, y sus partes para mezclar en enteros
      uint16_t vs[T]; int vr[T], vg[T], vb[T];
      for (int y = ty; y < ty1; y++) {
        const Col cc = mezcla(p.arriba, p.abajo, lim((y + 0.5f - p.y0) * inv, 0, 1));
        const uint16_t v = vs[y - ty] = empacar(cc.r, cc.g, cc.b);
        vr[y - ty] = v >> 11; vg[y - ty] = (v >> 5) & 63; vb[y - ty] = v & 31;
      }
      // mezcla en enteros: A de 0 a 256 (con decimales tardaba ~700 ns por pixel en el ESP32, medido con la "b")
      auto mez = [&](uint16_t *q, int f, int A) {
        const uint16_t o = *q; int r = o >> 11, g = (o >> 5) & 63, b = o & 31;
        r += ((vr[f] - r) * A) >> 8; g += ((vg[f] - g) * A) >> 8; b += ((vb[f] - b) * A) >> 8;
        *q = (uint16_t)((r << 11) | (g << 5) | b);
      };
      const float nada = fmaxf(0.5f, p.halo), salto = p.exacta ? 0.7f : 0;   // nada: de aquí para afuera no se pinta
      for (int x = tx; x < tx1; x++) {
        float fx = x + 0.5f;
        if (lleno) {
          uint16_t *q = fb + idx(x, ty);
          if (opaco) for (int y = ty; y < ty1; y++, q += st) *q = vs[y - ty];
          else for (int y = ty; y < ty1; y++, q += st) mez(q, y - ty, Atodo);
          continue;
        }
        // la distancia dice cuántos pixeles seguidos faltan para llegar al borde: esos se saltan (afuera) o se rellenan
        // (adentro) sin volver a calcularla. El 0,7 es el margen por las figuras cuya distancia no es exacta.
        for (int y = ty; y < ty1;) {
          float dd = d(fx, y + 0.5f);
          if (dd >= nada) { y += 1 + (int)((dd - nada) * salto); continue; }
          if (dd <= -0.5f) {
            int y1 = y + 1 + (int)((-dd - 0.5f) * salto);
            if (y1 > ty1) y1 = ty1;
            // la distancia de algunas figuras (elipses aplastadas) exagera hacia adentro: si el último pixel del
            // tramo no está adentro del todo, se va de a uno
            if (y1 > y + 1 && d(fx, y1 - 0.5f) > -0.5f) y1 = y + 1;
            uint16_t *q = fb + idx(x, y);
            if (opaco) for (; y < y1; y++, q += st) *q = vs[y - ty];
            else for (; y < y1; y++, q += st) mez(q, y - ty, Atodo);
            continue;
          }
          uint32_t i = idx(x, y);
          if (dd < 0.5f) {
            if (p.halo > 0) mezclar(i, p.haloCol, p.haloA * p.alfa);
            mez(fb + i, y - ty, (int)(lim(0.5f - dd, 0, 1) * Atodo));
          } else {
            float k = 1.f - dd / p.halo;
            mezclar(i, p.haloCol, k * k * p.haloA * p.alfa);
          }
          y++;
        }
      }
    }
  }
}

template <typename F>
void resplandor(float bx0, float by0, float bx1, float by1, const Col &c0, float alfa, float halo, F d, bool tapado = false);
template <typename F>
void figura(float bx0, float by0, float bx1, float by1, const Pintura &p0, F d) {
  // El brillo de alrededor va aparte, con resplandor (la distancia cada 4 pixeles y en enteros): calculado pixel por
  // pixel aquí, el de los ojos solos se llevaba ~19 ms por cuadro en el ESP32. Vale también con sube (resplandor la tiene en cuenta).
  if (p0.halo > 0) {   // también con sube (el instrumento entrando): por el camino viejo cada cambio de ritmo daba un salto
    if (p0.alfa <= 0.01f) return;
    const uint32_t m0 = micros();
    resplandor(bx0, by0, bx1, by1, p0.haloCol, p0.haloA * p0.alfa, p0.halo, d, p0.alfa >= 0.996f);   // opaca: lo de adentro lo tapa ella
    usBrillo += micros() - m0;
    Pintura p = p0; p.halo = 0;
    figura(bx0, by0, bx1, by1, p, d);
    return;
  }
  if (zoom == 1 && sube == 0 && corre == 0 && baja == 0) { figura1(bx0, by0, bx1, by1, p0, d); return; }
  // el brillo no crece con el zoom (sale más barato y casi no se nota); la cuenta va con el inverso, sin dividir
  const float sb = sube + baja, z = zoom, iz = 1.f / z, ox = zx - (zx + corre) * iz, oy = zy - (zy + sb) * iz;
  Pintura p = p0;
  p.y0 = zy + (p0.y0 - zy) * z + sb; p.y1 = zy + (p0.y1 - zy) * z + sb;
  figura1(zx + (bx0 - zx) * z + corre, zy + (by0 - zy) * z + sb, zx + (bx1 - zx) * z + corre, zy + (by1 - zy) * z + sb, p,
          [&](float x, float y) { return d(ox + x * iz, oy + y * iz) * z; });
}
// resplandor: solo la luz difuminada alrededor de una figura, sin pintar la figura. Va barato porque es una mancha suave:
// la distancia se calcula cada 4 pixeles y adentro se interpola. halo en pixeles de pantalla (no crece con el zoom).
template <typename F>
void resplandor(float bx0, float by0, float bx1, float by1, const Col &c0, float alfa, float halo, F d, bool tapado) {   // tapado: lo de adentro se va a pintar encima
  if (alfa <= 0.01f || halo < 1) return;
  const Col c = blanco ? sinColor(c0) : c0;
  const float sb = sube + baja, z = zoom, iz = 1.f / z, ox = zx - (zx + corre) * iz, oy = zy - (zy + sb) * iz, ih = 1.f / halo;
  constexpr int P = 4;
  int x0 = (int)fmaxf(X0, floorf(zx + (bx0 - zx) * z + corre - halo)), y0 = (int)fmaxf(Y0, floorf(zy + (by0 - zy) * z + sb - halo));
  x0 = X0 + ((x0 - X0) & ~(P - 1)); y0 = Y0 + ((y0 - Y0) & ~(P - 1));
  const int x1 = (int)fminf(X1, ceilf(zx + (bx1 - zx) * z + corre + halo)), y1 = (int)fminf(Y1, ceilf(zy + (by1 - zy) * z + sb + halo));
  if (x0 >= x1 || y0 >= y1) return;
  marcar(x0, y0, x1, y1);
  const int ny = (y1 - y0 + P - 1) / P + 1;
  const int cr = (int)lim(c.r, 0, 255) >> 3, cg = (int)lim(c.g, 0, 255) >> 2, cz = (int)lim(c.b, 0, 255) >> 3;   // el color, ya en 5-6-5
  const float a64 = alfa * 64 * 256;                       // en 1/256 de los 64 niveles
  const int st = giro ? 1 : -1;
  auto kk = [&](float dd) { const float k = 1 - fmaxf(0, dd) * ih; return k <= 0 ? 0 : (int)(k * k * a64); };
  float ca[MAXD / P + 2], cb[MAXD / P + 2], *izq = ca, *der = cb;                       // las distancias de dos columnas vecinas
  auto columna = [&](float *v, int x) { for (int j = 0; j < ny; j++) v[j] = d(ox + x * iz, oy + (y0 + j * P) * iz) * z; };
  columna(izq, x0);
  for (int tx = x0; tx < x1; tx += P) {
    columna(der, tx + P);
    for (int j = 0; j + 1 < ny; j++) {
      const float d00 = izq[j], d01 = izq[j + 1], d10 = der[j], d11 = der[j + 1];
      if (fminf(fminf(d00, d01), fminf(d10, d11)) >= halo) continue;               // este cuadrito queda fuera de la luz
      if (tapado && fmaxf(fmaxf(d00, d01), fmaxf(d10, d11)) < -1) continue;       // todo adentro: la figura lo tapa
      // la luz (k²) en las cuatro esquinas; adentro se interpola en enteros (con decimales por pixel pesaba ~500 ns)
      const int v00 = kk(d00), v01 = kk(d01), v10 = kk(d10), v11 = kk(d11);
      const int yb = y0 + j * P;
      for (int px = 0; px < P && tx + px < x1; px++) {
        const int va = v00 + (((v10 - v00) * px) >> 2), vb = v01 + (((v11 - v01) * px) >> 2);
        uint16_t *q = fb + idx(tx + px, yb);
        for (int py = 0; py < P; py++, q += st) {
          const int y = yb + py;
          if (y >= y1) break;
          // tramado fino (4x4): la pantalla tiene pocos tonos por color y sin esto el degradado se ve en anillos
          // (±1,6 niveles de 64, en 1/256)
          static const int16_t TRAMA[16] = {-403, 27, -296, 134, 242, -188, 349, -81, -242, 188, -349, 81, 403, -27, 296, -134};
          int a = (va + (((vb - va) * py) >> 2) + TRAMA[(px & 3) | ((y & 3) << 2)]) >> 8;
          if (a <= 0) continue;
          if (a > 64) a = 64;
          const uint16_t o = *q;
          int r = (o >> 11) & 31, g = (o >> 5) & 63, b = o & 31;
          r += ((cr - r) * a) >> 6; g += ((cg - g) * a) >> 6; b += ((cz - b) * a) >> 6;
          *q = (uint16_t)((r << 11) | (g << 5) | b);
        }
      }
    }
    float *t = izq; izq = der; der = t;
  }
}
// para lo que va pegado al borde de la pantalla (números, grados, el sol de la esquina): sin zoom mientras exista
struct SinZoom { float z, c, b; SinZoom() : z(zoom), c(corre), b(baja) { zoom = 1; corre = baja = 0; } ~SinZoom() { zoom = z; corre = c; baja = b; } };

// ---------------------------------------------------------------- texto (Baloo 2, centrado)
inline const Letra *letra(uint32_t cod) {
  for (int i = 0; i < FUENTE_N; i++) if (FUENTE[i].cod == cod) return &FUENTE[i];
  return nullptr;
}
inline uint32_t sigUtf8(const char *&s) {
  uint8_t c = (uint8_t)*s++;
  if (c < 0x80) return c;
  int n = (c >= 0xF0) ? 3 : (c >= 0xE0) ? 2 : 1;
  uint32_t cod = c & (0x3F >> n);
  while (n-- && *s) cod = (cod << 6) | ((uint8_t)*s++ & 0x3F);
  return cod;
}
inline float alfaLetra(const Letra *l, int gx, int gy) {
  if (gx < 0 || gy < 0 || gx >= l->w || gy >= l->h) return 0;
  uint32_t k = (uint32_t)gy * l->w + gx;
  uint8_t b = FUENTE_DATOS[l->ini + (k >> 1)];
  return ((k & 1) ? (b >> 4) : (b & 15)) * (1.f / 15);
}
float anchoTexto(const char *s, float tam);
void texto(const char *s, float cx, float cy, float tam, const Col &c, float alfa = 1);

// ---------------------------------------------------------------- cuadro
// Hay dos memorias: mientras una se manda al panel, la otra se dibuja. Cada una recuerda lo que pintó la última
// vez (para borrarlo) y al panel se manda lo de este cuadro junto con lo del anterior.
struct Rect { int x0, y0, x1, y1; };            // en el panel (vertical)
constexpr int NR = 6;                           // cuántos pedazos sueltos se mandan como mucho
struct Rects { int n = 0; Rect r[NR]; };
extern uint8_t cual;                            // qué memoria se está dibujando
void empezar();                                 // borra lo que se pintó la última vez en esta memoria
Rects terminar();                               // los pedazos que hay que mandar al panel
void todo();                                    // la próxima vez se manda la pantalla entera

}  // namespace dib
