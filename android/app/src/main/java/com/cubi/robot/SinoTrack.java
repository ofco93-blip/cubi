package com.cubi.robot;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

// El rastreador SinoTrack del carro, con la misma API que usa su página web (pro.sinotrack.com). SOLO LECTURA: entrar,
// la última posición y el recorrido de un día. Nunca se le manda nada que cambie el rastreador (ni apagar el motor, ni
// cambiar el servidor, ni ajustes). El usuario y la clave los escribe el usuario en la app y quedan solo en este celular
// (preferencias "cubi": sinoUser, sinoPass, sinoServer). En el registro nunca va el usuario, el equipo ni la ubicación.
final class SinoTrack {
    static final String[] SERVIDORES = {"246.sinotrack.com", "242.sinotrack.com", "245.sinotrack.com", "217.sinotrack.com", "101.sinotrack.com", "www.sinotrack.com"};
    private static final SecureRandom azar = new SecureRandom();
    private static volatile String galleta = "";            // por si el servidor guarda la sesión en una cookie
    static volatile String ultimoError = "";
    private static final ThreadLocal<int[]> pag = ThreadLocal.withInitial(() -> new int[]{1, 1});   // {página que trajo el último pedido de este hilo, cuántas hay}

    // ---------- cómo se arma cada pedido (igual que la página web) ----------
    static String b64(String s) { return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8)); }
    // strAppID: el servidor sin "https://", rellenado con "/" hasta que el largo sea múltiplo de 3
    static String appId(String servidor) {
        StringBuilder s = new StringBuilder(servidor.toLowerCase().replace("https://", ""));
        while (s.length() % 3 != 0) s.append('/');
        return b64(s.toString());
    }
    // los datos: N'valor' separados por comas (las comillas de adentro van dobles)
    static String datos(String... v) {
        StringBuilder s = new StringBuilder();
        for (String x : v) { if (s.length() > 0) s.append(','); s.append("N'").append(x.replace("'", "''")).append('\''); }
        return s.toString();
    }
    // strToken: orden, datos y campos separados por \u0011, cierra con \u001b y se rellena con dígitos al azar
    // ponytail: se rellena por bytes UTF-8 (sin "=" al final); con usuario o clave sin tildes da lo mismo que la web.
    static String token(String orden, String datos, String campos, java.util.function.IntSupplier digito) {
        StringBuilder s = new StringBuilder(orden).append('\u0011').append(datos).append('\u0011').append(campos).append('\u0011').append('\u001b');
        while (s.toString().getBytes(StandardCharsets.UTF_8).length % 3 != 0) s.append((char) ('0' + digito.getAsInt()));
        return b64(s.toString());
    }
    static String md5(String s) {
        try {
            StringBuilder h = new StringBuilder();
            for (byte b : MessageDigest.getInstance("MD5").digest(s.getBytes(StandardCharsets.UTF_8))) h.append(String.format("%02x", b));
            return h.toString();
        } catch (Exception e) { return ""; }
    }
    static String firma(long ts, String rnd, String usuario, String appId, String token) { return md5(ts + rnd + usuario + appId + token); }

    // comprobación mínima del token y la firma (valores calculados aparte)
    static String autoprueba() {
        if (!appId("246.sinotrack.com").equals("MjQ2LnNpbm90cmFjay5jb20v")) return "appId mal";
        String t = token("Proc_Login", datos("u's", "p"), "", () -> 7);
        if (!t.equals("UHJvY19Mb2dpbhFOJ3UnJ3MnLE4ncCcRERs3")) return "token mal";
        if (!firma(1700000000000L, "12345", "u", appId("246.sinotrack.com"), t).equals("248d66966cb7ec7c83f9b9f2f4774731")) return "firma mal";
        return "ok";
    }

    // ---------- un pedido: devuelve las filas como objetos {campo: valor}, o null si falló ----------
    static List<JSONObject> pedir(String servidor, String usuario, String orden, String datos) {
        try {
            long ts = System.currentTimeMillis();
            String rnd = String.valueOf((long) (azar.nextDouble() * 1e14));
            String id = appId(servidor), tk = token(orden, datos, "", () -> azar.nextInt(10));
            String cuerpo = "strAppID=" + URLEncoder.encode(id, "UTF-8") + "&strUser=" + URLEncoder.encode(usuario, "UTF-8") + "&nTimeStamp=" + ts
                    + "&strRandom=" + rnd + "&strSign=" + firma(ts, rnd, usuario, id, tk) + "&strToken=" + URLEncoder.encode(tk, "UTF-8");
            HttpURLConnection h = (HttpURLConnection) new URL("https://" + servidor + "/APP/AppJson.asp").openConnection();
            h.setConnectTimeout(8000); h.setReadTimeout(15000);
            h.setRequestMethod("POST"); h.setDoOutput(true);
            h.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            if (!galleta.isEmpty()) h.setRequestProperty("Cookie", galleta);
            try (OutputStream o = h.getOutputStream()) { o.write(cuerpo.getBytes(StandardCharsets.UTF_8)); }
            int cod = h.getResponseCode();
            List<String> gs = h.getHeaderFields().get("Set-Cookie");
            if (gs != null && !gs.isEmpty()) { StringBuilder g = new StringBuilder(); for (String x : gs) { if (g.length() > 0) g.append("; "); g.append(x.split(";", 2)[0]); } galleta = g.toString(); }
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            try (InputStream in = cod < 400 ? h.getInputStream() : h.getErrorStream()) { byte[] buf = new byte[8192]; for (int n; in != null && (n = in.read(buf)) > 0; ) b.write(buf, 0, n); }
            if (cod != 200) { ultimoError = "el servidor respondió " + cod; return null; }
            JSONObject r = new JSONObject(b.toString("UTF-8").trim());
            String ok = r.optString("m_isResultOk", "false");
            if (!ok.equalsIgnoreCase("true") && !ok.equals("1")) { ultimoError = "el servidor dijo que no"; return null; }
            pag.get()[0] = r.optInt("m_nAbsolutePage", 1); pag.get()[1] = r.optInt("m_nPageCount", 1);   // el recorrido llega en páginas de 200
            JSONArray campos = r.optJSONArray("m_arrField"), filas = r.optJSONArray("m_arrRecord");
            ArrayList<JSONObject> l = new ArrayList<>();
            for (int i = 0; filas != null && campos != null && i < filas.length(); i++) {
                JSONArray f = filas.optJSONArray(i); if (f == null) continue;
                JSONObject o = new JSONObject();
                for (int j = 0; j < campos.length() && j < f.length(); j++) o.put(campos.optString(j), f.opt(j));
                l.add(o);
            }
            return l;
        } catch (Throwable t) { ultimoError = t.getClass().getSimpleName(); return null; }
    }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("cubi", 0); }
    static boolean configurado(Context c) { return !prefs(c).getString("sinoUser", "").isEmpty() && !prefs(c).getString("sinoPass", "").isEmpty(); }
    // la primera fila del login: si su primer valor es un número negativo, es un código de error (como en la página)
    private static boolean primeroOk(JSONObject o) {
        java.util.Iterator<String> k = o.keys(); if (!k.hasNext()) return true;
        String v = o.optString(k.next(), "");
        try { return Double.parseDouble(v) >= 0; } catch (NumberFormatException e) { return true; }
    }
    private static String cortar(String s) { return s.length() > 23 ? s.substring(0, 23) : s; }

    // entra probando cada servidor (primero el que funcionó la última vez); guarda el que sirve. null = bien; si no, el error.
    static String entrar(Context c, String usuario, String clave) { return entrar(c, usuario, clave, true); }
    // todo = false: solo el servidor y el tipo que ya sirvieron (el widget y la revisión de cada rato no tienen tiempo para probar los 36)
    private static String entrar(Context c, String usuario, String clave, boolean todo) {
        String antes = prefs(c).getString("sinoServer", SERVIDORES[0]);
        ArrayList<String> orden = new ArrayList<>(); orden.add(antes);
        if (todo) for (String s : SERVIDORES) if (!s.equals(antes)) orden.add(s);
        String err = "";
        // Se puede entrar con el usuario, con el número del equipo (IMEI) o con otra cuenta: la página pregunta el tipo y entra
        // con ese. Aquí se prueban los tres (primero el que sirvió la última vez), y el usuario del pedido como lo manda la
        // página antes de entrar (vacío) o con el usuario.
        String[] tipos = {"Proc_Login", "Proc_LoginIMEI", "Proc_LoginAnother"};
        String tipoAntes = prefs(c).getString("sinoTipo", tipos[0]);
        ArrayList<String> ts = new ArrayList<>(); ts.add(tipoAntes); if (todo) for (String t : tipos) if (!t.equals(tipoAntes)) ts.add(t);
        for (String s : orden) for (String tipo : ts) for (String su : new String[]{usuario, ""}) {
            List<JSONObject> r = pedir(s, su, tipo, datos(cortar(usuario), cortar(clave)));
            if (r != null && !r.isEmpty() && primeroOk(r.get(0))) {
                prefs(c).edit().putString("sinoServer", s).putString("sinoTipo", tipo).apply();
                CubiCarroDatos.registrar(c, "SINO entró por " + s + " (" + tipo + ")");
                return null;
            }
            if (r == null && ultimoError.startsWith("Unknown") ) break;   // ese servidor no existe: el siguiente
            err = r == null ? ultimoError : "usuario o clave equivocados";
        }
        CubiCarroDatos.registrar(c, "SINO no pudo entrar: " + err);
        return err.isEmpty() ? "no pude entrar" : err;
    }

    // ---------- la última posición del carro ----------
    static final class Posicion {
        String equipo = "", detalle = ""; long tiempo; double lat = Double.NaN, lon = Double.NaN, volt = Double.NaN; int rumbo, vel; long parque, estado = -1;   // detalle: los estados crudos del rastreador (sin coordenadas), solo para mirar
        boolean andando() { return vel > 3; }
        // prendido: el Ora no tiene el cable ACC, así que nCarState no sirve (medido: 0 aun andando). La batería de 12 V sí:
        // con el carro prendido el DC-DC la carga a 13,4–14 V; apagado baja a 12,9–13,2 V. -1 = no se sabe.
        // ponytail: justo después de apagar tarda unos minutos en bajar de 13,4 V; afinar el umbral si da falsos "prendido".
        int prendido() { return andando() ? 1 : Double.isNaN(volt) ? -1 : volt >= VOLT_PRENDIDO ? 1 : 0; }   // andando = prendido aunque el voltaje baje
        // desde cuándo está parqueado (ms), o -1 si no se sabe. ponytail: nParkTime no está documentado; si es grande se
        // toma como la hora (unix) en que paró, si es chico como los segundos que lleva parado. Ajustar si sale raro.
        long parqueadoDesde() {
            if (andando() || parque <= 0) return -1;
            long d = parque > 1_000_000_000_000L ? parque : parque > 1_000_000_000L ? parque * 1000 : tiempo * 1000 - parque * 1000;
            return d > System.currentTimeMillis() + 60000 || d < 946684800000L ? -1 : d;
        }
        JSONObject json() {
            try { return new JSONObject().put("e", equipo).put("t", tiempo).put("la", lat).put("lo", lon).put("r", rumbo).put("v", vel).put("p", parque).put("s", estado).put("vo", Double.isNaN(volt) ? -1 : volt); } catch (Exception e) { return new JSONObject(); }
        }
        static Posicion de(JSONObject o) {
            if (o == null) return null;
            Posicion p = new Posicion();
            p.equipo = o.optString("e"); p.tiempo = o.optLong("t"); p.lat = o.optDouble("la", Double.NaN); p.lon = o.optDouble("lo", Double.NaN);
            p.rumbo = o.optInt("r"); p.vel = o.optInt("v"); p.parque = o.optLong("p"); p.estado = o.optLong("s", -1);
            double vo = o.optDouble("vo", -1); p.volt = vo > 0 ? vo : Double.NaN;
            return Double.isNaN(p.lat) ? null : p;
        }
    }
    static double num(JSONObject o, String k) { try { return Double.parseDouble(String.valueOf(o.opt(k)).trim()); } catch (Exception e) { return Double.NaN; } }
    // por si llegan en millonésimas de grado
    private static double grados(double v, double tope) { return Math.abs(v) > tope ? v / 1e6 : v; }

    // pide la posición; si el servidor no responde bien, vuelve a entrar una vez y repite
    static Posicion ultima(Context c) {
        if (!configurado(c)) { ultimoError = "falta conectar el rastreador"; return null; }
        String u = prefs(c).getString("sinoUser", ""), s = prefs(c).getString("sinoServer", SERVIDORES[0]);
        List<JSONObject> r = pedir(s, u, "Proc_GetLastPosition", datos(u));
        if (r == null || r.isEmpty()) {
            if (entrar(c, u, prefs(c).getString("sinoPass", ""), false) != null) return null;
            r = pedir(prefs(c).getString("sinoServer", s), u, "Proc_GetLastPosition", datos(u));
        }
        if (r == null || r.isEmpty()) { if (r != null) ultimoError = "el rastreador no tiene posición"; return null; }
        JSONObject f = r.get(0);
        Posicion p = new Posicion();
        p.equipo = f.isNull("strTEID") ? "" : f.optString("strTEID", "");
        double t = num(f, "nTime"); p.tiempo = Double.isNaN(t) ? 0 : (long) (t > 1e12 ? t / 1000 : t);
        p.lat = grados(num(f, "dbLat"), 90); p.lon = grados(num(f, "dbLon"), 180);
        double d = num(f, "nDirection"), v = num(f, "nSpeed"), pk = num(f, "nParkTime");
        p.rumbo = Double.isNaN(d) ? 0 : (int) d; p.vel = Double.isNaN(v) ? 0 : (int) Math.round(v); p.parque = Double.isNaN(pk) ? 0 : (long) pk;
        double st = num(f, "nCarState"); p.estado = Double.isNaN(st) ? -1 : (long) st;
        p.volt = voltaje(f.optString("strOther"));
        // caja negra: los estados crudos (sin ubicación), para comprobar qué bit es el motor en este rastreador
        final String est = "car=" + f.optString("nCarState") + " te=" + f.optString("nTEState") + " alarma=" + f.optString("nAlarmState") + " vel=" + p.vel
                + " otro=" + f.optString("strOther").replaceAll("-?\\d+\\.\\d{4,}", "#");
        CubiCarroDatos.cada(c, "SINO_ESTADO", 0, () -> est);
        p.detalle = est;
        if (Double.isNaN(p.lat) || Double.isNaN(p.lon) || p.lat == 0 && p.lon == 0) { ultimoError = "la posición llegó sin coordenadas"; return null; }
        return p;
    }

    static final double VOLT_PRENDIDO = 13.3;   // medido: andando 13,4–14 V; apagado 12,9–13,2 V
    // strOther trae "Voltages=12.9": la batería de 12 V del carro. NaN si no viene.
    static double voltaje(String otro) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("Voltages=([\\d.]+)").matcher(otro == null ? "" : otro);
        try { return m.find() ? Double.parseDouble(m.group(1)) : Double.NaN; } catch (Exception e) { return Double.NaN; }
    }

    // ---------- el recorrido entre dos horas (unix s): puntos {lat, lon, hora, km/h, voltios, odómetro m} ----------
    // Campos (medidos en la página): nID, strTEID, nTime (unix s), dbLon, dbLat, nDirection, nSpeed (km/h), nGSMSignal,
    // nGPSSignal, nFuel, nMileage (metros acumulados), nTemp, nCarState, nTEState, nAlarmState, strOther ("Voltages=14.0").
    // Llega en páginas de 200: la página web repite EL MISMO pedido y el servidor entrega la siguiente (m_nAbsolutePage).
    static final ThreadLocal<Boolean> recorridoFallo = ThreadLocal.withInitial(() -> false);   // (por hilo: el historial y la pantalla preguntan a la vez) el último recorrido() no pudo preguntar (sin red o el servidor falló), no que no haya puntos
    static List<double[]> recorrido(Context c, String equipo, long desde, long hasta) {
        ArrayList<double[]> l = new ArrayList<>();
        if (!configurado(c) || equipo.isEmpty()) return l;
        String u = prefs(c).getString("sinoUser", ""), s = prefs(c).getString("sinoServer", SERVIDORES[0]);
        String d = datos(equipo, String.valueOf(desde), String.valueOf(hasta), "100000");
        List<JSONObject> r = pedir(s, u, "Proc_GetTrack", d);
        if (r == null) recorridoFallo.set(true);
        if (r == null || r.isEmpty()) return l;
        for (int vuelta = 0; pag.get()[1] > pag.get()[0] && vuelta < 100; vuelta++) {   // las demás páginas
            List<JSONObject> mas = pedir(s, u, "Proc_GetTrack", d);
            if (mas == null) { recorridoFallo.set(true); return new ArrayList<>(); }   // a medias no sirve: se reintenta entero después
            if (mas.isEmpty()) break;
            r.addAll(mas);
        }
        String kLa = null, kLo = null, kT = null;
        for (java.util.Iterator<String> it = r.get(0).keys(); it.hasNext(); ) {
            String k = it.next(), m = k.toLowerCase();
            if (m.contains("lat")) kLa = kLa == null || k.equals("dbLat") ? k : kLa;
            else if (m.contains("lon") || m.contains("lng")) kLo = kLo == null || k.equals("dbLon") ? k : kLo;
            else if (m.contains("time") && (kT == null || k.equals("nTime"))) kT = k;
        }
        if (kLa == null || kLo == null) return l;
        for (JSONObject f : r) {
            double la = grados(num(f, kLa), 90), lo = grados(num(f, kLo), 180), t = kT == null ? Double.NaN : num(f, kT);
            if (!Double.isNaN(la) && !Double.isNaN(lo) && (la != 0 || lo != 0)) l.add(new double[]{la, lo, t, num(f, "nSpeed"), voltaje(f.optString("strOther")), num(f, "nMileage")});
        }
        if (l.size() > 1) l.sort((a, b) -> Double.compare(a[2], b[2]));
        return l;
    }
    // km del recorrido (se saltan los brincos de más de 5 km entre dos puntos: señal mala)
    static double km(List<double[]> l) {
        double m = 0;
        for (int i = 1; i < l.size(); i++) { double d = CubiRadares.metros(l.get(i - 1)[0], l.get(i - 1)[1], l.get(i)[0], l.get(i)[1]); if (d < 5000) m += d; }
        return m / 1000;
    }
}
