package com.cubi.robot;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

// Los destinos de la tarjeta del carro: aprende de los viajes guardados (hora, día y de dónde se sale) y mira en qué
// ciudad se está. Todo en el celular y sin nada de Android adentro. Google no deja leer las rutinas de Maps.
// Cada destino es {nombre, dirección, "lat,lon", marca}: marca "fav", "" (aprendido o reciente) o "buscar" (se busca por
// la dirección al tocarlo).
final class CubiSugeridos {
    static final double AQUI_M = 300, CIUDAD_M = 80_000;   // a menos de esto ya se está ahí; a más de esto es otra ciudad
    static final int NOCHES_CASA = 3;                      // sin favorito "Casa": donde más noches quedó el carro, si son al menos estas
    private static final long H = 3_600_000L, DIA = 24 * H;

    private static final class Sitio {
        String nombre, dir, punto, marca; double la, lo, puntos; int veces, noches; boolean conPunto, casa;
        Sitio(String n, String d, String p, String m) {
            nombre = n; dir = d; punto = p; marca = m;
            try { String[] x = p.split(","); la = Double.parseDouble(x[0].trim()); lo = Double.parseDouble(x[1].trim()); conPunto = true; } catch (Exception e) { conPunto = false; }
        }
        String[] fila() { return new String[]{nombre, dir, punto, marca}; }
    }

    static List<String[]> escoger(List<String[]> favs, List<String[]> recs, List<CubiHistorial.Tramo> viajes, boolean electrico, double la, double lo, long ahora, TimeZone tz) {
        List<Sitio> ss = new ArrayList<>();
        for (String[] f : favs) {
            Sitio s = new Sitio(f[0], f[1], f[2], "fav"); String n = f[0].toLowerCase(Locale.ROOT);
            s.casa = n.contains("casa") || n.contains("hogar"); s.puntos = 0.5; ss.add(s);
        }
        double peso = 0.3;
        for (String[] r : recs) {
            Sitio s = new Sitio(r[0], r[1], r[2], ""), ya = s.conPunto ? cerca(ss, s.la, s.lo) : null;
            if (!s.conPunto || ya != null && ya.nombre.equalsIgnoreCase(s.nombre)) continue;
            boolean repetido = ya != null; for (Sitio x : ss) repetido |= x.nombre.equalsIgnoreCase(s.nombre);
            if (repetido) continue;
            s.puntos = peso; peso *= 0.8; s.veces = 2; ss.add(s);              // lo escogió a mano: no hay que esperar a que repita
        }

        List<CubiHistorial.Tramo> vs = new ArrayList<>();
        for (CubiHistorial.Tramo v : viajes) if (!Double.isNaN(v.la1) && !Double.isNaN(v.lo1) && v.t0 <= ahora) vs.add(v);
        vs.sort((a, b) -> Long.compare(a.t0, b.t0));
        Calendar c = Calendar.getInstance(tz); c.setTimeInMillis(ahora);
        int minAhora = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE); boolean finde = finde(c);
        Sitio dormida = null; long dormidaT = 0;
        for (int i = 0; i < vs.size(); i++) {
            CubiHistorial.Tramo v = vs.get(i);
            Sitio s = cerca(ss, v.la1, v.lo1);
            if (s == null) {
                String[] n = v.a.split("\\|"); String nom = n[n.length - 1];       // "Ciudad|Barrio": el barrio
                s = new Sitio(nom.equals("-") ? "" : nom, "", String.format(Locale.US, "%.6f,%.6f", v.la1, v.lo1), ""); ss.add(s);
            }
            s.veces++;
            long sale = i + 1 < vs.size() ? vs.get(i + 1).t0 : ahora;
            if (noche(v.t1, sale, c)) { s.noches++; dormida = s; dormidaT = sale; }
            // cada viaje suma más si fue hace poco, a esta hora, en un día parecido y saliendo de por aquí
            c.setTimeInMillis(v.t0);
            int dm = Math.abs(c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE) - minAhora); dm = Math.min(dm, 1440 - dm);
            boolean deAqui = !Double.isNaN(v.la0) && metros(la, lo, v.la0, v.lo0) < 1000;
            s.puntos += Math.exp(-(ahora - v.t0) / (45.0 * DIA)) * (0.1 + 0.9 * Math.exp(-(dm / 90.0) * (dm / 90.0))) * (finde(c) == finde ? 1 : 0.4) * (deAqui ? 1 : 0.4);
        }

        Sitio casa = null;
        for (Sitio s : ss) if (s.casa && (casa == null || s.conPunto && !casa.conPunto)) casa = s;
        if (casa == null) {
            for (Sitio s : ss) if (s.noches >= NOCHES_CASA && (casa == null || s.noches > casa.noches)) casa = s;
            if (casa != null && !casa.marca.equals("fav")) casa.nombre = "Casa";
        }

        List<Sitio> buenos = new ArrayList<>(); boolean lejos = false;
        for (Sitio s : ss) {
            double m = s.conPunto ? metros(la, lo, s.la, s.lo) : 0;
            if (s.conPunto && m > CIUDAD_M) { lejos = true; continue; }
            if (s.conPunto && m < AQUI_M || s.nombre.isEmpty() || s.marca.isEmpty() && s.veces < 2 && s != casa) continue;
            s.puntos /= 1 + m / 40_000; buenos.add(s);
        }
        buenos.sort((a, b) -> Double.compare(b.puntos, a.puntos));
        boolean viajando = casa != null && casa.conPunto ? metros(la, lo, casa.la, casa.lo) > CIUDAD_M : lejos && buenos.isEmpty();

        List<String[]> r = new ArrayList<>();
        if (!viajando) { for (Sitio s : buenos) if (r.size() < 3) r.add(s.fila()); return r; }
        // de viaje: donde durmió, lo que conoce por aquí, cargar o comer, y la vuelta a casa de última
        int cupo = casa != null ? 2 : 3;
        if (dormida != null && ahora - dormidaT < 2 * DIA && enCiudad(dormida, la, lo)) {
            if (!dormida.marca.equals("fav")) { dormida.nombre = "Donde dormiste"; dormida.dir = ""; }
            r.add(dormida.fila()); buenos.remove(dormida);
        }
        boolean comer = minAhora >= 11 * 60 + 30 && minAhora < 14 * 60 || minAhora >= 18 * 60 && minAhora < 21 * 60;
        for (Sitio s : buenos) if (r.size() < cupo - 1) r.add(s.fila());
        String[] carga = electrico ? new String[]{"Cargadores cerca", "estación de carga para carros eléctricos", "", "buscar"} : new String[]{"Gasolineras cerca", "estación de gasolina", "", "buscar"};
        String[] comida = {"Restaurantes cerca", "restaurante", "", "buscar"};
        if (r.size() < cupo) r.add(comer ? comida : carga);
        if (r.size() < cupo) r.add(comer ? carga : comida);
        if (casa != null) r.add(casa.fila());
        return r;
    }

    private static boolean enCiudad(Sitio s, double la, double lo) { double m = metros(la, lo, s.la, s.lo); return m >= AQUI_M && m <= CIUDAD_M; }
    private static boolean finde(Calendar c) { int d = c.get(Calendar.DAY_OF_WEEK); return d == Calendar.SATURDAY || d == Calendar.SUNDAY; }
    // quedó parado 5 horas o más y a las 3 de la mañana seguía ahí (más de 3 días quieto no dice nada: el celular pudo estar apagado)
    private static boolean noche(long llega, long sale, Calendar c) {
        if (sale - llega < 5 * H || sale - llega > 3 * DIA) return false;
        c.setTimeInMillis(llega); c.set(Calendar.HOUR_OF_DAY, 3); c.set(Calendar.MINUTE, 0);
        if (c.getTimeInMillis() < llega) c.add(Calendar.DATE, 1);
        return c.getTimeInMillis() < sale;
    }
    private static Sitio cerca(List<Sitio> ss, double la, double lo) {
        Sitio r = null; double mejor = AQUI_M;
        for (Sitio s : ss) if (s.conPunto) { double m = metros(la, lo, s.la, s.lo); if (m < mejor) { mejor = m; r = s; } }
        return r;
    }
    private static double metros(double a, double b, double x, double y) { return Math.hypot((x - a) * 111_320, (y - b) * 111_320 * Math.cos(Math.toRadians((a + x) / 2))); }

    // Comprobación mínima: rutina de madrugada, la misma ciudad por la tarde, y de viaje. Devuelve "ok" o qué falló.
    static String autoprueba() {
        TimeZone tz = TimeZone.getTimeZone("GMT"); long lunes = 1_000 * 7 * DIA + 4 * DIA;   // un lunes a las 0:00
        List<String[]> nada = new ArrayList<>(), recs = new ArrayList<>(); List<CubiHistorial.Tramo> v = new ArrayList<>();
        recs.add(new String[]{"Lejano", "", "9.000000,9.000000", ""});
        for (int d = 0; d < 5; d++) {
            v.add(viaje(lunes + d * DIA + 5 * H, 1, 1, 1.3, 1, "X|Finca"));                // 5:00 casa -> finca
            v.add(viaje(lunes + d * DIA + 12 * H, 1.3, 1, 1.05, 1, "X|Oficina"));           // 12:00 finca -> oficina
            v.add(viaje(lunes + d * DIA + 18 * H, 1.05, 1, 1, 1, "X|Barrio"));              // 18:00 oficina -> casa (y ahí duerme)
        }
        v.add(viaje(lunes + 2 * DIA + 14 * H, 1.05, 1, 1.2, 1, "X|Una vez"));
        long prox = lunes + 7 * DIA;
        String a = nombres(escoger(nada, recs, v, true, 1, 1, prox + 5 * H, tz));
        if (!a.startsWith("Finca") || a.contains("Lejano") || a.contains("Casa") || a.contains("Una vez")) return "madrugada en casa: " + a;
        a = nombres(escoger(nada, recs, v, true, 1.05, 1, prox + 18 * H, tz));
        if (!a.startsWith("Casa")) return "salida de la oficina: " + a;
        v.add(viaje(prox + 6 * H, 1, 1, 4, 1, "Y|Hotel")); long alla = prox + DIA;
        v.add(viaje(alla + 9 * H, 4, 1, 4.02, 1, "Y|Centro"));
        a = nombres(escoger(nada, recs, v, true, 4.02, 1, alla + 16 * H, tz));
        if (!a.equals("Donde dormiste,Cargadores cerca,Casa")) return "de viaje: " + a;
        a = nombres(escoger(nada, recs, v, false, 4.02, 1, alla + 12 * H, tz));
        if (!a.equals("Donde dormiste,Restaurantes cerca,Casa")) return "de viaje a almorzar: " + a;
        List<String[]> favs = new ArrayList<>(); favs.add(new String[]{"Casa", "Calle 1", "", "fav"});
        a = nombres(escoger(favs, nada, new ArrayList<>(), true, 1, 1, prox, tz));
        return a.equals("Casa") ? "ok" : "Casa sin punto: " + a;
    }
    private static CubiHistorial.Tramo viaje(long t0, double la0, double lo0, double la1, double lo1, String a) {
        CubiHistorial.Tramo x = new CubiHistorial.Tramo(); x.t0 = t0; x.t1 = t0 + H / 2; x.la0 = la0; x.lo0 = lo0; x.la1 = la1; x.lo1 = lo1; x.a = a; return x;
    }
    private static String nombres(List<String[]> l) { StringBuilder b = new StringBuilder(); for (String[] o : l) b.append(b.length() > 0 ? "," : "").append(o[0]); return b.toString(); }
}
