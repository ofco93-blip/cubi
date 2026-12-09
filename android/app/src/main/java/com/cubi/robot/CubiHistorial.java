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
    static final double CARGA_APROX_MIN = 3;           // al volver a conectar, un salto de 3 % o más es una carga que no se vio
    static final double CARGA_MIN = 3;                 // una carga vista en vivo de menos de 3 % (o de menos de 5 min) es ruido: el % baila un punto y no se guarda
    static final double TRAMO_MIN_KM = 0.2;            // un tramo de menos de esto es el GPS bailando y no se guarda
    static final int MAX = 2000;                       // tramos (y cargas) que se recuerdan

    static final class Tramo {
        long t0, t1;
        double bat0 = Double.NaN, bat1 = Double.NaN, km;
        double la0 = Double.NaN, lo0 = Double.NaN, la1 = Double.NaN, lo1 = Double.NaN;   // solo en el archivo privado
        String de = "", a = "";                                                          // lugar de salida y de llegada
        boolean aprox;
        boolean sinCelular;                                                              // lo contó el rastreador SinoTrack, no el celular
        boolean conPorcentaje() { return !Double.isNaN(bat0) && !Double.isNaN(bat1); }
        double pct() { return conPorcentaje() ? bat0 - bat1 : Double.NaN; }
        // km/h promedio del tramo (de la salida a la última vez que se movió)
        double velProm() { long ms = t1 - t0; return ms > 0 ? km / (ms / 3600000.0) : Double.NaN; }
    }
    static final class Carga {
        long t0, t1;
        double bat0, bat1, kw = Double.NaN;      // kw: NaN si no se midió en vivo
        double la = Double.NaN, lo = Double.NaN;
        String lugar = "";
        boolean aprox;
        int tipo;                                // 0 = que decida la app, 1 = casa, 2 = cargador público (lo escoge el usuario)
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
        boolean sube = !Double.isNaN(ultBat) && d > 0 && quieto, cerro = false;
        if (sube && sesionNueva && carga == null) {                        // volvió a conectar y hay más batería: se cargó sin que se viera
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
        } else if (carga != null && d < 0) { cerrarCarga(); cerro = true; }
        if (abierto != null && carga == null && !sube && !cerro) abierto.bat1 = bat;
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
        if (c == null || c.bat1 - c.bat0 < CARGA_MIN || c.t1 - c.t0 < 300000) return;
        cerrarTramo();                                    // una carga de verdad corta el tramo (si fue ruido, el tramo sigue)
        guardar(c);
    }
    private void guardar(Carga c) {
        cargas.add(c); if (cargas.size() > MAX) cargas.remove(0);
        long min = c.aprox ? 0 : (c.t1 - c.t0) / 60000;
        notas.add(String.format(Locale.US, "CARGA +%.0f%% %skWh %s%s", c.bat1 - c.bat0, num(kwh(c.bat1 - c.bat0)), c.aprox ? "" : min + "min", c.aprox ? "aprox" : ""));
    }

    // ---------- recorridos que solo vio el rastreador (el celular no estaba con el carro) ----------
    static final double SINO_PASO_M = 30;              // menos que esto entre dos puntos del rastreador es GPS bailando, no movimiento

    // Corta los puntos del rastreador {lat, lon, hora ms} (en orden) en viajes con la misma regla del celular: parado más de
    // PARADO_MS = viaje nuevo, menos de TRAMO_MIN_KM = se descarta. Un viaje que sigue en curso a la hora "hasta" no se devuelve:
    // su inicio queda en enCurso[0] (0 si no hay), para volver a pedirlo desde ahí.
    static List<Tramo> viajesDe(List<double[]> pts, long hasta, long[] enCurso) {
        List<Tramo> r = new ArrayList<>(); enCurso[0] = 0;
        Tramo cur = null; double[] prev = null, ult = null;
        for (double[] punto : pts) {
            double[] p = punto; long t = (long) p[2];
            if (cur != null && t - (long) ult[2] > PARADO_MS) { if (cur.km >= TRAMO_MIN_KM) r.add(cur); cur = null; }
            if (prev != null) {
                double d = CubiRadares.metros(prev[0], prev[1], p[0], p[1]);
                if (d >= 5000 && t - (long) prev[2] <= PARADO_MS) continue;   // un brinco así es señal mala: ese punto no existe
                // en trancón cada paso es de pocos metros: se mide desde el último punto que sí contó, no desde el anterior
                if (d < SINO_PASO_M) p = new double[]{prev[0], prev[1], p[2]};
                else {
                    if (cur == null) {
                        boolean salto = t - (long) prev[2] > PARADO_MS;   // el rastreador calló: no se sabe cuándo salió, se parte de este punto
                        double[] q = salto ? p : prev;
                        cur = new Tramo(); cur.sinCelular = true; cur.aprox = true; cur.t0 = (long) q[2]; cur.la0 = q[0]; cur.lo0 = q[1];
                        if (salto) d = 0;
                    }
                    if (d < 5000) cur.km += d / 1000;               // un brinco de más de 5 km es señal mala
                    cur.t1 = t; cur.la1 = p[0]; cur.lo1 = p[1]; ult = p;
                }
            }
            prev = p;
        }
        if (cur != null) { if (hasta - (long) ult[2] > PARADO_MS) { if (cur.km >= TRAMO_MIN_KM) r.add(cur); } else enCurso[0] = cur.t0; }
        return r;
    }

    // Mete los viajes del rastreador. El que se cruza en el tiempo con un tramo del celular (o con uno ya metido) se descarta:
    // gana el del celular. Devuelve cuántos entraron.
    int agregarSino(List<Tramo> l) {
        int n = 0;
        for (Tramo x : l) {
            boolean cruza = abierto != null && x.t1 >= abierto.t0;
            for (Tramo y : tramos) if (x.t0 <= y.t1 && x.t1 >= y.t0) { cruza = true; break; }
            if (cruza) continue;
            tramos.add(x); n++;
            notas.add("SINO_TRAMO " + num(x.km) + "km aprox");
        }
        if (n > 0) { tramos.sort((a, b) -> Long.compare(a.t0, b.t0)); while (tramos.size() > MAX) tramos.remove(0); }
        return n;
    }

    // El % de los tramos del rastreador: entre el último % que vio el celular antes y el primero después, la diferencia se
    // reparte entre los viajes de ese hueco en proporción a sus km. Si no hay % de los dos lados o no bajó, quedan sin %.
    // Se rehace completo cada vez (es barato) para que un dato nuevo del celular mejore los de antes.
    void repartirBateria() {
        List<double[]> ob = new ArrayList<>();
        for (Tramo x : tramos) if (!x.sinCelular) { if (!Double.isNaN(x.bat0)) ob.add(new double[]{x.t0, x.bat0}); if (!Double.isNaN(x.bat1)) ob.add(new double[]{x.t1, x.bat1}); }
        for (Carga c : cargas) { ob.add(new double[]{c.t0, c.bat0}); ob.add(new double[]{c.t1, c.bat1}); }
        if (abierto != null && !Double.isNaN(abierto.bat0)) ob.add(new double[]{abierto.t0, abierto.bat0});
        if (!Double.isNaN(ultBat) && ultT > 0) ob.add(new double[]{ultT, ultBat});
        ob.sort((a, b) -> Double.compare(a[0], b[0]));
        java.util.LinkedHashMap<String, List<Tramo>> grupos = new java.util.LinkedHashMap<>();
        for (Tramo x : tramos) {
            if (!x.sinCelular) continue;
            x.bat0 = Double.NaN; x.bat1 = Double.NaN;
            int a = -1, b = -1;
            for (int i = 0; i < ob.size(); i++) { if (ob.get(i)[0] <= x.t0) a = i; if (b < 0 && ob.get(i)[0] >= x.t1) b = i; }
            if (a < 0 || b < 0) continue;
            String k = a + ":" + b;
            if (!grupos.containsKey(k)) grupos.put(k, new ArrayList<>());
            grupos.get(k).add(x);
        }
        for (java.util.Map.Entry<String, List<Tramo>> e : grupos.entrySet()) {
            String[] ab = e.getKey().split(":");
            double b0 = ob.get(Integer.parseInt(ab[0]))[1], bajo = b0 - ob.get(Integer.parseInt(ab[1]))[1], total = 0, usado = 0;
            if (bajo <= 0) continue;
            for (Tramo x : e.getValue()) total += x.km;
            for (Tramo x : e.getValue()) { x.bat0 = b0 - bajo * usado / total; usado += x.km; x.bat1 = b0 - bajo * usado / total; }
        }
    }

    // ---------- casa o cargador público ----------
    // el lugar donde más veces se ha cargado ("" si no hay nombres todavía)
    String lugarFrecuente() {
        java.util.HashMap<String, Integer> n = new java.util.HashMap<>();
        String mejor = ""; int max = 0;
        for (Carga c : cargas) if (!c.lugar.isEmpty() && !c.lugar.equals("-")) { int v = n.containsKey(c.lugar) ? n.get(c.lugar) + 1 : 1; n.put(c.lugar, v); if (v > max) { max = v; mejor = c.lugar; } }
        return mejor;
    }
    // lo que escogió el usuario; si no, "casa" cuando el lugar es el más frecuente de las cargas
    static boolean esCasa(Carga c, String frecuente) { return c.tipo == 1 || c.tipo == 0 && !frecuente.isEmpty() && c.lugar.equals(frecuente); }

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
    // kWh/100 km del tramo o del resumen; NaN si no hay base. La batería llega en % enteros (1 % ≈ 0,6 kWh): con 2 km
    // un solo punto daba ~30 kWh/100 km y dos ~58 (salía 53,8). Con 15 km el error de un punto queda en ~4.
    static double consumo(double kwh, double km) { return km >= 15 ? kwh / km * 100 : Double.NaN; }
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
        // recorridos del rastreador: dos viajes separados por 30 min parado, entre dos tramos del celular (90 -> 80 y 70 -> 65)
        CubiHistorial g = new CubiHistorial(); long B = 1_000_000_000_000L;
        Tramo a = new Tramo(); a.t0 = B; a.t1 = B + 600000; a.bat0 = 90; a.bat1 = 80; g.tramos.add(a);
        Tramo z = new Tramo(); z.t0 = B + 20 * 3600000L; z.t1 = z.t0 + 600000; z.bat0 = 70; z.bat1 = 65; g.tramos.add(z);
        List<double[]> pts = new ArrayList<>(); long u = B + 3600000L;
        for (int i = 0; i <= 10; i++) pts.add(new double[]{4, -74 + i * 0.001, u + i * 60000});                          // ~1,1 km
        pts.add(new double[]{4, -74 + 0.010, u + 40 * 60000});                                                            // parado 30 min
        for (int i = 1; i <= 30; i++) pts.add(new double[]{4, -74 + 0.010 + i * 0.001, u + 40 * 60000 + i * 60000});     // ~3,3 km
        long[] ec = new long[1];
        List<Tramo> vs = viajesDe(pts, u + 5 * 3600000L, ec);
        if (vs.size() != 2 || ec[0] != 0) return "viajes del rastreador: " + vs.size();
        if (Math.abs(vs.get(0).km - 1.11) > 0.05 || Math.abs(vs.get(1).km - 3.34) > 0.1) return "km del rastreador " + vs.get(0).km + " y " + vs.get(1).km;
        if (viajesDe(pts, u + 71 * 60000, ec).size() != 1 || ec[0] == 0) return "el viaje en curso no se dejó fuera";
        List<double[]> lento = new ArrayList<>();                                                                         // trancón: 25 m cada 10 s, con un punto loco en (0, 0)
        for (int i = 0; i <= 200; i++) lento.add(i == 100 ? new double[]{0, 0, u + i * 10000} : new double[]{4 + i * 25 / 111320.0, -74, u + i * 10000});
        List<Tramo> tl = viajesDe(lento, u + 5 * 3600000L, ec);
        if (tl.size() != 1 || Math.abs(tl.get(0).km - 5) > 0.1 || tl.get(0).la1 < 4) return "trancón del rastreador: " + tl.size();
        List<Tramo> cruzado = new ArrayList<>(); Tramo q = new Tramo(); q.t0 = B + 300000; q.t1 = B + 400000; q.km = 1; cruzado.add(q);
        if (g.agregarSino(cruzado) != 0) return "no ganó el tramo del celular";
        if (g.agregarSino(vs) != 2) return "no entraron los viajes del rastreador";
        g.repartirBateria();
        Tramo s1 = null, s2 = null; for (Tramo t2 : g.tramos) if (t2.sinCelular) { if (s1 == null) s1 = t2; else s2 = t2; }
        double fr = s1.km / (s1.km + s2.km);
        if (Math.abs(s1.bat0 - 80) > 0.001 || Math.abs(s1.bat1 - (80 - 10 * fr)) > 0.01 || Math.abs(s2.bat1 - 70) > 0.001) return "% del rastreador " + s1.bat0 + " " + s1.bat1 + " " + s2.bat1;
        return "ok";
    }

    public static void main(String[] a) { System.out.println(autoprueba()); }
}
