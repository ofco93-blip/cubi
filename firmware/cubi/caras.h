#pragma once
// Las caras de Isa (traídas a Cubi): ojos cápsula estilo Eilik con degradado, boquita vertical y reacciones de caricatura.
#include "dibujo.h"

namespace caras {

enum Base : uint8_t { REPOSO, ESCUCHA, HABLA, CANTA, PIENSA, DUERME, TELEFONO, N_BASE };   // TELEFONO = en llamada
enum Reac : uint8_t {
  NINGUNA, SALUDO, BACHE, FRENAZO, ACELERON, ARRANQUE, GIRO_IZQ, GIRO_DER, CARICIA, WHATSAPP, LLAMADA,
  CALOR, RISA, SORPRESA, AMOR, MAREO, MAPS_IZQ, MAPS_DER, LLEGAMOS, SOL, LLUVIA, FRIO, BATERIA, GUINO, CURIOSA, KAME, PUM, MAPS_RECTO, CINTURON, SONROJO, ENOJO, PAPAS, BEBIDA, CONSOLA, LEEMAPA, CONO, CRISPETAS, FELIZ, TRISTE, SUENO, PPT_PIEDRA, PPT_PAPEL, PPT_TIJERA, N_REAC
};
extern const char *NOMBRE_BASE[N_BASE];
extern const char *NOMBRE_REAC[N_REAC];
void mostrarGrados(int g, float seg, bool metros = false);
// mini mapa: calles alrededor (w: clase y puntos en hex, separadas por punto) y dónde va el carro (metros y rumbo)
void mapaVias(const char *w, bool primero, bool fin);
void mapaPos(float x, float y, float rumbo);
void mapaVista(bool completo);      // true: en la navegación, el mapa completo en vez de Cubi con las flechas
void mapaDia(bool dia);   // el tablero de Maps: claro de día, oscuro de noche
void mapaClima(int tipo, int grados);   // el Cubi del clima en la tarjeta: 0 sol, 1 luna, 2 nubes, 3 lluvia, 4 tormenta, 5 nieve (-1 = sin clima)
void mostrarDestino(int metros, const char *hora);   // a cuánto está el destino (-1 = no se sabe) y la hora de llegada ("" = no se sabe)
void reloj(int minutos);                              // la hora del celular (minutos desde la medianoche); el robot sigue contando solo
void mostrarCancion(const char *titulo, const char *artista);
void mostrarLetra(const char *renglon);          // el renglón de la letra que se está cantando ("" = ninguno)   // lo que suena, para la pantalla de música del gato
void mapaVel(int kmh);    // la velocidad que muestra el tablero (-1 = no mostrar)
void mostrarGiro(int forma);        // la forma del giro: 0 normal, 1 curva suave, 2 cerrada, 3 en U, 4 glorieta, 5 salida
void estiloManos(int e);            // 0 guante gordito, 1 de línea, 2 manopla lisa
void mostrarCalle(const char *c);   // la calle del próximo giro (con la flecha de Maps); "" la quita
void cuentaPum();                       // la pistola de confeti empieza la cuenta 3 2 1 (cuando el celular termina de hablar)   // los grados del clima arriba en la pantalla, por unos segundos

// ritmos de la música (cada uno con su baile y su instrumento)
enum Ritmo : uint8_t { R_POP, R_URBANO, R_ELECTRO, R_TROPICAL, R_KPOP, R_CORAZON, R_GROOVE, R_GUITARRA, R_DISFRUTA, R_ROCK,
                       R_JAZZ, R_DJ, R_PIANO, R_BARRAS, R_MANOS, R_ACORDEON, R_VELA, N_RITMO };   // los 4 últimos son de Cubi
extern const char *NOMBRE_RITMO[N_RITMO];

// lo que llega de los sensores en cada cuadro
struct Entradas {
  float boca = 0;      // 0..1: qué tan abierta (voz o música)
  float pulso = 0;     // 0..1: fase del golpe de la música (0 = golpe)
  float bpm = 0;
  uint8_t ritmo = R_POP;
  bool canta = true;    // el artista está cantando (si no, la boca se cierra y solo baila)
  float nivel = 0;      // 0..1: qué tan fuerte suena (las barritas)
  float ancho = 0.5f;   // 0 = boca redonda (o, u) .. 1 = estirada (i, e)
  float curva = 0;      // -1..1: hacia dónde gira el carro (mueve el destello del sol)
  float voz = 0;        // 0..1: qué tanto parece voz lo que oye (al máximo en las notas agudas sostenidas)
  float emocion = 0;    // 0..1: sostiene una nota larga: cierra los ojos y agarra el micrófono con las dos manos
};

// paquetes de caras (se escogen desde la app)
// NOVA_S y KIRA_S (antes anime y peluche) son Nova y Kira sólidas, sin rayitas; las de solo ojos no tienen boca
enum Paquete : uint8_t { CUBI_AZUL, MINIMALISTA, NOVA_S, KIRA_S, ATARDECER, OVALO, NEON, SIMPLE, CARICATURA, TRAZO, BOLITA, GATO, N_PAQ };   // se usan MINIMALISTA y las tres últimas
extern const char *NOMBRE_PAQ[N_PAQ];
void paquete(uint8_t p);
uint8_t paqueteAhora();             // la cara que quedó puesta (una vieja cae en la minimalista)
void tamano(float z);                   // qué tan grande se dibuja la cara (1 = como antes; de 0,5 a 1,5)

extern uint32_t prof[6];   // cuánto tardó cada parte del último cuadro (us): detrás, ojos, boca, delante
void banco(uint16_t *lenta, uint16_t *rapida, uint32_t *t);   // prueba de velocidad del dibujo (la "b" del cable)
void iniciar(uint32_t semilla);
void base(Base b);
Base baseActual();
void reaccion(Reac r);
Reac reaccionActual();
float duracion(Reac r);
// dibuja un cuadro; t en segundos, dt desde el anterior
void cuadro(float t, float dt, const Entradas &e);
// pantalla de "actualizando" (p de 0 a 1)
void progreso(float t, float p);

}  // namespace caras
