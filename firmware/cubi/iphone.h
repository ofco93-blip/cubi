// ===== Gigi con iPhone, sin aplicación =====
// Gigi se anuncia como un control remoto (HID, solo botones de música: sin teclado, para que el iPhone no esconda el suyo)
// y se empareja desde Ajustes > Bluetooth. Por esa misma conexión le lee al iPhone lo que le da a un reloj:
//   CTS la hora, BAS la pila, AMS la música (y la maneja), ANCS los avisos (WhatsApp, llamadas, mapas).
// Lo del Bluetooth corre en su tarea, un paso detrás de otro; a loop() le llegan "sucesos" ya listos (iphoneAtender).
// Se incluye desde cubi.ino, solo con IPHONE en 1 (config.h).
#pragma once
#include <BLEHIDDevice.h>
#include <esp_partition.h>
#include <freertos/idf_additions.h>
#include <host/ble_hs.h>
#include <host/ble_gap.h>
#include <host/ble_gatt.h>
#include <host/ble_store.h>

namespace iph {

// ---------------------------------------------------------------- lo que sabe del iPhone (lo lee la pantalla)
volatile bool conectado = false, listoMusica = false, listoAvisos = false;
volatile int pila = -1, horaMin = -1; volatile uint32_t horaEn = 0;
volatile uint32_t uidLlamada = 0, uidEnCurso = 0; volatile bool hayLlamada = false, hayEnCurso = false;
static int minutos() { return horaMin < 0 ? -1 : (horaMin + (millis() - horaEn) / 60000) % 1440; }

// ---------------------------------------------------------------- caja negra: para revisar después de probar en el carro
// Vive en el pedazo "ffat" de la memoria (nadie más lo usa). Nunca guarda nombres, mensajes, canciones ni calles.
static const esp_partition_t *cajaP = nullptr; static uint32_t cajaPos = 0; static SemaphoreHandle_t cajaM;
constexpr uint32_t CAJA = 128 * 1024; static const char CAJA_MARCA[] = "GIGILOG1\n";
static void cajaBorrar() { if (!cajaP) return; esp_partition_erase_range(cajaP, 0, CAJA); esp_partition_write(cajaP, 0, CAJA_MARCA, 9); cajaPos = 9; }
static void cajaInit() {
  cajaM = xSemaphoreCreateMutex();
  cajaP = esp_partition_find_first(ESP_PARTITION_TYPE_DATA, ESP_PARTITION_SUBTYPE_DATA_FAT, nullptr);
  if (!cajaP || cajaP->size < CAJA) { cajaP = nullptr; return; }
  char m[9]; esp_partition_read(cajaP, 0, m, 9);
  if (memcmp(m, CAJA_MARCA, 9)) { cajaBorrar(); return; }
  uint32_t a = 9, b = CAJA;                                        // lo escrito va seguido desde el principio: se busca el final partiendo
  while (a < b) { uint32_t k = (a + b) / 2; uint8_t c; esp_partition_read(cajaP, k, &c, 1); if (c == 0xFF) b = k; else a = k + 1; }
  cajaPos = a;
}
static void caja(const char *f, ...) {
  char s[220]; const int m = minutos();
  int n = m < 0 ? snprintf(s, sizeof s, "%lus ", (unsigned long)(millis() / 1000)) : snprintf(s, sizeof s, "%02d:%02d %lus ", m / 60, m % 60, (unsigned long)(millis() / 1000));
  va_list v; va_start(v, f); n += vsnprintf(s + n, sizeof s - n - 1, f, v); va_end(v);
  n = min(n, (int)sizeof s - 2); s[n++] = '\n'; s[n] = 0;
  Serial.print("[iPhone] "); Serial.print(s);
  if (!cajaP) return;
  xSemaphoreTake(cajaM, portMAX_DELAY);
  if (cajaPos + n > CAJA) cajaBorrar();                            // ponytail: llena, empieza de cero (128 KB son varios viajes)
  esp_partition_write(cajaP, cajaPos, s, n); cajaPos += n;
  xSemaphoreGive(cajaM);
}
static void cajaVer() {
  if (!cajaP) { Serial.println("sin caja"); return; }
  char b[128]; Serial.println("=== CAJA ===");
  for (uint32_t i = 0; i < cajaPos; i += 128) { const uint32_t n = min((uint32_t)128, cajaPos - i); esp_partition_read(cajaP, i, b, n); Serial.write((uint8_t *)b, n); Serial.flush(); }
  Serial.println("=== FIN ===");
}

// ---------------------------------------------------------------- textos
// deja solo lo que la letra de Gigi sabe dibujar (sin emojis) y corta sin partir una tilde
static void limpiar(char *d, size_t cab, const char *s) {
  size_t n = 0; bool esp = true;
  while (*s && n + 4 < cab) {
    const char *a = s; uint32_t c = dib::sigUtf8(s);
    if (c == 0x2019 || c == 0x2018) c = '\''; else if (c == 0x201C || c == 0x201D) c = '"'; else if (c == 0x2013 || c == 0x2014) c = '-'; else if (c == '\n' || c == '\r' || c == 0xA0 || c == 0x202F) c = ' ';
    if (c == ' ') { if (!esp) d[n++] = ' '; esp = true; continue; }
    if (!dib::letra(c)) continue;
    if (c < 0x80) d[n++] = c; else { const size_t k = s - a; memcpy(d + n, a, k); n += k; }
    esp = false;
  }
  while (n && d[n - 1] == ' ') n--;
  d[n] = 0;
}
static String llano(const char *s) {   // minúsculas y sin tildes, para buscar palabras
  static const char T[] = "aaaaaaaceeeeiiiidnooooo ouuuuypsaaaaaaaceeeeiiiidnooooo ouuuuypy";   // de la À a la ÿ
  String o;
  while (*s) {
    uint32_t c = dib::sigUtf8(s);
    if (c >= 'A' && c <= 'Z') c += 32; else if (c >= 0xC0 && c < 0x100) c = T[c - 0xC0];
    o += c < 0x80 ? (char)c : ' ';
  }
  return o;
}
// para la caja negra: de un aviso de mapas solo quedan las palabras de manejar y las distancias; las calles y sus números van con *
static String tapar(const String &t) {
  static const char *OK[] = {"gira", "girar", "gire", "a", "la", "el", "en", "izquierda", "derecha", "recto", "continua", "continue", "sigue", "siga", "rotonda", "glorieta", "salida", "toma", "tome", "incorporate", "incorporese", "destino", "llegaste", "has", "llegado", "llegada",
    "m", "km", "metros", "kilometros", "min", "hacia", "por", "turn", "left", "right", "straight", "exit", "take", "the", "at", "roundabout", "keep", "merge", "onto", "arrived", "you", "your", "destination", "then", "luego", "despues", "u", "vuelta", "mantente", "carril", "ruta", "mas", "rapida", "trafico"};
  String o, p;
  for (int i = 0; i <= (int)t.length() && o.length() < 80; i++) {
    const char c = i < (int)t.length() ? t[i] : ' ';
    if (isalnum((uint8_t)c)) { p += c; continue; }
    if (p.length()) {
      bool ok = false;
      if (isdigit((uint8_t)p[0])) {                                // un número solo pasa si es una distancia o un tiempo
        String r = t.substring(min(i, (int)t.length())); r.trim();
        ok = p.endsWith("m") || r.startsWith("m ") || r == "m" || r.startsWith("km") || r.startsWith("metros") || r.startsWith("min");
      } else for (auto w : OK) ok |= p == w;
      o += ok ? p : String("*"); p = "";
    }
    o += c;
  }
  return o;
}

// ---------------------------------------------------------------- sucesos: de la tarea del Bluetooth a loop()
enum Tipo : uint8_t { CONECTO, SE_FUE, HORA, PILA, SUENA, CANCION, LLAMA, LLAMA_FIN, EN_LLAMADA, MENSAJE, MAPA };
struct Suceso { Tipo t; int n; char app[48], a[96], b[160]; };
static QueueHandle_t sucesos;
static void avisa(Tipo t, int n = 0, const char *app = "", const char *a = "", const char *b = "") {
  static Suceso s;                                                 // solo lo usa la tarea del iPhone
  s.t = t; s.n = n; strlcpy(s.app, app, sizeof s.app); limpiar(s.a, sizeof s.a, a); limpiar(s.b, sizeof s.b, b);
  xQueueSend(sucesos, &s, pdMS_TO_TICKS(200));
}

// ---------------------------------------------------------------- Bluetooth: las preguntas, de a una y esperando la respuesta
struct Aviso { uint16_t h, n; uint8_t d[247]; };                   // lo que el iPhone manda solo (notificaciones)
static QueueHandle_t avisos; static SemaphoreHandle_t fin; static volatile int finRc;
static volatile uint16_t con = BLE_HS_CONN_HANDLE_NONE; static volatile uint32_t conDesde = 0;
struct Car { uint16_t val, cccd; };                                // una característica del iPhone: dónde está y dónde se pide que avise
static Car hora, pilaC, amsCmd, amsUpd, ancsNS, ancsCP, ancsDS, svcCambio;
struct Quiero { const ble_uuid_t *u; Car *c; };
static uint16_t rIni, rFin, rCccd; static const Quiero *qLista; static int qN;
static uint8_t leido[32]; static volatile int leidoN;

static const ble_uuid16_t U_CTS = BLE_UUID16_INIT(0x1805), U_HORA = BLE_UUID16_INIT(0x2A2B), U_BAS = BLE_UUID16_INIT(0x180F), U_PILA = BLE_UUID16_INIT(0x2A19),
  U_GATT = BLE_UUID16_INIT(0x1801), U_CAMBIO = BLE_UUID16_INIT(0x2A05), U_CCCD = BLE_UUID16_INIT(0x2902);
static const ble_uuid128_t
  U_AMS = BLE_UUID128_INIT(0xDC, 0xF8, 0x55, 0xAD, 0x02, 0xC5, 0xF4, 0x8E, 0x3A, 0x43, 0x36, 0x0F, 0x2B, 0x50, 0xD3, 0x89),
  U_AMS_CMD = BLE_UUID128_INIT(0xC2, 0x51, 0xCA, 0xF7, 0x56, 0x0E, 0xDF, 0xB8, 0x8A, 0x4A, 0xB1, 0x57, 0xD8, 0x81, 0x3C, 0x9B),
  U_AMS_UPD = BLE_UUID128_INIT(0x02, 0xC1, 0x96, 0xBA, 0x92, 0xBB, 0x0C, 0x9A, 0x1F, 0x41, 0x8D, 0x80, 0xCE, 0xAB, 0x7C, 0x2F),
  U_ANCS = BLE_UUID128_INIT(0xD0, 0x00, 0x2D, 0x12, 0x1E, 0x4B, 0x0F, 0xA4, 0x99, 0x4E, 0xCE, 0xB5, 0x31, 0xF4, 0x05, 0x79),
  U_ANCS_NS = BLE_UUID128_INIT(0xBD, 0x1D, 0xA2, 0x99, 0xE6, 0x25, 0x58, 0x8C, 0xD9, 0x42, 0x01, 0x63, 0x0D, 0x12, 0xBF, 0x9F),
  U_ANCS_CP = BLE_UUID128_INIT(0xD9, 0xD9, 0xAA, 0xFD, 0xBD, 0x9B, 0x21, 0x98, 0xA8, 0x49, 0xE1, 0x45, 0xF3, 0xD8, 0xD1, 0x69),
  U_ANCS_DS = BLE_UUID128_INIT(0xFB, 0x7B, 0x7C, 0xCE, 0x6A, 0xB3, 0x44, 0xBE, 0xB5, 0x4B, 0xD6, 0x24, 0xE9, 0xC6, 0xEA, 0x22);

static int termino(const ble_gatt_error *e) { finRc = e->status == BLE_HS_EDONE ? 0 : e->status; xSemaphoreGive(fin); return 0; }
static int cbSvc(uint16_t, const ble_gatt_error *e, const ble_gatt_svc *s, void *) {
  if (e->status == 0 && s) { rIni = s->start_handle; rFin = s->end_handle; return 0; }
  return termino(e);
}
static int cbChr(uint16_t, const ble_gatt_error *e, const ble_gatt_chr *c, void *) {
  if (e->status == 0 && c) { for (int i = 0; i < qN; i++) if (!ble_uuid_cmp(&c->uuid.u, qLista[i].u)) qLista[i].c->val = c->val_handle; return 0; }
  return termino(e);
}
static int cbDsc(uint16_t, const ble_gatt_error *e, uint16_t, const ble_gatt_dsc *d, void *) {
  if (e->status == 0 && d) { if (!rCccd && !ble_uuid_cmp(&d->uuid.u, &U_CCCD.u)) rCccd = d->handle; return 0; }   // el primero después del valor es el suyo
  return termino(e);
}
static int cbAtt(uint16_t, const ble_gatt_error *e, ble_gatt_attr *a, void *) {
  if (e->status == 0 && a && a->om) { leidoN = min((int)OS_MBUF_PKTLEN(a->om), (int)sizeof leido); os_mbuf_copydata(a->om, 0, leidoN, leido); }
  return termino(e);
}
static int espera(int rc) {                                        // el resultado de una pregunta: 0 = bien
  if (rc) return rc;
  if (!xSemaphoreTake(fin, pdMS_TO_TICKS(35000))) return BLE_HS_ETIMEOUT;   // NimBLE corta solo a los 30 s
  return finRc;
}
static int escribe(uint16_t h, const uint8_t *d, uint16_t n) { xSemaphoreTake(fin, 0); return espera(ble_gattc_write_flat(con, h, d, n, cbAtt, nullptr)); }
static int lee(uint16_t h) { xSemaphoreTake(fin, 0); leidoN = 0; return espera(ble_gattc_read(con, h, cbAtt, nullptr)); }
static int busca(const ble_uuid_t *svc, const Quiero *q, int n) {  // un servicio del iPhone y las características que interesan
  for (int i = 0; i < n; i++) *q[i].c = {0, 0};
  rIni = rFin = 0; xSemaphoreTake(fin, 0);
  const int rc = espera(ble_gattc_disc_svc_by_uuid(con, svc, cbSvc, nullptr));
  if (rc) return rc;
  if (!rIni) return -1;                                            // no lo ofrece (o todavía no)
  qLista = q; qN = n;
  return espera(ble_gattc_disc_all_chrs(con, rIni, rFin, cbChr, nullptr));
}
static int suscribe(Car &c, bool indica = false) {                 // va justo después de su busca(): usa hasta dónde llega el servicio
  if (!c.val) return -1;
  rCccd = 0; xSemaphoreTake(fin, 0);
  const int rc = espera(ble_gattc_disc_all_dscs(con, c.val, rFin, cbDsc, nullptr));
  if (rc) return rc;
  if (!rCccd) return -2;
  c.cccd = rCccd; const uint8_t v[2] = {(uint8_t)(indica ? 2 : 1), 0};
  return escribe(c.cccd, v, 2);
}
static int oyente(ble_gap_event *e, void *) {                      // corre en la tarea del Bluetooth: solo copia
  if (e->type == BLE_GAP_EVENT_NOTIFY_RX && e->notify_rx.conn_handle == con && e->notify_rx.om) {
    static Aviso a; a.h = e->notify_rx.attr_handle; a.n = min((int)OS_MBUF_PKTLEN(e->notify_rx.om), (int)sizeof a.d);
    os_mbuf_copydata(e->notify_rx.om, 0, a.n, a.d);
    xQueueSend(avisos, &a, 0);
  }
  return 0;
}
static bool cifrado() { ble_gap_conn_desc d; return con != BLE_HS_CONN_HANDLE_NONE && ble_gap_conn_find(con, &d) == 0 && d.sec_state.encrypted; }

// ---------------------------------------------------------------- la música (AMS)
static char cTit[96], cArt[96], cApp[48]; static bool cSuena = false; static uint32_t cCambio = 0;
static void musica(const Aviso &a) {                               // quién (0 reproductor, 2 canción), qué dato, si viene cortado, y el texto
  if (a.n < 3) return;
  char v[245]; const int n = min((int)a.n - 3, (int)sizeof v - 1); memcpy(v, a.d + 3, n); v[n] = 0;
  if (a.d[0] == 0 && a.d[1] == 0) { strlcpy(cApp, v, sizeof cApp); caja("reproductor: %s", cApp); }
  else if (a.d[0] == 0 && a.d[1] == 1) { const bool s = v[0] == '1'; if (s != cSuena) caja(s ? "play" : "pausa"); cSuena = s; }
  else if (a.d[0] == 2 && a.d[1] == 0) strlcpy(cArt, v, sizeof cArt);
  else if (a.d[0] == 2 && a.d[1] == 2) strlcpy(cTit, v, sizeof cTit);
  else return;
  cCambio = millis() | 1;
}
// con estas apps lo que suena es un video o alguien hablando: Gigi no baila con eso
static bool esVideo(const char *app) {
  static const char *V[] = {"youtube", "tiktok", "instagram", "facebook", "netflix", "disney+", "prime video", "max", "hbo max", "safari", "chrome", "podcasts", "whatsapp", "telegram", "twitch", "fotos", "photos", "x", "audible", "libros", "books", "tv"};
  const String s = llano(app); for (auto v : V) if (s == v) return true;
  return false;
}

// ---------------------------------------------------------------- los avisos (ANCS)
struct Pend { uint32_t uid; uint8_t ev, cat, flags; bool soloMapa; };
static Pend pend[32]; static int nPend = 0; static bool pidiendo = false; static uint32_t pideT = 0;
static uint8_t ds[420]; static int dsN = 0;
static uint32_t u32(const uint8_t *p) { return (uint32_t)p[0] | (uint32_t)p[1] << 8 | (uint32_t)p[2] << 16 | (uint32_t)p[3] << 24; }
static void ponU32(uint8_t *p, uint32_t u) { for (int i = 0; i < 4; i++) p[i] = u >> (8 * i); }
static void sacaPend() { pidiendo = false; if (nPend) memmove(pend, pend + 1, sizeof(Pend) * --nPend); }
static void avisoNuevo(const Aviso &a) {                           // solo dice que llegó (o se quitó) uno: el detalle se pide aparte
  if (a.n < 8) return;
  Pend p{u32(a.d + 4), a.d[0], a.d[2], a.d[1], false};              // ev: 0 nuevo, 1 cambió, 2 se quitó; cat: 1 llamada, 10 ubicación, 12 en llamada
  if (p.ev == 2) {
    if (hayLlamada && p.uid == uidLlamada) { hayLlamada = false; caja("llamada: se quito el aviso"); avisa(LLAMA_FIN, 0); }
    if (hayEnCurso && p.uid == uidEnCurso) { hayEnCurso = false; caja("llamada en curso: termino"); avisa(LLAMA_FIN, 1); }
    return;
  }
  if (p.cat == 12) { if (!hayEnCurso) { uidEnCurso = p.uid; hayEnCurso = true; caja("llamada en curso"); avisa(EN_LLAMADA); } return; }
  // los que ya estaban antes de conectarse y los que solo cambian se leen igual, pero se usan solo si son de un mapa:
  // la navegación de Google Maps es un aviso que ya estaba y se va actualizando con cada giro
  p.soloMapa = ((p.flags & 4) && p.cat != 1) || p.ev == 1;
  if (p.cat == 1) { uidLlamada = p.uid; hayLlamada = true; }
  if (nPend == 32) return;                                         // demasiados a la vez: se pierde el último
  pend[nPend++] = p;
}
static void avisoPide() {
  if (pidiendo && millis() - pideT > 4000) { sacaPend(); caja("aviso sin respuesta"); }
  if (pidiendo || !nPend || !listoAvisos) return;
  uint8_t q[] = {0, 0, 0, 0, 0, 0, 1, 80, 0, 3, 140, 0};           // la app, el título (80) y el mensaje (140)
  ponU32(q + 1, pend[0].uid); dsN = 0; pidiendo = true; pideT = millis();
  const int rc = escribe(ancsCP.val, q, sizeof q);
  if (rc) { sacaPend(); caja("aviso: error %d", rc); }             // lo normal: ya lo habían quitado
}
static void avisoDetalle(const Aviso &a) {                         // puede llegar en pedazos
  if (!pidiendo) return;
  if (!dsN && (a.n < 5 || a.d[0] != 0 || u32(a.d + 1) != pend[0].uid)) return;   // la respuesta atrasada de otro
  const int k = min((int)a.n, (int)sizeof ds - dsN); memcpy(ds + dsN, a.d, k); dsN += k;
  static char v[3][164]; int p = 5;
  for (int i = 0; i < 3; i++) {
    if (p + 3 > dsN) return;
    const int n = ds[p + 1] | ds[p + 2] << 8; if (p + 3 + n > dsN) return;
    const int m = min(n, 163); memcpy(v[i], ds + p + 3, m); v[i][m] = 0; p += 3 + n;
  }
  const Pend q = pend[0]; sacaPend();
  const String app = llano(v[0]);
  const bool mapa = app.indexOf("maps") >= 0 || app.indexOf("waze") >= 0;
  if (q.soloMapa && !mapa) return;
  if (mapa) caja("MAPA %s ev=%d cat=%d flags=%d: %s | %s", v[0], q.ev, q.cat, q.flags, tapar(llano(v[1])).c_str(), tapar(llano(v[2])).c_str());
  else caja("aviso %s ev=%d cat=%d flags=%d (titulo %d, mensaje %d letras)", v[0], q.ev, q.cat, q.flags, (int)strlen(v[1]), (int)strlen(v[2]));
  if (q.cat == 1) { if (hayLlamada && uidLlamada == q.uid) avisa(LLAMA, 0, v[0], v[1], v[2]); }
  else if (mapa) avisa(MAPA, 0, v[0], v[1], v[2]);
  else if (q.ev == 0 && !(q.flags & 1)) avisa(MENSAJE, q.cat, v[0], v[1], v[2]);   // los silenciosos no
}

// ---------------------------------------------------------------- pedirle cosas al iPhone (se puede desde loop())
enum Pido : uint8_t { P_PLAY = 2, P_SIGUE = 3, P_ANTES = 4, P_SIRI = 100, P_CONTESTA, P_CUELGA, P_OLVIDA };
static QueueHandle_t pedidos; static BLECharacteristic *botones;
static bool pedir(Pido p) { if (!conectado && p != P_OLVIDA) return false; const uint8_t v = p; return xQueueSend(pedidos, &v, 0) == pdTRUE; }
static void boton(uint8_t bit) {                                   // un toque del control remoto
  uint8_t v = 1 << bit; botones->setValue(&v, 1); botones->notify(); vTaskDelay(pdMS_TO_TICKS(120));
  v = 0; botones->setValue(&v, 1); botones->notify();
}
static void atiendePedido(uint8_t p) {
  if (p == P_OLVIDA) { caja("olvidar los iPhone"); ble_store_clear(); if (con != BLE_HS_CONN_HANDLE_NONE) ble_gap_terminate(con, BLE_ERR_REM_USER_CONN_TERM); return; }
  if (p == P_SIRI) { boton(5); caja("boton de Siri"); return; }
  if (p == P_CONTESTA || p == P_CUELGA) {
    if (!listoAvisos || (!hayLlamada && !hayEnCurso)) return;
    uint8_t q[] = {2, 0, 0, 0, 0, (uint8_t)(p == P_CONTESTA ? 0 : 1)}; ponU32(q + 1, hayLlamada ? uidLlamada : uidEnCurso);
    const int rc = escribe(ancsCP.val, q, sizeof q); caja("%s: %d", p == P_CONTESTA ? "contestar" : "colgar", rc); return;
  }
  int rc = -1;
  if (listoMusica) rc = escribe(amsCmd.val, &p, 1);
  if (rc) boton(p == P_PLAY ? 0 : p == P_SIGUE ? 1 : 2);           // si el servicio de música no responde, con el botón
  caja("orden de musica %d: %d", p, rc);
}

// ---------------------------------------------------------------- la tarea
static void ponHora() { if (leidoN < 7) return; horaMin = leido[4] * 60 + leido[5]; horaEn = millis() - leido[6] * 1000UL; avisa(HORA, horaMin); }
static void conecta(bool primera) {                                // lo que falte por conseguir del iPhone
  int rc; auto caja = [=](const char *f, int r) { if (primera || !r) iph::caja(f, r); };   // los reintentos iguales no se anotan
  if (!svcCambio.cccd) { const Quiero q[] = {{&U_CAMBIO.u, &svcCambio}}; rc = busca(&U_GATT.u, q, 1); if (!rc) rc = suscribe(svcCambio, true); caja("cambios: %d", rc); }
  if (!hora.val) { const Quiero q[] = {{&U_HORA.u, &hora}}; rc = busca(&U_CTS.u, q, 1); if (!rc && hora.val) { suscribe(hora); rc = lee(hora.val); if (!rc) ponHora(); } caja("hora: %d", rc); }
  if (!pilaC.val) { const Quiero q[] = {{&U_PILA.u, &pilaC}}; rc = busca(&U_BAS.u, q, 1); if (!rc && pilaC.val) { suscribe(pilaC); rc = lee(pilaC.val); if (!rc && leidoN) { pila = leido[0]; avisa(PILA, pila); } } caja("pila: %d", rc); }
  if (!listoMusica) {
    const Quiero q[] = {{&U_AMS_CMD.u, &amsCmd}, {&U_AMS_UPD.u, &amsUpd}};
    static const uint8_t rep[] = {0, 0, 1}, pista[] = {2, 0, 2};    // del reproductor, el nombre y si suena; de la canción, artista y título
    rc = busca(&U_AMS.u, q, 2); if (!rc) rc = suscribe(amsUpd); if (!rc) rc = escribe(amsUpd.val, rep, 3); if (!rc) rc = escribe(amsUpd.val, pista, 3);
    listoMusica = !rc && amsCmd.val; caja("musica: %d", rc);
  }
  if (!listoAvisos) {                                              // hasta que den el permiso, falla: se vuelve a intentar
    const Quiero q[] = {{&U_ANCS_NS.u, &ancsNS}, {&U_ANCS_CP.u, &ancsCP}, {&U_ANCS_DS.u, &ancsDS}};
    rc = busca(&U_ANCS.u, q, 3); if (!rc) rc = suscribe(ancsDS); if (!rc) rc = suscribe(ancsNS);   // primero por donde llega el detalle
    listoAvisos = !rc && ancsCP.val; caja("avisos: %d", rc);
  }
}
static void limpia() {
  hora = pilaC = amsCmd = amsUpd = ancsNS = ancsCP = ancsDS = svcCambio = Car{0, 0}; listoMusica = listoAvisos = false; pila = -1; nPend = 0; pidiendo = false;
  cTit[0] = cArt[0] = cApp[0] = 0; cSuena = false; cCambio = 0; hayLlamada = hayEnCurso = false;
}
static void tarea(void *) {
  static Aviso a; uint16_t antes = BLE_HS_CONN_HANDLE_NONE; uint32_t antesT = 0; bool pedi = false, cif = false, cambio = false; uint32_t reintenta = 0, tHora = 0; int intentos = 0;
  caja("Gigi prendio (motivo %d), memoria interna libre %u", (int)esp_reset_reason(), (unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL));
  for (;;) {
    const uint16_t h = con; uint32_t now = millis(); uint8_t p;
    if (h != antes || conDesde != antesT) {                         // el número de conexión se repite: la hora dice si es otra
      if (conectado) { conectado = false; avisa(SE_FUE); }
      caja(h == BLE_HS_CONN_HANDLE_NONE ? "se desconecto" : "se conecto alguien");
      limpia(); antes = h; antesT = conDesde; pedi = cif = cambio = false; intentos = 0;
    }
    while (xQueueReceive(pedidos, &p, 0)) atiendePedido(p);
    if (h != BLE_HS_CONN_HANDLE_NONE && !cif) {
      if (cifrado()) { cif = true; caja("emparejado"); reintenta = now + 300; }
      else if (!pedi && now - conDesde > 2500) { pedi = true; caja("pido emparejar: %d", ble_gap_security_initiate(h)); }
      else if (now - conDesde > 60000) { caja("no emparejo en 60 s: lo suelto"); ble_gap_terminate(h, BLE_ERR_REM_USER_CONN_TERM); vTaskDelay(pdMS_TO_TICKS(1000)); }
    } else if (h != BLE_HS_CONN_HANDLE_NONE) {
      if (cambio) { cambio = false; caja("el iPhone cambio sus servicios"); listoMusica = listoAvisos = false; intentos = 0; reintenta = now + 500; }
      if ((!listoMusica || !listoAvisos) && (int32_t)(now - reintenta) >= 0) {
        conecta(!intentos); reintenta = millis() + (++intentos < 24 ? 5000 : 60000);   // los primeros 2 minutos, seguido (mientras aceptan el permiso)
        if (!conectado && con == h && (listoMusica || listoAvisos || hora.val)) { conectado = true; avisa(CONECTO); }
      }
      if (hora.val && now - tHora > 1800000) { tHora = now; if (!lee(hora.val)) ponHora(); }
      avisoPide();
    }
    for (int i = 0; i < 16 && xQueueReceive(avisos, &a, i ? 0 : pdMS_TO_TICKS(60)); i++) {
      if (h == BLE_HS_CONN_HANDLE_NONE || !a.h) continue;
      if (a.h == amsUpd.val) musica(a);
      else if (a.h == ancsNS.val) avisoNuevo(a);
      else if (a.h == ancsDS.val) avisoDetalle(a);
      else if (a.h == svcCambio.val) cambio = true;
      else if (a.h == pilaC.val && a.n) { pila = a.d[0]; avisa(PILA, pila); }
      else if (a.h == hora.val && a.n >= 7) { leidoN = 7; memcpy(leido, a.d, 7); ponHora(); }
    }
    if (cCambio && millis() - cCambio > 350) { cCambio = 0; avisa(SUENA, cSuena ? (esVideo(cApp) ? 2 : 1) : 0); avisa(CANCION, 0, cApp, cTit, cArt); }   // título, artista y play llegan sueltos: se juntan
  }
}

// ---------------------------------------------------------------- arranque (dentro de bleInit, con el servidor ya creado)
// los botones: play/pausa, siguiente, anterior, volumen + y -, y el de voz (Siri)
static const uint8_t MAPA_HID[] = {0x05, 0x0C, 0x09, 0x01, 0xA1, 0x01, 0x85, 0x01, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x06,
  0x09, 0xCD, 0x09, 0xB5, 0x09, 0xB6, 0x09, 0xE9, 0x09, 0xEA, 0x09, 0xCF, 0x81, 0x02, 0x95, 0x02, 0x81, 0x03, 0xC0};
static void iniciar(BLEServer *s) {
  cajaInit();
  fin = xSemaphoreCreateBinary(); pedidos = xQueueCreate(6, 1);
  avisos = xQueueCreateWithCaps(24, sizeof(Aviso), MALLOC_CAP_SPIRAM); sucesos = xQueueCreateWithCaps(12, sizeof(Suceso), MALLOC_CAP_SPIRAM);
  ble_hs_cfg.sm_io_cap = BLE_HS_IO_NO_INPUT_OUTPUT; ble_hs_cfg.sm_bonding = 1; ble_hs_cfg.sm_mitm = 0; ble_hs_cfg.sm_sc = 1;
  ble_hs_cfg.sm_our_key_dist = ble_hs_cfg.sm_their_key_dist = BLE_SM_PAIR_KEY_DIST_ENC | BLE_SM_PAIR_KEY_DIST_ID;   // ID: para reconocerlo aunque cambie de dirección
  BLEDevice::setCustomGapHandler(oyente);
  BLEHIDDevice *hid = new BLEHIDDevice(s);
  hid->manufacturer(); hid->manufacturer("Cubi"); hid->pnp(0x02, 0xE502, 0xA111, 0x0210); hid->hidInfo(0x00, 0x02);
  hid->reportMap((uint8_t *)MAPA_HID, sizeof MAPA_HID); botones = hid->inputReport(1); hid->setBatteryLevel(100);
  hid->startServices();
  // El anuncio lleva que es un control remoto y que busca los avisos del iPhone; el nombre va en la respuesta (no cabe).
  // No lleva el código de la app de Android: así la app de otra Gigi no se conecta a esta por error.
  BLEAdvertisementData d, r; d.setFlags(0x06); d.setAppearance(0x0180); d.setCompleteServices(BLEUUID((uint16_t)0x1812));
  char sol[18]; sol[0] = 17; sol[1] = 0x15; memcpy(sol + 2, U_ANCS.value, 16); d.addData(sol, 18);
  r.setName(NOMBRE_BLE);
  BLEAdvertising *a = BLEDevice::getAdvertising(); a->setAdvertisementData(d); a->setScanResponseData(r); a->setScanResponse(true);
  xTaskCreatePinnedToCore(tarea, "iphone", 6144, nullptr, 1, nullptr, 0);
}
static void entra(uint16_t h) { conDesde = millis(); con = h; }
static void sale(uint16_t h) { if (con == h) con = BLE_HS_CONN_HANDLE_NONE; }

// ---------------------------------------------------------------- el letrero de arriba: qué suena, quién escribe, quién llama
static char lTit[96], lSub[160]; static uint32_t lDesde = 0, lHasta = 0; static bool lAbajo = false;
static void letrero(const char *t, const char *s, uint32_t ms, bool abajo = false) {   // abajo: cuando arriba sale el dibujo del aviso
  lAbajo = abajo; strlcpy(lTit, t, sizeof lTit); strlcpy(lSub, s, sizeof lSub); lDesde = millis(); lHasta = lDesde + ms; }
static void cabe(char *d, size_t cab, const char *s, float &tam, float minTam, float ancho) {   // achica la letra hasta minTam; si aún no cabe, corta con puntos
  strlcpy(d, s, cab - 3);
  while (tam > minTam && dib::anchoTexto(d, tam) > ancho) tam -= 1;
  size_t n = strlen(d);
  while (n && dib::anchoTexto(d, tam) > ancho) { n--; while (n && (d[n] & 0xC0) == 0x80) n--; strcpy(d + n, "..."); }
}
static void pintarLetrero(uint32_t now) {
  if (now >= lHasta || !lTit[0]) return;
  const float a = constrain(fminf((now - lDesde) / 250.f, (lHasta - now) / 350.f), 0.f, 1.f);
  const bool red = dib::radioPantalla() > 0, sub = lSub[0]; const float cx = dib::W / 2.f, hw = red ? 158 : 204, an = hw * 2 - 36;
  static char t[99], s[163], s2[163]; float tt = 34, ts = 24, t2 = 22; cabe(t, sizeof t, lTit, tt, 24, an);
  s2[0] = 0; strlcpy(s, lSub, sizeof s);
  if (dib::anchoTexto(s, 22) > an) {                                // no cabe en un renglón: se parte en dos por la última palabra que cabe
    char *e = s + strlen(s); while (e && dib::anchoTexto(s, 22) > an) { *e = 0; e = strrchr(s, ' '); if (e) *e = 0; }
    if (e) { cabe(s2, sizeof s2, lSub + strlen(s) + 1, t2, 22, an); ts = 22; } else cabe(s, sizeof s, lSub, ts, 20, an);
  }
  const float hh = s2[0] ? 54 : sub ? 42 : 28, cy = lAbajo ? (red ? 345 : dib::H - 8) - hh : (red ? 12 : 8) + hh;
  dib::figura(cx - hw - 2, cy - hh - 2, cx + hw + 2, cy + hh + 2, dib::solido(dib::Col{24, 30, 50}, 0.92f * a), [=](float x, float y) { return dib::dCaja(x, y, cx, cy, hw, hh, 24); });
  dib::texto(t, cx, s2[0] ? cy - 30 : sub ? cy - 16 : cy, tt, dib::Col{255, 255, 255}, a);
  if (sub) dib::texto(s, cx, s2[0] ? cy + 5 : cy + 20, ts, dib::Col{160, 205, 255}, a);
  if (s2[0]) dib::texto(s2, cx, cy + 32, t2, dib::Col{160, 205, 255}, a);
}

// ---------------------------------------------------------------- qué entiende Gigi
// El instrumento por el artista: el iPhone no dice el género. Si no está en la lista, lo escoge el oído.
static int ritmoDe(const char *art) {
  using namespace caras;
  static const struct { Ritmo r; const char *quienes; } T[] = {
    {R_ACORDEON, "carlos vives|diomedes|silvestre dangond|binomio de oro|los diablitos|peter manjarres|jorge celedon|rafael orozco|elder dayan|los inquietos|los gigantes del vallenato|jorge onate|felipe pelaez"},
    {R_URBANO, "bad bunny|j balvin|karol g|maluma|feid|daddy yankee|ozuna|rauw alejandro|anuel aa|don omar|wisin|nicky jam|blessd|ryan castro|arcangel|myke towers|plan b|zion|tego calderon"},
    {R_TROPICAL, "grupo niche|joe arroyo|hector lavoe|marc anthony|celia cruz|ruben blades|willie colon|fruko|el gran combo|juan luis guerra|romeo santos|aventura|elvis crespo|guayacan|eddie santiago|frankie ruiz|rodolfo aicardi|gilberto santa rosa|prince royce"},
    {R_MANOS, "vicente fernandez|alejandro fernandez|christian nodal|jhonny rivera|yeison jimenez|jessi uribe|peso pluma|dario gomez|luis alberto posada|pipe bueno|antonio aguilar|el charrito negro"},
    {R_ROCK, "metallica|ac/dc|queen|guns n' roses|nirvana|soda stereo|linkin park|mana|aterciopelados|red hot chili peppers|iron maiden|foo fighters|green day|enanitos verdes|caifanes|bon jovi"},
    {R_DJ, "david guetta|calvin harris|avicii|tiesto|martin garrix|daft punk|marshmello|skrillex|armin van buuren|swedish house mafia|fisher|alok"},
    {R_VELA, "luis miguel|rocio durcal|juan gabriel|jose jose|camilo sesto|ana gabriel|ricardo arjona|leo dan|myriam hernandez|franco de vita|pimpinela"},
    {R_GUITARRA, "andres cepeda|ed sheeran|jack johnson|fonseca|morat|juanes"},
    {R_JAZZ, "frank sinatra|louis armstrong|norah jones|miles davis|amy winehouse"}};
  const String s = " " + llano(art) + " ";
  for (auto &t : T) for (const char *p = t.quienes; *p;) {
    const char *f = strchrnul(p, '|'); const String q = String(p).substring(0, f - p); p = *f ? f + 1 : f;
    const int i = s.indexOf(q);
    if (i > 0 && !isalnum((uint8_t)s[i - 1]) && !isalnum((uint8_t)s[i + q.length()])) return t.r;   // la palabra entera
  }
  return -1;
}
static bool tiene(const String &s, std::initializer_list<const char *> l) { for (auto p : l) if (s.indexOf(p) >= 0) return true; return false; }
static int giroDe(const String &s) {                               // 1 izquierda, 2 derecha, 3 recto, 4 llegamos, 0 no es un giro
  if (tiene(s, {"has llegado", "llegaste", "llegamos", "arrived"})) return 4;
  const int i = max(s.indexOf("izquierda"), s.indexOf("left")), d = max(s.indexOf("derecha"), s.indexOf("right"));
  if (i >= 0 && (d < 0 || i < d)) return 1;                        // si nombra los dos, el primero
  if (d >= 0) return 2;
  return tiene(s, {"recto", "continua", "sigue por", "straight", "continue"}) ? 3 : 0;
}
static int metrosDe(const String &s) {                             // "200 m", "1,2 km" -> metros; -1 = no dice
  for (int i = 0; i < (int)s.length(); i++) {
    if (!isdigit((uint8_t)s[i]) || (i && isalnum((uint8_t)s[i - 1]))) continue;
    int j = i, n = 0, d = 0; while (j < (int)s.length() && isdigit((uint8_t)s[j]) && n < 100000) n = n * 10 + s[j++] - '0';
    if (j + 1 < (int)s.length() && (s[j] == ',' || s[j] == '.') && isdigit((uint8_t)s[j + 1])) { d = (s[j + 1] - '0') * 100; j += 2; while (j < (int)s.length() && isdigit((uint8_t)s[j])) j++; }
    while (j < (int)s.length() && s[j] == ' ') j++;
    const String r = s.substring(j, j + 8) + " ";
    if (r.startsWith("km") || r.startsWith("kilom")) return n * 1000 + d;
    if (r.startsWith("metro") || (r[0] == 'm' && !isalnum((uint8_t)r[1]))) return n;
    i = j - 1;
  }
  return -1;
}
static void calleDe(const char *s, char *d, size_t cab) {          // lo que va después de "en", "por" o "hacia"; "" si no hay
  const char *m = nullptr; for (auto p : {" en ", " por ", " hacia ", " onto "}) for (const char *q = s; (q = strstr(q, p)); q++) if (!isdigit((uint8_t)q[strlen(p)]) && (!m || q + strlen(p) > m)) m = q + strlen(p);
  limpiar(d, cab, m ? m : "");
}
static void simular(char c) {                                      // por el cable: lo mismo que mandaría un iPhone (datos inventados)
  if (c == 'C') { avisa(SUENA, 1); avisa(CANCION, 0, "Spotify", "La Gota Fría", "Carlos Vives"); }
  else if (c == 'V') { avisa(SUENA, 0); avisa(CANCION, 0, "Spotify", "La Gota Fría", "Carlos Vives"); }
  else if (c == 'W') avisa(MENSAJE, 4, "net.whatsapp.WhatsApp", "María José", "¿Ya vienes? Te espero en la entrada del edificio, trae las llaves");
  else if (c == 'R') avisa(LLAMA, 0, "com.apple.mobilephone", "Mamá");
  else if (c == 'E') avisa(EN_LLAMADA);
  else if (c == 'F') avisa(LLAMA_FIN, 1);
  else if (c == 'G') avisa(MAPA, 0, "com.google.Maps", "200 m", "Gira a la derecha en la calle de ejemplo");
  else if (c == 'H') avisa(HORA, 15 * 60 + 45);
}
static void probar() {                                             // la "i" del cable: revisa lo que no necesita un iPhone
  int mal = 0; auto es = [&](bool b, const char *q) { if (!b) { mal++; Serial.printf("MAL: %s\n", q); } };
  es(giroDe(llano("En 200 m, gira a la IZQUIERDA")) == 1, "izquierda"); es(giroDe(llano("Turn right onto Main")) == 2, "derecha"); es(giroDe(llano("Has llegado a tu destino")) == 4, "llegada");
  es(giroDe(llano("Gira a la derecha y luego a la izquierda")) == 2, "el primero de dos"); es(giroDe(llano("Hay una ruta más rápida")) == 0, "no es giro");
  es(llano("ÁÉÍÓÚÑÜ áéíóúñü") == "aeiounu aeiounu", "tildes"); es(tapar("en 200 m gira a la izquierda en calle 72") == "en 200 m gira a la izquierda en * * ", "tapar calles");
  es(metrosDe("en 200 m, gira") == 200 && metrosDe("a 1,2 km") == 1200 && metrosDe("calle 72 mz 3") == -1, "metros"); { char c[24]; calleDe("En 200 m, gira a la izquierda en Calle Ocho", c, sizeof c); es(!strcmp(c, "Calle Ocho"), "calle"); }
  es(ritmoDe("Maná") == caras::R_ROCK, "artista con tilde"); es(ritmoDe("Manantial") == -1, "artista parecido"); es(ritmoDe("KAROL G, Feid") == caras::R_URBANO, "dos artistas"); es(ritmoDe("Nadie") == -1, "desconocido");
  es(esVideo("YouTube") && !esVideo("YouTube Music") && !esVideo("Spotify"), "video o musica");
  char b[20]; limpiar(b, sizeof b, " Hola \xF0\x9F\x98\x80  n\xC3\xB1 \xE2\x80\x9Cx\xE2\x80\x9D\n"); es(!strcmp(b, "Hola nñ \"x\""), "limpiar");
  cajaVer(); Serial.printf("prueba del iPhone: %s\n", mal ? "FALLO" : "todo bien");
}

}  // namespace iph
