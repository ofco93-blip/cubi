# Convierte los clips verticales con fondo transparente (RGBA, 181 cuadros a 30 fps) al formato de la app:
#   assets/<gata>/<clip>/NN.jpg  (color, sin fondo: lo transparente se rellena para que no sangre al borde)
#   assets/<gata>/<clip>/mNN.jpg (silueta, mitad de tamaño: blanco donde está la gata)
# Uso: python convertir_clips.py <carpeta con zelda_mareo, charlotte_susto, ...> <carpeta assets>
# Se recorta a la unión de la gata en todos los cuadros; el último renglón es la línea de reposo (donde apoyan las patas,
# igual que el fondo de los clips que ya había) y el centro de la gata en reposo queda donde queda en los demás clips.
import sys, os, glob
import numpy as np, cv2

ENTRADA, ASSETS = sys.argv[1], sys.argv[2]
PISO = {"zelda": 1247, "charlotte": 1240}      # fila donde terminan las patas en reposo
CENTRO = {"zelda": 471, "charlotte": 542}      # x donde queda el centro de la gata en reposo (el de sus clips quieta/bache)
ALTO_MAX = 960                                 # más arriba de esto ya no cabe en pantalla
N, CALIDAD = 144, 80                           # 144 cuadros a 24 por segundo (6 s, como el bache); el primero y el último son la pose de reposo


def rellenar(rgb, a):
    """Lo transparente toma el color de lo más cercano (unos 10 px) y luego gris: así la silueta no deja halos."""
    conoce = (a > 0).astype(np.float32)
    col = rgb.astype(np.float32) * conoce[..., None]
    for _ in range(10):
        s = cv2.blur(col, (3, 3)); k = cv2.blur(conoce, (3, 3))
        nuevo = (k > 0) & (conoce == 0)
        col[nuevo] = s[nuevo] / k[nuevo][:, None]; conoce[nuevo] = 1
    col[conoce == 0] = 128
    return np.clip(col, 0, 255).astype(np.uint8)


for carpeta in sorted(glob.glob(os.path.join(ENTRADA, "*_*"))):
    gata, clip = os.path.basename(carpeta).split("_", 1)
    if gata not in PISO: continue
    cuadros = sorted(glob.glob(os.path.join(carpeta, "*.png")))
    elegidos = [cuadros[round(i * (len(cuadros) - 1) / (N - 1))] for i in range(N)]
    imgs = [cv2.imread(f, cv2.IMREAD_UNCHANGED) for f in elegidos]
    x0 = y0 = 10 ** 9; x1 = -1
    for im in imgs:
        ys, xs = np.where(im[:, :, 3] > 8)
        x0 = min(x0, xs.min()); x1 = max(x1, xs.max()); y0 = min(y0, ys.min())
    ys, xs = np.where(imgs[0][:, :, 3] > 8)
    cx = (xs.min() + xs.max()) // 2                              # centro de la gata en reposo (primer cuadro)
    izq = cx - CENTRO[gata]                                      # puede ser negativo: se rellena de transparente
    ancho = x1 + 1 - izq; ancho += ancho % 2
    fondo = PISO[gata] + 1
    arriba = max(y0 - 6, fondo - ALTO_MAX); arriba -= (fondo - arriba) % 2
    salida = os.path.join(ASSETS, gata, clip); os.makedirs(salida, exist_ok=True)
    peso = 0
    for i, im in enumerate(imgs, 1):
        lienzo = np.zeros((fondo - arriba, ancho, 4), np.uint8)
        a0, a1 = max(izq, 0), min(izq + ancho, im.shape[1])
        lienzo[:, a0 - izq:a1 - izq] = im[arriba:fondo, a0:a1]
        rgb = rellenar(lienzo[:, :, :3], lienzo[:, :, 3])
        mask = cv2.resize(lienzo[:, :, 3], (ancho // 2, (fondo - arriba) // 2), interpolation=cv2.INTER_AREA)
        for nombre, dato in (("%02d.jpg" % i, rgb), ("m%02d.jpg" % i, mask)):
            ruta = os.path.join(salida, nombre)
            cv2.imwrite(ruta, dato, [cv2.IMWRITE_JPEG_QUALITY, CALIDAD]); peso += os.path.getsize(ruta)
    print(gata, clip, "%dx%d" % (ancho, fondo - arriba), N, "cuadros", round(peso / 1e6, 1), "MB")
