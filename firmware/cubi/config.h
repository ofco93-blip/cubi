// ===== Cubi — ajustes =====
#pragma once

// --- Bluetooth: así aparece el robot para la app ---
#define IPHONE 1                    // 1 = Gigi para iPhone, sin aplicación (iphone.h); 0 = la de siempre, con la app de Android
#if IPHONE
#define NOMBRE_BLE "Gigi"           // así sale en Ajustes > Bluetooth
#else
#define NOMBRE_BLE "Cubi"
#endif

// --- Pantalla ---
#define PANTALLA 0                  // 0 = auto, 1 = SH8601 (original), 2 = CO5300 (V2)
#define BRILLO_INICIAL 200          // 0..255
#define ROTACION_INICIAL 3          // 3 = montada de cabeza (carro), 1 = normal. Se cambia desde la app.

// --- Energía y batería (chip AXP2101) ---
// Funciona con la batería sin USB hasta que se le acaba: se despide y se apaga cuando la pila lleva 10 s por debajo de
// BAT_VACIA_MV (y prende al conectar el USB). Si se apaga muy pronto o aguanta hasta morir de golpe, se ajusta aquí.
#define BAT_VACIA_MV 3300           // milivoltios: pila vacía (el chip corta solo a los 3000)
#define BAT_AVISO_MV 3500           // por debajo de esto pone la cara de pila baja
#define APAGAR_SIN_USB_SEG 60       // cuando el carro corta el USB, se apaga a los N s (si está activado en la app)

// --- Sonido (parlante de la placa) ---
#define VOLUMEN_INICIAL 70          // 0..100
#define GANANCIA_DESPERTAR 2        // cuánto se amplifica lo que oye la palabra de despertar ("Hi Lili"): de fábrica; se ajusta en la app (sube si toca gritarle, baja si se despierta solo)
#define GANANCIA_MIC 4              // 0..7 (sube si no reacciona a la música, baja si reacciona a todo)

// --- Detección de música (se ven los valores en vivo en la app, pestaña Música) ---
#define BEAT_K          1.45f       // qué tanto debe saltar el bajo para contar un golpe
#define SONIDO_K        3.0f        // nivel sobre el ruido de fondo para considerar que "hay sonido"
#define BAJO_ALTO       0.38f       // proporción de bajos que se considera "bajo fuerte" (electrónica/reggaetón)
#define AGUDO_ALTO      0.22f       // proporción de agudos que se considera "brillante" (rock)
#define REG_MIN         0.35f       // 0..1: qué tan parejo debe repetirse el golpe para ser música (ruido ~0,1-0,25)

// --- Canto (lipsync). Se ajustan en vivo desde la app; estos son los valores de fábrica ---
#define UMBRAL_VOZ      0.35f       // 0..1: desde qué "parecido a voz" empieza a cantar (baja = canta más fácil)
#define GANANCIA_BOCA   1.3f        // qué tanto abre la boca

// --- Movimiento del carro ---
// Voltear la pantalla 180° (ROTACION 1 <-> 3) NO cambia estos signos: el eje adelante es el mismo.
#define ADELANTE_SIGNO  1           // si al FRENAR se pone feliz en vez de asustarse, pon -1
#define GIRO_SIGNO      1           // si en curva mira al lado contrario, pon -1
#define UMBRAL_FRENO    0.25f       // g sostenidos medio segundo para estrellarse contra el vidrio (se ajusta en la app)
#define UMBRAL_ACEL     0.25f
#define ADELANTO_GOLPE  0.09f       // s: lo que tarda en verse un golpe (micro + dibujo + pantalla); el baile se adelanta eso
#define UMBRAL_BACHE    0.4f        // golpe vertical (Lumi: 3,9 m/s²)
#define GIRO_MAREO      70.0f
#define MINUTOS_SUENO   5
#define MINUTOS_APAGAR  10   // sin movimiento, sonido ni toque: apaga la pantalla (cuida el OLED)

#define DEBUG_IMU 0
