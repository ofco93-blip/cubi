package com.cubi.robot;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

// Lo que el usuario escribe en Mi Carro y que se guarda solo en las preferencias privadas del celular ("cubi"):
// los contadores (A, B y los que cree), el precio del kWh, el kilometraje del tablero y los recordatorios de mantenimiento.
// Los km salen del historial (CubiHistorial); aquí no hay nada de Android más que SharedPreferences.
final class CubiCarroCuentas {
    private static SharedPreferences sp(Context c) { return c.getSharedPreferences("cubi", 0); }
    private static JSONArray arr(Context c, String k) { try { return new JSONArray(sp(c).getString(k, "[]")); } catch (Exception e) { return new JSONArray(); } }
    private static void poner(Context c, String k, JSONArray a) { sp(c).edit().putString(k, a.toString()).apply(); }

    // ---------- contadores ----------
    static final class Contador { String nombre; long t0; }

    static List<Contador> contadores(Context c) {
        if (!sp(c).contains("carroContadores")) { agregar(c, "A"); agregar(c, "B"); }
        List<Contador> l = new ArrayList<>(); JSONArray a = arr(c, "carroContadores");
        for (int i = 0; i < a.length(); i++) { JSONObject o = a.optJSONObject(i); if (o == null) continue; Contador x = new Contador(); x.nombre = o.optString("n"); x.t0 = o.optLong("t0"); l.add(x); }
        return l;
    }
    static void agregar(Context c, String nombre) {
        JSONArray a = arr(c, "carroContadores");
        try { a.put(new JSONObject().put("n", nombre).put("t0", System.currentTimeMillis())); } catch (Exception ignored) { }
        poner(c, "carroContadores", a);
    }
    // el contador empieza otra vez desde ahora y lo que llevaba queda en el registro de reinicios
    static void reiniciar(Context c, int i, double km, double kwh100) {
        JSONArray a = arr(c, "carroContadores"), r = arr(c, "carroReinicios");
        JSONObject o = a.optJSONObject(i); if (o == null) return;
        try {
            r.put(new JSONObject().put("n", o.optString("n")).put("t0", o.optLong("t0")).put("t1", System.currentTimeMillis()).put("km", km).put("c", Double.isNaN(kwh100) ? -1 : kwh100));
            o.put("t0", System.currentTimeMillis());
            JSONArray corto = new JSONArray(); for (int j = Math.max(0, r.length() - 50); j < r.length(); j++) corto.put(r.get(j));   // los últimos 50
            poner(c, "carroReinicios", corto);
        } catch (Exception ignored) { }
        poner(c, "carroContadores", a);
    }
    static void borrar(Context c, int i) {
        JSONArray a = arr(c, "carroContadores"), n = new JSONArray();
        for (int j = 0; j < a.length(); j++) if (j != i) n.put(a.opt(j));
        poner(c, "carroContadores", n);
    }
    // registro de reinicios, el más reciente primero: {desde, hasta, km, kWh/100 km (-1 = sin dato)}; los nombres van en "nombres"
    static List<double[]> reinicios(Context c, List<String> nombres) {
        JSONArray r = arr(c, "carroReinicios"); List<double[]> l = new ArrayList<>();
        for (int i = r.length() - 1; i >= 0; i--) { JSONObject o = r.optJSONObject(i); if (o == null) continue; nombres.add(o.optString("n")); l.add(new double[]{o.optLong("t0"), o.optLong("t1"), o.optDouble("km"), o.optDouble("c", -1)}); }
        return l;
    }

    // ---------- precio del kWh (COP): 0 = sin poner ----------
    static double precioCasa(Context c) { return sp(c).getFloat("precioCasa", 0); }
    static double precioPublico(Context c) { return sp(c).getFloat("precioPublico", 0); }
    static void ponerPrecios(Context c, double casa, double publico) { sp(c).edit().putFloat("precioCasa", (float) Math.max(0, casa)).putFloat("precioPublico", (float) Math.max(0, publico)).apply(); }
    static boolean hayPrecio(Context c) { return precioCasa(c) > 0 || precioPublico(c) > 0; }
    // el de casa o el público; si falta uno se usa el otro
    static double precioDe(Context c, boolean casa) { double p = casa ? precioCasa(c) : precioPublico(c); return p > 0 ? p : casa ? precioPublico(c) : precioCasa(c); }

    // ---------- odómetro (kilometraje del tablero) ----------
    static boolean hayOdo(Context c) { return sp(c).contains("odoBase"); }
    static double odoBase(Context c) { return sp(c).getFloat("odoBase", 0); }
    static long odoBaseT(Context c) { return sp(c).getLong("odoBaseT", 0); }
    // lo que el usuario lee en el tablero; "contado" = km que sumó la app desde la vez anterior. Si ya había uno, guarda cuánto se desvió la cuenta.
    static void ponerOdo(Context c, double tablero, double contado) {
        if (hayOdo(c)) {
            // los recordatorios que nunca se marcaron cuentan desde el primer kilometraje: corregirlo no los pone en cero
            List<Recordatorio> l = recordatorios(c);
            for (Recordatorio x : l) { if (x.ultKm < 0) x.ultKm = odoBase(c); if (x.ultT < 0) x.ultT = odoBaseT(c); }
            guardarRec(c, l);
            double real = tablero - odoBase(c);
            if (real >= 5) { JSONArray a = arr(c, "odoDif"); try { a.put(new JSONObject().put("t", System.currentTimeMillis()).put("contado", contado).put("real", real)); } catch (Exception ignored) { } poner(c, "odoDif", a); }
        }
        sp(c).edit().putFloat("odoBase", (float) tablero).putLong("odoBaseT", System.currentTimeMillis()).apply();
    }
    // {km que contó la app, km que marcó el tablero} sumando todas las correcciones; null si todavía no hay ninguna
    static double[] odoDif(Context c) {
        JSONArray a = arr(c, "odoDif"); double ct = 0, re = 0;
        for (int i = 0; i < a.length(); i++) { JSONObject o = a.optJSONObject(i); if (o != null) { ct += o.optDouble("contado"); re += o.optDouble("real"); } }
        return re > 0 ? new double[]{ct, re} : null;
    }
    // km que suman los tramos (celular y rastreador) que empezaron desde "t"
    static double kmDesde(List<CubiHistorial.Tramo> ts, long t) { double km = 0; for (CubiHistorial.Tramo x : ts) if (x.t0 >= t) km += x.km; return km; }

    // ---------- mantenimiento ----------
    static final class Recordatorio { String nombre; int km, meses; double ultKm = -1; long ultT = -1; }   // ultKm/ultT -1 = desde que se puso el kilometraje

    static List<Recordatorio> recordatorios(Context c) {
        if (!sp(c).contains("carroMant")) {
            JSONArray a = new JSONArray();
            try {
                a.put(new JSONObject().put("n", "Rotación de llantas").put("km", 10000).put("m", 0).put("uk", -1).put("ut", -1));
                a.put(new JSONObject().put("n", "Revisión general").put("km", 20000).put("m", 0).put("uk", -1).put("ut", -1));
                a.put(new JSONObject().put("n", "Líquido de frenos").put("km", 0).put("m", 24).put("uk", -1).put("ut", -1));
            } catch (Exception ignored) { }
            poner(c, "carroMant", a);
        }
        List<Recordatorio> l = new ArrayList<>(); JSONArray a = arr(c, "carroMant");
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i); if (o == null) continue;
            Recordatorio r = new Recordatorio(); r.nombre = o.optString("n"); r.km = o.optInt("km"); r.meses = o.optInt("m"); r.ultKm = o.optDouble("uk", -1); r.ultT = o.optLong("ut", -1); l.add(r);
        }
        return l;
    }
    private static void guardarRec(Context c, List<Recordatorio> l) {
        JSONArray a = new JSONArray();
        try { for (Recordatorio r : l) a.put(new JSONObject().put("n", r.nombre).put("km", r.km).put("m", r.meses).put("uk", r.ultKm).put("ut", r.ultT)); } catch (Exception ignored) { }
        poner(c, "carroMant", a);
    }
    static void cambiarIntervalo(Context c, int i, int km, int meses) {
        List<Recordatorio> l = recordatorios(c); if (i < 0 || i >= l.size()) return;
        l.get(i).km = Math.max(0, km); l.get(i).meses = Math.max(0, meses); guardarRec(c, l);
    }
    // "Hecho": queda anotado con el odómetro estimado de hoy y la fecha
    static void hecho(Context c, int i, double odoHoy) {
        List<Recordatorio> l = recordatorios(c); if (i < 0 || i >= l.size()) return;
        l.get(i).ultKm = Double.isNaN(odoHoy) ? -1 : odoHoy; l.get(i).ultT = System.currentTimeMillis(); guardarRec(c, l);
    }
}
