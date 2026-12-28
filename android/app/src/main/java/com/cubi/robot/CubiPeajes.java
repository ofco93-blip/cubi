package com.cubi.robot;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

// Los peajes de Colombia con su tarifa de carro (categoría I): cuántos tiene un camino y cuánto suman. La lista viene en
// la app (assets/peajes.tsv, la arma herramientas/peajes.py con datos abiertos de INVÍAS y ANI) y las tarifas se
// refrescan solas cada 15 días. Google no publica precios de peajes de Colombia.
// ponytail: los peajes nuevos que INVÍAS aún no ubica (unos 15 de la ANI) no se cuentan; se corrige volviendo a armar la lista.
final class CubiPeajes {
    static final double CERCA_M = 100;                         // medido en 6 rutas: los de la vía quedan a 90 m o menos; los ajenos, a más de 240
    static final class Peaje { String nombre, id; double la, lo; int pesos; }
    static final class Suma { int cuantos, pesos, sinPrecio; }
    private static volatile List<Peaje> lista;

    static List<Peaje> leer(String tsv) {
        List<Peaje> l = new ArrayList<>();
        for (String r : tsv.split("\n")) {
            String[] q = r.trim().split("\t"); if (q.length != 5) continue;
            Peaje p = new Peaje(); p.nombre = q[0]; p.la = Double.parseDouble(q[1]); p.lo = Double.parseDouble(q[2]); p.pesos = Integer.parseInt(q[3]); p.id = q[4]; l.add(p);
        }
        return l;
    }

    // los peajes sobre la línea. "Boquerón I" y "Boquerón II" (casetas vecinas del mismo peaje) cuentan una vez.
    static Suma en(List<Peaje> ps, double[] la, double[] lo) {
        Suma s = new Suma(); List<Peaje> ya = new ArrayList<>();
        for (Peaje p : ps) {
            if (!sobre(p, la, lo)) continue;
            boolean repetido = false;
            for (Peaje x : ya) repetido |= raiz(x.nombre).equals(raiz(p.nombre)) && Math.hypot((x.la - p.la) * 111_320, (x.lo - p.lo) * 111_000) < 3000;
            if (repetido) continue;
            ya.add(p); s.cuantos++; s.pesos += p.pesos; if (p.pesos == 0) s.sinPrecio++;
        }
        return s;
    }
    private static String raiz(String n) { return n.toLowerCase(Locale.ROOT).replaceAll("\\s+(i{1,3}|0?\\d)$", ""); }
    private static boolean sobre(Peaje p, double[] la, double[] lo) {
        double kx = 111_320 * Math.cos(Math.toRadians(p.la)), m = CERCA_M;
        for (int i = 1; i < la.length; i++) {
            double ax = (lo[i - 1] - p.lo) * kx, ay = (la[i - 1] - p.la) * 111_320, bx = (lo[i] - p.lo) * kx, by = (la[i] - p.la) * 111_320;
            if (ax > m && bx > m || ax < -m && bx < -m || ay > m && by > m || ay < -m && by < -m) continue;
            double vx = bx - ax, vy = by - ay, l2 = vx * vx + vy * vy, t = l2 == 0 ? 0 : Math.max(0, Math.min(1, -(ax * vx + ay * vy) / l2));
            if (Math.hypot(ax + t * vx, ay + t * vy) <= m) return true;
        }
        return false;
    }
    // "3 peajes ≈ $38.500", "sin peajes"; con "+" si alguno no tiene tarifa conocida
    static String texto(Suma s) {
        if (s.cuantos == 0) return "sin peajes";
        return s.cuantos + (s.cuantos == 1 ? " peaje" : " peajes") + (s.pesos == 0 ? "" : " ≈ $" + String.format(Locale.US, "%,d", s.pesos).replace(',', '.') + (s.sinPrecio > 0 ? "+" : ""));
    }

    // ---------- en el celular (nunca en el hilo principal: puede bajar las tarifas) ----------
    static synchronized List<Peaje> lista(android.content.Context c) {
        if (lista == null) try (java.io.InputStream in = c.getAssets().open("peajes.tsv")) { lista = leer(texto(in)); } catch (Exception e) { return new ArrayList<>(); }
        android.content.SharedPreferences p = c.getSharedPreferences("peajes", 0); long ya = System.currentTimeMillis();
        if (ya - p.getLong("intento", 0) > 15L * 86_400_000) {
            android.content.SharedPreferences.Editor e = p.edit(); boolean todo = true;
            for (String[] f : new String[][]{{"A", "7gj8-j6i3.json?$select=idpeaje,valor&idcategoriatarifa=I", "idpeaje", "valor"}, {"I", "68qj-5xux.json?$select=c_digo_peaje,categoria_i", "c_digo_peaje", "categoria_i"}})
                try {
                    java.net.HttpURLConnection h = (java.net.HttpURLConnection) new java.net.URL("https://www.datos.gov.co/resource/" + f[1] + "&$limit=2000").openConnection();
                    h.setConnectTimeout(6000); h.setReadTimeout(8000); h.setRequestProperty("User-Agent", "robot-app");
                    org.json.JSONArray a; try (java.io.InputStream in = h.getInputStream()) { a = new org.json.JSONArray(texto(in)); }
                    for (int i = 0; i < a.length(); i++) { int v = (int) a.getJSONObject(i).optDouble(f[3], 0); if (v > 0) e.putInt(f[0] + a.getJSONObject(i).optString(f[2]), v); }
                } catch (Exception x) { todo = false; }
            e.putLong("intento", todo ? ya : ya - 14L * 86_400_000).apply();   // si falló, otra vez mañana
        }
        for (Peaje x : lista) x.pesos = p.getInt(x.id, x.pesos);
        return lista;
    }
    private static String texto(java.io.InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream(); byte[] q = new byte[8192]; for (int n; (n = in.read(q)) > 0; ) b.write(q, 0, n); return b.toString("UTF-8");
    }

    static String autoprueba() {
        List<Peaje> l = leer("Uno I\t4.00050\t-74.00000\t10000\tA1\nUno II\t4.00050\t-74.01000\t10000\tA2\nLejos\t4.00300\t-74.02000\t9000\tI3\nDos\t4.00000\t-74.05000\t8500\tI4\nNuevo\t4.00000\t-74.08000\t0\t-\n");
        String a = texto(en(l, new double[]{4, 4}, new double[]{-74.06, -73.9})), b = texto(en(l, new double[]{4, 4}, new double[]{-74.1, -73.9})), c = texto(en(l, new double[]{5, 5}, new double[]{-74.1, -73.9}));
        return a.equals("2 peajes ≈ $18.500") && b.equals("3 peajes ≈ $18.500+") && c.equals("sin peajes") ? "ok" : a + " / " + b + " / " + c;
    }
}
