package com.cubi.robot;

import android.content.Context;
import android.location.Address;
import android.location.Geocoder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

// Guarda el historial de Mi Carro (CubiHistorial) en el almacenamiento PRIVADO de la app: files/historial_carro.json.
// Ahí van los lugares y las coordenadas; nada de eso sale al registro (caja negra) ni al repositorio.
// Formato: {"v":1,"cap":58.3,"ult":{...},"abierto":{tramo}|null,"carga":{carga}|null,"tramos":[...],"cargas":[...]}
// Los tramos y cargas son planos y con claves cortas para que la pantalla de historial (días, semana/mes) los lea después.
final class CubiHistorialDisco {
    private static CubiHistorial h;
    private static long guardadoEn;

    private static File archivo(Context c) { return new File(c.getFilesDir(), "historial_carro.json"); }

    static synchronized CubiHistorial historial(Context c) {
        if (h == null) h = leer(c);
        return h;
    }

    // ---------- lo que llega del carro ----------
    static synchronized void conectar(Context c) { historial(c).conectar(); }
    static synchronized void metros(Context c, long t, double m, double la, double lo) { historial(c).metros(t, m, la, lo); despues(c, true); }
    static synchronized void lectura(Context c, long t, double bat) { historial(c).lectura(t, bat); despues(c, true); }
    static synchronized void tic(Context c) { historial(c).tic(System.currentTimeMillis()); despues(c, false); }

    // las notas van a la caja negra; si se cerró un tramo o una carga se guarda ya; si no, cada 30 s como mucho (y solo moviéndose o con lecturas)
    private static void despues(Context c, boolean periodico) {
        boolean cerro = !h.notas.isEmpty();
        for (String n : h.notas) CubiCarroDatos.registrar(c, n);
        h.notas.clear();
        long t = System.currentTimeMillis();
        if (cerro || periodico && t - guardadoEn > 30000) { escribir(c); guardadoEn = t; }
        if (cerro) nombrar(c);
    }

    // ---------- lo que leen las tarjetas ----------
    // {km, % gastado, kWh, km con % conocido} desde la medianoche de hoy
    static synchronized double[] hoy(Context c) {
        java.util.Calendar k = java.util.Calendar.getInstance();
        k.set(java.util.Calendar.HOUR_OF_DAY, 0); k.set(java.util.Calendar.MINUTE, 0); k.set(java.util.Calendar.SECOND, 0); k.set(java.util.Calendar.MILLISECOND, 0);
        return historial(c).resumen(k.getTimeInMillis());
    }
    static synchronized double consumoGeneral(Context c) { return historial(c).consumoGeneral(); }
    // la última batería que se vio: {%, cuándo (ms), capacidad kWh}; null si nunca hubo una lectura
    static synchronized double[] ultima(Context c) {
        CubiHistorial x = historial(c);
        return Double.isNaN(x.ultBat) || x.ultT <= 0 ? null : new double[]{x.ultBat, x.ultT, x.capacidad};
    }
    // copia de tramos y cargas para dibujar las listas sin tocar lo que sigue cambiando
    static synchronized List<CubiHistorial.Tramo> tramos(Context c) { return new ArrayList<>(historial(c).tramos); }
    static synchronized List<CubiHistorial.Carga> cargas(Context c) {   // las ya guardadas de menos de 3 % eran el % bailando: se quedan en el archivo pero no se muestran ni se cuentan
        List<CubiHistorial.Carga> r = new ArrayList<>(); for (CubiHistorial.Carga x : historial(c).cargas) if (x.bat1 - x.bat0 >= CubiHistorial.CARGA_MIN) r.add(x); return r; }
    static synchronized double kwh(Context c, double puntos) { return historial(c).kwh(puntos); }

    // el usuario cambia una carga entre casa (1), público (2) o que decida la app (0)
    static synchronized void cambiarTipo(Context c, CubiHistorial.Carga x, int tipo) { x.tipo = tipo; escribir(c); }
    static synchronized String lugarFrecuente(Context c) { return historial(c).lugarFrecuente(); }

    // ---------- recorridos que solo vio el rastreador ----------
    private static final long MAX_ATRAS = 14L * 86400000, TROZO = 86400000L;
    private static long revisadoEn;
    private static boolean llenando;

    // Pide al SinoTrack (solo lectura) el recorrido desde donde se quedó la última revisión hasta ahora y guarda como tramos
    // "sinCelular" lo que el celular no registró. Si algo falla, no avanza la marca y se reintenta la próxima vez.
    // Corre en el hilo que lo llama (hay que llamarlo fuera del hilo de la pantalla). Máximo una vez cada 3 min salvo "forzar".
    static void llenarHuecos(Context c, boolean forzar) {
        final Context app = c.getApplicationContext();
        long ahora = System.currentTimeMillis();
        synchronized (CubiHistorialDisco.class) {
            if (llenando || !forzar && ahora - revisadoEn < 3 * 60000) return;
            llenando = true; revisadoEn = ahora;
        }
        try {
            if (!SinoTrack.configurado(app)) return;
            SinoTrack.Posicion p = MiCarroWidget.guardada(app);
            if (p == null || p.equipo.isEmpty()) return;
            long desde;
            synchronized (CubiHistorialDisco.class) {
                desde = SinoTrack.prefs(app).getLong("sinoRevisadoHasta", 0);
                if (desde == 0) { for (CubiHistorial.Tramo x : historial(app).tramos) desde = Math.max(desde, x.t1); if (desde == 0) desde = ahora - 3 * 86400000L; }
            }
            desde = Math.max(desde, ahora - MAX_ATRAS);
            if (ahora - desde < 5 * 60000) return;
            java.util.ArrayList<double[]> pts = new java.util.ArrayList<>();
            for (long a = desde; a < ahora; a += TROZO) {                 // por días: el rastreador entrega un máximo de puntos por pedido
                SinoTrack.recorridoFallo.set(false);
                List<double[]> l = SinoTrack.recorrido(app, p.equipo, a / 1000, Math.min(a + TROZO, ahora) / 1000);
                if (SinoTrack.recorridoFallo.get()) return;                     // sin red o el servidor falló: se reintenta la próxima vez
                for (double[] q : l) if (!Double.isNaN(q[2])) pts.add(new double[]{q[0], q[1], q[2] > 1e12 ? q[2] : q[2] * 1000});
            }
            pts.sort((x, y) -> Double.compare(x[2], y[2]));
            long[] enCurso = new long[1];
            List<CubiHistorial.Tramo> viajes = CubiHistorial.viajesDe(pts, ahora, enCurso);
            synchronized (CubiHistorialDisco.class) {
                CubiHistorial hh = historial(app);
                hh.tic(ahora);                            // un tramo abierto de hace horas tapaba (y perdía) los viajes del rastreador
                hh.agregarSino(viajes);
                hh.repartirBateria();
                SinoTrack.prefs(app).edit().putLong("sinoRevisadoHasta", enCurso[0] > 0 ? enCurso[0] : ahora).apply();
                despues(app, false);                      // si entraron viajes: caja negra y nombres de lugares
                escribir(app);                            // el % repartido puede cambiar aunque no entre nada nuevo
            }
        } catch (Throwable e) {
            android.util.Log.w("CubiHistorial", "recorridos del rastreador", e);
        } finally { synchronized (CubiHistorialDisco.class) { llenando = false; } }
    }
    // lo mismo en un hilo aparte
    static void llenarHuecosAparte(Context c) { final Context app = c.getApplicationContext(); new Thread(() -> llenarHuecos(app, false)).start(); }

    // ---------- lugares: nombre corto con el buscador de direcciones del celular (sin señal queda "" y se muestra "—") ----------
    private static boolean nombrando;
    private static void nombrar(Context c) {
        if (nombrando) return;
        nombrando = true;
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            try {
                boolean cambio = false;
                while (true) {
                    CubiHistorial.Tramo tr = null; CubiHistorial.Carga ca = null; boolean salida = false; double la, lo;
                    synchronized (CubiHistorialDisco.class) {
                        for (CubiHistorial.Tramo x : h.tramos) {
                            if (x.de.isEmpty() && !Double.isNaN(x.la0)) { tr = x; salida = true; break; }
                            if (x.a.isEmpty() && !Double.isNaN(x.la1)) { tr = x; break; }
                        }
                        if (tr == null) for (CubiHistorial.Carga x : h.cargas) if (x.lugar.isEmpty() && !Double.isNaN(x.la)) { ca = x; break; }
                        if (tr == null && ca == null) break;
                        la = tr != null ? (salida ? tr.la0 : tr.la1) : ca.la; lo = tr != null ? (salida ? tr.lo0 : tr.lo1) : ca.lo;
                    }
                    String n = lugar(app, la, lo, tr != null);
                    if (n == null) break;                      // sin señal: se intenta en otra ocasión
                    synchronized (CubiHistorialDisco.class) {
                        if (tr != null) { if (salida) tr.de = n; else tr.a = n; } else ca.lugar = n;
                    }
                    cambio = true;
                }
                if (cambio) synchronized (CubiHistorialDisco.class) { escribir(app); }
            } catch (Throwable ignored) {
            } finally { nombrando = false; }
        }).start();
    }
    // null = no se pudo (sin señal); "-" = se pudo pero no tiene nombre
    private static String lugar(Context c, double la, double lo, boolean conBarrio) {
        try {
            List<Address> as = new Geocoder(c, new Locale("es")).getFromLocation(la, lo, 1);
            if (as == null) return null;
            if (as.isEmpty()) return "-";
            Address a = as.get(0);
            String n = a.getLocality() != null ? a.getLocality() : a.getSubAdminArea() != null ? a.getSubAdminArea() : a.getAdminArea();
            if (n == null) return "-";
            String b = a.getSubLocality() != null ? a.getSubLocality() : a.getThoroughfare();   // el barrio (o la calle) sirve cuando salida y llegada son de la misma ciudad
            return conBarrio && b != null && !b.isEmpty() && b.length() <= 28 && !n.equals("-") ? n + "|" + b : n;   // "Ciudad|Barrio"; MiCarroActivity.corto() decide cuál mostrar
        } catch (Throwable e) { return null; }
    }

    // ---------- el archivo ----------
    private static double d(JSONObject o, String k) { return o.isNull(k) ? Double.NaN : o.optDouble(k, Double.NaN); }
    private static void p(JSONObject o, String k, double v) throws Exception { if (!Double.isNaN(v)) o.put(k, v); }   // NaN no cabe en JSON: se omite

    private static JSONObject aJson(CubiHistorial.Tramo x) throws Exception {
        JSONObject o = new JSONObject().put("t0", x.t0).put("t1", x.t1).put("km", x.km).put("de", x.de).put("a", x.a).put("aprox", x.aprox);
        if (x.sinCelular) o.put("sc", true);
        p(o, "b0", x.bat0); p(o, "b1", x.bat1); p(o, "la0", x.la0); p(o, "lo0", x.lo0); p(o, "la1", x.la1); p(o, "lo1", x.lo1);
        return o;
    }
    private static CubiHistorial.Tramo tramo(JSONObject o) {
        CubiHistorial.Tramo x = new CubiHistorial.Tramo();
        x.t0 = o.optLong("t0"); x.t1 = o.optLong("t1"); x.km = o.optDouble("km", 0); x.de = o.optString("de"); x.a = o.optString("a"); x.aprox = o.optBoolean("aprox"); x.sinCelular = o.optBoolean("sc");
        x.bat0 = d(o, "b0"); x.bat1 = d(o, "b1"); x.la0 = d(o, "la0"); x.lo0 = d(o, "lo0"); x.la1 = d(o, "la1"); x.lo1 = d(o, "lo1");
        return x;
    }
    private static JSONObject aJson(CubiHistorial.Carga x) throws Exception {
        JSONObject o = new JSONObject().put("t0", x.t0).put("t1", x.t1).put("b0", x.bat0).put("b1", x.bat1).put("lugar", x.lugar).put("aprox", x.aprox);
        if (x.tipo != 0) o.put("tipo", x.tipo);
        p(o, "kw", x.kw); p(o, "la", x.la); p(o, "lo", x.lo);
        return o;
    }
    private static CubiHistorial.Carga carga(JSONObject o) {
        CubiHistorial.Carga x = new CubiHistorial.Carga();
        x.t0 = o.optLong("t0"); x.t1 = o.optLong("t1"); x.bat0 = o.optDouble("b0", 0); x.bat1 = o.optDouble("b1", 0); x.lugar = o.optString("lugar"); x.aprox = o.optBoolean("aprox"); x.tipo = o.optInt("tipo");
        x.kw = d(o, "kw"); x.la = d(o, "la"); x.lo = d(o, "lo");
        return x;
    }

    private static void escribir(Context c) {
        try {
            JSONArray ts = new JSONArray(), cs = new JSONArray();
            for (CubiHistorial.Tramo x : h.tramos) ts.put(aJson(x));
            for (CubiHistorial.Carga x : h.cargas) cs.put(aJson(x));
            JSONObject ult = new JSONObject().put("t", h.ultT).put("mov", h.ultMov).put("sube", h.ultSube).put("cb", h.cargaBatPrimera).put("ct", h.cargaTPrimera);
            p(ult, "bat", h.ultBat); p(ult, "la", h.laUlt); p(ult, "lo", h.loUlt);
            JSONObject o = new JSONObject().put("v", 1).put("cap", h.capacidad).put("ult", ult).put("tramos", ts).put("cargas", cs);
            if (h.abierto != null) o.put("abierto", aJson(h.abierto));
            if (h.carga != null) o.put("carga", aJson(h.carga));
            File f = archivo(c), tmp = new File(f.getPath() + ".tmp");
            try (java.io.FileOutputStream w = new java.io.FileOutputStream(tmp)) { w.write(o.toString().getBytes("UTF-8")); }
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f); }
        } catch (Throwable e) { android.util.Log.w("CubiHistorial", "no pude guardar", e); }
    }

    private static CubiHistorial leer(Context c) {
        CubiHistorial r = new CubiHistorial();
        try {
            File f = archivo(c);
            if (!f.exists()) return r;
            byte[] b = new byte[(int) f.length()];
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) { int n = 0; while (n < b.length) { int k = in.read(b, n, b.length - n); if (k < 0) break; n += k; } }
            JSONObject o = new JSONObject(new String(b, "UTF-8"));
            r.capacidad = o.optDouble("cap", 58.3);
            JSONArray ts = o.optJSONArray("tramos"), cs = o.optJSONArray("cargas");
            for (int i = 0; ts != null && i < ts.length(); i++) r.tramos.add(tramo(ts.getJSONObject(i)));
            for (int i = 0; cs != null && i < cs.length(); i++) r.cargas.add(carga(cs.getJSONObject(i)));
            if (o.optJSONObject("abierto") != null) r.abierto = tramo(o.getJSONObject("abierto"));
            if (o.optJSONObject("carga") != null) r.carga = carga(o.getJSONObject("carga"));
            JSONObject u = o.optJSONObject("ult");
            if (u != null) { r.ultBat = d(u, "bat"); r.laUlt = d(u, "la"); r.loUlt = d(u, "lo"); r.ultT = u.optLong("t"); r.ultMov = u.optLong("mov"); r.ultSube = u.optLong("sube"); r.cargaBatPrimera = u.optDouble("cb", 0); r.cargaTPrimera = u.optLong("ct"); }
        } catch (Throwable e) {
            android.util.Log.w("CubiHistorial", "archivo ilegible, se guarda copia y se empieza de cero", e);
            try { File f = archivo(c); f.renameTo(new File(f.getPath() + ".malo")); } catch (Throwable ignored) { }
            return new CubiHistorial();
        }
        return r;
    }
}
