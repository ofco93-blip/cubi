#pragma once
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif
void *barra316_iniciar(void);                           // NULL si no arrancó
void barra316_memorias(void *panel, uint16_t **a, uint16_t **b);   // las dos memorias del panel (320 x 820 cada una)
void barra316_mandar(void *panel, const uint16_t *px);  // muestra una de esas dos memorias (el panel es vertical)
#ifdef __cplusplus
}
#endif
