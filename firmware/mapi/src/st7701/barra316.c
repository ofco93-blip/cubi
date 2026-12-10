// La pantalla de la barra 3.16 (Waveshare ESP32-S3-LCD-3.16): ST7701 por RGB de 16 bits, arrancado por SPI de 3 hilos.
// Es lo mismo que hace el ejemplo de Waveshare (lvgl_port.c, 08_LVGL_V9_Test) con su driver de esp_lcd: con
// Arduino_GFX la pantalla quedaba negra. Los tiempos, pines y comandos son los de ese ejemplo.
#include "barra316.h"
#include "esp_lcd_st7701.h"
#include "esp_lcd_panel_io_additions.h"
#include "esp_lcd_panel_ops.h"
#include "esp_lcd_panel_rgb.h"
#include "esp_check.h"
#include "esp_cache.h"
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"

static const st7701_lcd_init_cmd_t lcd_init_cmds[] = 
{
//   cmd   data        data_size  delay_ms 1
  {0xFF,(uint8_t []){0x77,0x01,0x00,0x00,0x13},5,0},
  {0xEF,(uint8_t []){0x08},1,0},
  {0xFF,(uint8_t []){0x77,0x01,0x00,0x00,0x10},5,0},
  {0xC0,(uint8_t []){0xE5,0x02},2,0},
  {0xC1,(uint8_t []){0x15,0x0A},2,0},
  {0xC2,(uint8_t []){0x07,0x02},2,0},
  {0xCC,(uint8_t []){0x10},1,0},
  {0xB0,(uint8_t []){0x00,0x08,0x51,0x0D,0xCE,0x06,0x00,0x08,0x08,0x24,0x05,0xD0,0x0F,0x6F,0x36,0x1F},16,0},
  {0xB1,(uint8_t []){0x00,0x10,0x4F,0x0C,0x11,0x05,0x00,0x07,0x07,0x18,0x02,0xD3,0x11,0x6E,0x34,0x1F},16,0},
  {0xFF,(uint8_t []){0x77,0x01,0x00,0x00,0x11},5,0},
  {0xB0,(uint8_t []){0x4D},1,0},
  {0xB1,(uint8_t []){0x37},1,0},
  {0xB2,(uint8_t []){0x87},1,0},
  {0xB3,(uint8_t []){0x80},1,0},
  {0xB5,(uint8_t []){0x4A},1,0},
  {0xB7,(uint8_t []){0x85},1,0},
  {0xB8,(uint8_t []){0x21},1,0},
  {0xB9,(uint8_t []){0x00,0x13},2,0},
  {0xC0,(uint8_t []){0x09},1,0},
  {0xC1,(uint8_t []){0x78},1,0},
  {0xC2,(uint8_t []){0x78},1,0},
  {0xD0,(uint8_t []){0x88},1,0},
  {0xE0,(uint8_t []){0x80,0x00,0x02},3,100},
  {0xE1,(uint8_t []){0x0F,0xA0,0x00,0x00,0x10,0xA0,0x00,0x00,0x00,0x60,0x60},11,0},
  {0xE2,(uint8_t []){0x30,0x30,0x60,0x60,0x45,0xA0,0x00,0x00,0x46,0xA0,0x00,0x00,0x00},13,0},
  {0xE3,(uint8_t []){0x00,0x00,0x33,0x33},4,0},
  {0xE4,(uint8_t []){0x44,0x44},2,0},
  {0xE5,(uint8_t []){0x0F,0x4A,0xA0,0xA0,0x11,0x4A,0xA0,0xA0,0x13,0x4A,0xA0,0xA0,0x15,0x4A,0xA0,0xA0},16,0},
  {0xE6,(uint8_t []){0x00,0x00,0x33,0x33},4,0},
  {0xE7,(uint8_t []){0x44,0x44},2,0},
  {0xE8,(uint8_t []){0x10,0x4A,0xA0,0xA0,0x12,0x4A,0xA0,0xA0,0x14,0x4A,0xA0,0xA0,0x16,0x4A,0xA0,0xA0},16,0},
  {0xEB,(uint8_t []){0x02,0x00,0x4E,0x4E,0xEE,0x44,0x00},7,0},
  {0xED,(uint8_t []){0xFF,0xFF,0x04,0x56,0x72,0xFF,0xFF,0xFF,0xFF,0xFF,0xFF,0x27,0x65,0x40,0xFF,0xFF},16,0},
  {0xEF,(uint8_t []){0x08,0x08,0x08,0x40,0x3F,0x64},6,0},
  {0xFF,(uint8_t []){0x77,0x01,0x00,0x00,0x13},5,0},
  {0xE8,(uint8_t []){0x00,0x0E},2,0},
  {0xFF,(uint8_t []){0x77,0x01,0x00,0x00,0x00},5,0},
  {0x11,(uint8_t []){0x00},0,120},
  {0xFF,(uint8_t []){0x77,0x01,0x00,0x00,0x13},5,0},
  {0xE8,(uint8_t []){0x00,0x0C},2,10},
  {0xE8,(uint8_t []){0x00,0x00},2,0},
  {0xFF,(uint8_t []){0x77,0x01,0x00,0x00,0x00},5,0},
  {0x3A,(uint8_t []){0x55},1,0},
  {0x36,(uint8_t []){0x00},1,0},
  {0x35,(uint8_t []){0x00},1,0},
  {0x29,(uint8_t []){0x00},0,20},
};

static SemaphoreHandle_t cuadroListo;
static bool IRAM_ATTR fin_cuadro(esp_lcd_panel_handle_t p, const esp_lcd_rgb_panel_event_data_t *e, void *u) {
  BaseType_t w = pdFALSE; xSemaphoreGiveFromISR(cuadroListo, &w); return w == pdTRUE;
}
void *barra316_iniciar(void) {
  spi_line_config_t line_config = {
    .cs_io_type = IO_TYPE_GPIO, .cs_gpio_num = 0,
    .scl_io_type = IO_TYPE_GPIO, .scl_gpio_num = 2,
    .sda_io_type = IO_TYPE_GPIO, .sda_gpio_num = 1,
    .io_expander = NULL,
  };
  esp_lcd_panel_io_3wire_spi_config_t io_config = ST7701_PANEL_IO_3WIRE_SPI_CONFIG(line_config, 0);
  esp_lcd_panel_io_handle_t io = NULL;
  if (esp_lcd_new_panel_io_3wire_spi(&io_config, &io) != ESP_OK) return NULL;
  esp_lcd_rgb_panel_config_t rgb = {0};
  rgb.clk_src = LCD_CLK_SRC_DEFAULT;
  rgb.psram_trans_align = 64;
  // con colchón (bounce buffer): sin él la imagen saltaba de arriba a abajo; con 10 filas (el ejemplo) al rato se corría
  // y quedaba el glitch. 41 filas: tiene que dividir las 820 (con 40 no arrancaba)
  rgb.bounce_buffer_size_px = 41 * 320;
  rgb.num_fbs = 2;   // dos memorias: se muestra una mientras se llena la otra (con una sola, la imagen saltaba)
  rgb.data_width = 16;
  rgb.bits_per_pixel = 16;
  rgb.de_gpio_num = 40; rgb.pclk_gpio_num = 41; rgb.vsync_gpio_num = 39; rgb.hsync_gpio_num = 38;
  rgb.flags.fb_in_psram = true;
  rgb.disp_gpio_num = -1;
  const int pines[16] = {21, 5, 45, 48, 47, 14, 13, 12, 11, 10, 9, 17, 46, 3, 8, 18};   // B0-B4, G0-G5, R0-R4 (como el ejemplo; la ruta naranja era el tráfico)
  for (int i = 0; i < 16; i++) rgb.data_gpio_nums[i] = pines[i];
  rgb.timings.pclk_hz = 16 * 1000 * 1000;   // el ejemplo usa 18: un poco más lento le deja más PSRAM al dibujo
  rgb.timings.h_res = 320; rgb.timings.v_res = 820;
  rgb.timings.hsync_back_porch = 30; rgb.timings.hsync_front_porch = 30; rgb.timings.hsync_pulse_width = 6;
  rgb.timings.vsync_back_porch = 20; rgb.timings.vsync_front_porch = 20; rgb.timings.vsync_pulse_width = 40;
  st7701_vendor_config_t vendor = {0};
  vendor.rgb_config = &rgb;
  vendor.init_cmds = lcd_init_cmds;
  vendor.init_cmds_size = sizeof(lcd_init_cmds) / sizeof(st7701_lcd_init_cmd_t);
  vendor.flags.mirror_by_cmd = 1;
  vendor.flags.enable_io_multiplex = 0;
  esp_lcd_panel_dev_config_t dev = {0};
  dev.reset_gpio_num = 16;
  dev.rgb_ele_order = LCD_RGB_ELEMENT_ORDER_RGB;
  dev.bits_per_pixel = 16;
  dev.vendor_config = &vendor;
  esp_lcd_panel_handle_t p = NULL;
  if (esp_lcd_new_panel_st7701(io, &dev, &p) != ESP_OK) return NULL;
  cuadroListo = xSemaphoreCreateBinary();
  esp_lcd_rgb_panel_event_callbacks_t cbs = {0}; cbs.on_bounce_frame_finish = fin_cuadro;
  esp_lcd_rgb_panel_register_event_callbacks(p, &cbs, NULL);
  if (esp_lcd_panel_reset(p) != ESP_OK || esp_lcd_panel_init(p) != ESP_OK) return NULL;
  return p;
}
void barra316_memorias(void *p, uint16_t **a, uint16_t **b) { void *x = NULL, *y = NULL; esp_lcd_rgb_panel_get_frame_buffer((esp_lcd_panel_handle_t)p, 2, &x, &y); *a = (uint16_t *)x; *b = (uint16_t *)y; }
// px es una de las dos memorias del panel: no se copia, solo se pasa a mostrar esa; se espera a que termine el cuadro
// para que la otra (la que se va a llenar) ya no se esté mostrando
void barra316_mandar(void *p, const uint16_t *px) {
  // lo escrito sigue en la caché: sin pasarlo a la PSRAM salían rayitas de la imagen anterior (en la flecha y el panel)
  esp_cache_msync((void *)px, 320 * 820 * 2, ESP_CACHE_MSYNC_FLAG_DIR_C2M | ESP_CACHE_MSYNC_FLAG_UNALIGNED);
  xSemaphoreTake(cuadroListo, 0);
  esp_lcd_panel_draw_bitmap((esp_lcd_panel_handle_t)p, 0, 0, 320, 820, px);
  // dos cuadros completos: el primero puede ser el que ya iba con la memoria vieja; tras el segundo esa ya no se lee
  // (con uno solo se veía doble, corrido de lado: se escribía en la que aún se mostraba)
  xSemaphoreTake(cuadroListo, pdMS_TO_TICKS(100));
  xSemaphoreTake(cuadroListo, pdMS_TO_TICKS(100));
  // si el dibujo le quitó PSRAM al panel, la imagen se corre unas filas y se queda así (arrancaba bien y luego quedaba
  // como una pantalla encima de otra): reiniciar la transmisión la vuelve a alinear desde el siguiente vsync
  esp_lcd_rgb_panel_restart((esp_lcd_panel_handle_t)p);
}
