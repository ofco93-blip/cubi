package com.cubi.robot;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

// El historial de Mi Carro: tramos de viaje y cargas, sin nada de Android adentro (se guarda en CubiHistorialDisco).
// Entran tres cosas: los metros del GPS (metros), el % de batería que dice el carro (lectura) y el paso del tiempo (tic).
// Un tramo se corta cuando el carro queda parado más de PARADO_MS o cuando empieza una carga; una carga es un % que sube
// con el carro quieto. Los lugares y coordenadas viven solo en el archivo privado del celular; las líneas de la caja
// negra (notas) salen sin ellos.
final class CubiHistorial {
    static final long PARADO_MS = 20 * 60 * 1000;      // parado más de esto = se acabó el tramo
    static final long QUIETO_MS = 60 * 1000;           // sin moverse este rato, un % que sube ya es carga y no frenada regenerativa
    static final long CARGA_FIN_MS = 20 * 60 * 1000;   // sin subir el % este rato, se acabó la carga (con 2,3 kW sube 1 % cada ~15 min)
    static final double CARGA_APROX_MIN = 2;           // al volver a conectar, un salto de 2 % o más es una carga que no se vio
    static final double CARGA_MIN = 1;                 // una carga vista en vivo de menos de 1 % es ruido y no se guarda
    static final double TRAMO_MIN_KM = 0.2;            // un tramo de menos de esto es el GPS bailando y no se guarda
    static final int MAX = 2000;                       // tramos (y cargas) que se recuerdan

    static final class Tramo {
        long t0, t1;
        double bat0 = Double.NaN, bat1 = Double.NaN, km;
        double la0 = Double.NaN, lo0 = Double.NaN, la1 = Double.NaN, lo1 = Double.NaN;   // solo en el archivo privado
        String de = "", a = "";                                                          // lugar de salida y de llegada
        boolean aprox;
        boolean conPorcentaje() { return !Double.isNaN(bat0) && !Double.isNaN(bat1); }
        double pct() { return conPorcentaje() ? bat0 - bat1 : Double.NaN; }
    }
    static final class Carga {
        long t0, t1;
        double bat0, bat1, kw = Double.NaN;      // kw: NaN si no se midió en vivo
        double la = Double.NaN, lo = Double.NaN;
        String lugar = "";
        boolean aprox;
    }

    double capacidad = 58.3;                     // kWh
    final List<Tramo> tramos = new ArrayList<>();
    final List<Carga> cargas = new ArrayList<>();
    Tramo abierto; Carga carga;                  // lo que está pasando ahora (null = nada)
    double ultBat = Double.NaN, laUlt = Double.NaN, loUlt = Double.NaN;   // laUlt/loUlt: donde se movió por última vez (dónde quedó parado)
    long ultT, ultMov, ultSube;
    boolean sesionNueva = true;                  // aún no llega ninguna lectura de esta conexión con el carro
    double cargaBatPrimera; long cargaTPrimera;
    final List<String> notas = new ArrayList<>();   // líneas para la caja negra, sin lugares ni coordenadas

    double kwh(double puntos) { return puntos * capacidad / 100; }
    static String num(double v) { return String.format(Locale.US, "%.1f", v); }

    void conectar() { sesionNueva = true; }

    // el carro se movió m metros (GPS) en (la, lo) a las t
    void metros(long t, double m, double la, double lo) {
        tic(t);
        if (carga != null) cerrarCarga();
        if (abierto == null) {
            abierto = new Tramo(); abierto.t0 = t; abierto.bat0 = ultBat; abierto.bat1 = ultBat;
            abierto.aprox = Double.isNaN(ultBat) || sesionNueva;   // el % que se tiene puede ser viejo: no se vio al salir
            abierto.la0 = la; abierto.lo0 = lo;
        }
        abierto.km += m / 1000; abierto.t1 = t; abierto.la1 = la; abierto.lo1 = lo;
        ultMov = t; laUlt = la; loUlt = lo;
    }

    // el % de batería (puede traer decimales) a las t
    void lectura(long t, double bat) {
        tic(t);
        boolean quieto = t - ultMov > QUIETO_MS;
        double d = bat - ultBat;
        boolean sube = !Double.isNaN(ultBat) && d > 0 && quieto;
        if (sube && sesionNueva) {                        // volvió a conectar y hay más batería: se cargó sin que se viera
            if (d >= CARGA_APROX_MIN) {
                cerrarTramo();
                Carga c = new Carga(); c.t0 = ultT; c.t1 = t; c.bat0 = ultBat; c.bat1 = bat; c.aprox = true; c.la = laUlt; c.lo = loUlt;
                guardar(c);
            }
        } else if (sube) {                                // carga en vivo
            if (carga == null) {
                carga = new Carga(); carga.t0 = t; carga.bat0 = ultBat; carga.bat1 = bat; carga.la = laUlt; carga.lo = loUlt;
                cargaBatPrimera = bat; cargaTPrimera = t;
            }
            carga.bat1 = bat; carga.t1 = t; ultSube = t;
            if (t - cargaTPrimera >= 60000 && bat > cargaBatPrimera) carga.kw = kwh(bat - cargaBatPrimera) / ((t - cargaTPrimera) / 3600000.0);
        } else if (carga != null && d < 0) cerrarCarga();
        if (abierto != null && carga == null && !sube) abierto.bat1 = bat;
        if (abierto != null && Double.isNaN(abierto.bat0)) { abierto.bat0 = bat; abierto.aprox = true; }
        ultBat = bat; ultT = t; sesionNueva = false;
    }

    // el reloj avanza: se cierra lo que ya se acabó
    void tic(long t) {
        if (abierto != null && t - ultMov > PARADO_MS) cerrarTramo();
        if (carga != null && t - ultSube > CARGA_FIN_MS) cerrarCarga();
    }

    // el tramo abierto termina donde se movió por última vez
    void cerrarTramo() {
        Tramo x = abierto; abierto = null;
        if (x == null || x.km < TRAMO_MIN_KM) return;
        if (!x.conPorcentaje()) x.aprox = true;
        tramos.add(x); if (tramos.size() > MAX) tramos.remove(0);
        notas.add("TRAMO " + num(x.km) + "km " + (x.conPorcentaje() ? String.format(Locale.US, "-%.0f%% %skWh", x.pct(), num(kwh(x.pct()))) : "sin %") + (x.aprox ? " aprox" : ""));
    }
    void cerrarCarga() {
        Carga c = carga; carga = null;
        if (c == null || c.bat1 - c.bat0 < CARGA_MIN) return;
        cerrarTramo();                                    // una carga de verdad corta el tramo (si fue ruido, el tramo sigue)
        guardar(c);
    }
    private void guardar(Carga c) {
        cargas.add(c); if (cargas.size() > MAX) cargas.remove(0);
        long min = c.aprox ? 0 : (c.t1 - c.t0) / 60000;
        notas.add(String.format(Locale.US, "CARGA +%.0f%% %skWh %s%s", c.bat1 - c.bat0, num(kwh(c.bat1 - c.bat0)), c.aprox ? "" : min + "min", c.aprox ? "aprox" : ""));
    }

    // ---------- cuentas para las tarjetas ----------
    // {km, % gastado, kWh, km con % conocido} de los tramos que terminan desde "desde" (ms), contando el que va en curso
    double[] resumen(long desde) {
        double km = 0, pct = 0, kmP = 0;
        List<Tramo> l = new ArrayList<>();
        for (Tramo x : tramos) if (x.t1 >= desde) l.add(x);
        if (abierto != null && abierto.t1 >= desde) l.add(abierto);
        for (Tramo x : l) { km += x.km; if (x.conPorcentaje() && !x.aprox) { pct += x.pct(); kmP += x.km; } }
        return new double[]{km, pct, kwh(pct), kmP};
    }
    // kWh/100 km del tramo o del resumen; NaN si no hay base (los primeros km saltan mucho)
    static double consumo(double kwh, double km) { return km >= 2 ? kwh / km * 100 : Double.NaN; }
    // el promedio de todo el historial
    double consumoGeneral() { double[] r = resumen(0); return consumo(r[2], r[3]); }

    // Comprobación mínima: un viaje, una parada larga, otro viaje, una carga en vivo y un salto visto al reconectar.
    // Devuelve "ok" o qué falló.
    static String autoprueba() {
        CubiHistorial h = new CubiHistorial();
        long t = 1_000_000;
        h.conectar(); h.lectura(t, 80);
        for (int i = 0; i < 100; i++) { t += 6000; h.metros(t, 100, 1, 1); if (i == 49) h.lectura(t, 78); }   // 10 km, baja 2 puntos
        h.lectura(t, 76);
        t += 5 * 60000; h.tic(t);
        if (h.abierto == null || !h.tramos.isEmpty()) return "cortó el tramo a los 5 min parado";
        t += 16 * 60000; h.tic(t);
        if (h.abierto != null || h.tramos.size() != 1) return "no cortó el tramo a los 20 min parado";
        Tramo x = h.tramos.get(0);
        if (Math.abs(x.km - 10) > 0.01 || x.bat0 != 80 || x.bat1 != 76 || x.aprox) return "tramo mal: " + x.km + " km " + x.bat0 + "->" + x.bat1 + " aprox=" + x.aprox;
        if (Math.abs(h.kwh(x.pct()) - 2.332) > 0.01) return "kWh del tramo " + h.kwh(x.pct());
        for (int i = 0; i < 6; i++) { t += 7 * 60000; h.lectura(t, 76 + i + 1); }   // carga: sube 1 % cada 7 min (~4,9 kW)
        if (h.carga == null || h.carga.kw < 4 || h.carga.kw > 6) return "carga en vivo: " + h.carga;
        t += 60000; h.metros(t, 100, 1, 1);                                             // arranca: la carga se cierra y empieza otro tramo
        if (h.cargas.size() != 1 || h.cargas.get(0).bat1 != 82 || h.abierto == null) return "no cerró la carga al arrancar";
        h.conectar(); t += 60 * 60000; h.lectura(t, 95);                              // otra conexión: de 82 a 95 sin verse
        if (h.cargas.size() != 2 || !h.cargas.get(1).aprox) return "no registró la carga aproximada";
        if (h.abierto != null) return "la carga no cortó el tramo";
        return "ok";
    }

    public static void main(String[] a) { System.out.println(autoprueba()); }
}
