package com.cubi.robot;

import android.app.Activity;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// "Ir con Mascota": recibe una ubicación que se abre (geo:, como Maps y Waze) o se comparte (el texto con enlace de
// Google Maps o Waze) y la deja de destino. No muestra nada en el celular: con Android Auto conectado la pantalla del
// carro arranca la ruta; sin él, queda puesta para cuando se conecte.
public class IrActivity extends Activity {
    private static final String NUM = "(-?\\d{1,3}(?:\\.\\d+)?)", PUNTO = "-?\\d+(\\.\\d+)?\\s*,\\s*-?\\d+(\\.\\d+)?";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        final Context c = getApplicationContext();
        final Intent i = getIntent();
        final String txt = Intent.ACTION_SEND.equals(i.getAction()) ? i.getStringExtra(Intent.EXTRA_TEXT) : null;
        if (txt != null && txt.matches("(?s).*https://(open\\.spotify\\.com|spotify\\.link)/.*")) { lista(c, txt); finish(); return; }
        if (CubiService.yo == null) try {
            Intent s = new Intent(c, CubiService.class);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(s); else startService(s);
        } catch (Exception ignored) { }
        new Thread(() -> {
            String[] l = null;
            try {
                if (Intent.ACTION_SEND.equals(i.getAction())) l = compartido(i.getStringExtra(Intent.EXTRA_TEXT));
                else if (i.getData() != null) l = lugar(i.getData().getEncodedSchemeSpecificPart());
            } catch (Exception ignored) { }
            final String[] ll = l;
            new Handler(Looper.getMainLooper()).post(() -> poner(c, ll, 0));
        }).start();
        finish();
    }

    // una lista compartida desde Spotify (un Daily Mix, por ejemplo): queda en "Tus listas" del carro
    private static void lista(Context c, String txt) {
        new Thread(() -> {
            String n = null;
            try {
                String uri = SpotifyApi.uriDe(txt);
                Matcher corto = Pattern.compile("https://spotify\\.link/[A-Za-z0-9]+").matcher(txt);
                if (uri == null && corto.find()) {                   // el enlace corto lleva al largo
                    HttpURLConnection h = (HttpURLConnection) new URL(corto.group()).openConnection();
                    h.setConnectTimeout(8000); h.setReadTimeout(8000); h.getResponseCode();
                    uri = SpotifyApi.uriDe(h.getURL().toString()); h.disconnect();
                }
                if (uri != null) n = SpotifyApi.guardarMezcla(c, uri);
            } catch (Exception ignored) { }
            final String m = n == null ? "Comparte una lista, un álbum o un artista de Spotify" : n + " quedó en tus listas del carro";
            new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(c, m, Toast.LENGTH_LONG).show());
        }).start();
    }

    private static void poner(Context c, String[] l, int intento) {
        if (l == null) { Toast.makeText(c, "No encontré una ubicación ahí", Toast.LENGTH_LONG).show(); return; }
        CubiService s = CubiService.yo;
        if (s == null) {                                             // el servicio apenas está arrancando
            if (intento < 20) new Handler(Looper.getMainLooper()).postDelayed(() -> poner(c, l, intento + 1), 250);
            else Toast.makeText(c, "Abre Mascota Auto y vuelve a intentarlo", Toast.LENGTH_LONG).show();
            return;
        }
        boolean conPunto = l[1] != null;
        String nombre = conPunto && l[0].equals(l[1]) ? "Ubicación" : l[0].replace('\t', ' ').replace('\n', ' ');
        s.destino(conPunto ? l[1] : l[0], nombre);
        if (conPunto) CubiCarro.Buscar.usado(c, new String[]{nombre, "", l[1].replace(" ", "")});
        boolean carro = s.enCarro();
        Toast.makeText(c, carro ? "Vamos a " + nombre + ": míralo en el carro" : nombre + " queda listo para cuando conectes el carro", Toast.LENGTH_LONG).show();
        if (carro) avisarCarro(c, nombre);
    }

    // Si en el carro hay otra app a la vista, Android Auto no deja abrirse sola a Mascota: sale un aviso y al tocarlo se abre.
    private static void avisarCarro(Context c, String nombre) {
        if (System.currentTimeMillis() - (CubiService.yo == null ? 0 : CubiService.yo.carroViendo) < 3000) return;   // ya se está viendo
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(new NotificationChannel("ir", "Ir con Mascota", NotificationManager.IMPORTANCE_HIGH));
            PendingIntent abrir = androidx.car.app.notification.CarPendingIntent.getCarApp(c, 31, new Intent().setComponent(new ComponentName(c, CubiCarroDatos.class)), PendingIntent.FLAG_UPDATE_CURRENT);
            androidx.core.app.NotificationManagerCompat.from(c).notify(31, new androidx.core.app.NotificationCompat.Builder(c, "ir")
                    .setSmallIcon(R.drawable.ic_launcher).setContentTitle("Ir a " + nombre).setContentText("Toca para verlo en Mascota Auto")
                    .setAutoCancel(true).setTimeoutAfter(60000)
                    .extend(new androidx.car.app.notification.CarAppExtender.Builder().setContentIntent(abrir).setImportance(NotificationManager.IMPORTANCE_HIGH).build())
                    .build());
        } catch (Throwable t) { CubiCarroDatos.registrar(c, "IR aviso: " + t.getClass().getSimpleName()); }
    }

    // Lo que va después de "geo:" o "google.navigation:" (sin decodificar) → {nombre, "lat,lon" o null}; null si no hay nada.
    // "0,0?q=el sitio", "lat,lon", "lat,lon?z=15", "lat,lon?q=lat,lon(nombre)", "q=lat,lon&mode=d"…
    static String[] lugar(String s) {
        if (s == null) return null;
        int i = s.indexOf('?');
        String antes = i >= 0 ? s.substring(0, i) : s.startsWith("q=") || s.contains("&q=") ? "" : s, q = "";
        antes = Uri.decode(antes).trim();
        if (antes.indexOf(';') >= 0) antes = antes.substring(0, antes.indexOf(';'));   // "lat,lon;u=35" (precisión)
        for (String p : (i >= 0 ? s.substring(i + 1) : s).split("&")) if (p.startsWith("q=")) { q = Uri.decode(p.substring(2).replace('+', ' ')).trim(); break; }
        String punto = antes.matches(PUNTO) && !antes.matches("0+(\\.0+)?\\s*,\\s*0+(\\.0+)?") ? antes : null;
        int par = q.indexOf('(');
        if (par > 0 && q.endsWith(")") && q.substring(0, par).trim().matches(PUNTO)) { punto = q.substring(0, par).trim(); q = q.substring(par + 1, q.length() - 1).trim(); }
        else if (q.matches(PUNTO)) punto = q;                        // el punto de "q" es el del sitio; el de antes puede ser solo el centro del mapa
        if (q.isEmpty()) q = punto;
        return q == null || q.isEmpty() ? null : new String[]{q, punto};
    }

    // El texto de Compartir: "Nombre\nDirección\nhttps://maps.app.goo.gl/…". El enlace corto se sigue hasta que traiga el punto.
    private static String[] compartido(String t) throws Exception {
        if (t == null) return null;
        Matcher m = Pattern.compile("(https?://|geo:)\\S+").matcher(t);
        String url = m.find() ? m.group() : "", texto = t.replace(url, "").trim().replaceAll("\\s*\\n\\s*", ", ");
        if (url.startsWith("geo:")) return lugar(url.substring(4));
        String[] l = null;
        for (int k = 0; k < 5 && !url.isEmpty() && deMapas(url); k++) {
            l = enlace(url);
            if (l != null && l[1] != null) break;
            HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
            h.setInstanceFollowRedirects(false); h.setConnectTimeout(8000); h.setReadTimeout(8000);
            String sig = h.getHeaderField("Location"); h.disconnect();
            if (sig == null) break;
            url = new URL(new URL(url), sig).toString();
        }
        if (!url.isEmpty() && !deMapas(url)) return null;            // un enlace de otra cosa no es una ubicación
        if (l == null) return texto.isEmpty() || texto.length() > 200 ? null : new String[]{texto, texto.matches(PUNTO) ? texto : null};
        if (!texto.isEmpty() && texto.length() <= 200 && (l[1] == null || l[0].equals(l[1]))) l[0] = texto;
        return l;
    }
    static boolean deMapas(String url) {
        String h = Uri.parse(url).getHost();
        return h != null && h.matches("(maps\\.app\\.goo\\.gl|goo\\.gl|((www|maps)\\.)?google\\.com?(\\.[a-z]{2})?|((www|ul)\\.)?waze\\.com)");
    }
    // Un enlace largo de Google Maps o Waze → {nombre, punto}
    static String[] enlace(String url) {
        String u = Uri.decode(url), nombre = "", punto = null;
        Matcher p = Pattern.compile("/place/([^/@?]+)").matcher(url);
        if (p.find()) nombre = Uri.decode(p.group(1).replace('+', ' ')).trim();
        Matcher q = Pattern.compile("[?&](?:q|query|destination|daddr)=([^&#]+)").matcher(url);
        if (nombre.isEmpty() && q.find()) nombre = Uri.decode(q.group(1).replace('+', ' ')).trim();
        for (String r : new String[]{"!3d" + NUM + "!4d" + NUM, "[?&](?:q|query|destination|daddr|ll)=(?:loc:)?" + NUM + ",[+ ]*" + NUM, "/(?:search|place)/" + NUM + ",[+ ]*" + NUM, "@" + NUM + "," + NUM}) {
            Matcher m = Pattern.compile(r).matcher(u);
            if (m.find()) { punto = m.group(1) + "," + m.group(2); break; }
        }
        if (nombre.isEmpty() || nombre.matches(PUNTO)) nombre = punto;
        return nombre == null ? null : new String[]{nombre, punto};
    }

    // "ok", o el caso que falló (va a la caja negra al conectar el carro, como las otras). Lugares inventados.
    static String autoprueba() {
        String[][] casos = {
            {"g", "1.5,-2.5", "1.5,-2.5", "1.5,-2.5"}, {"g", "0,0?q=Parque+Central", "Parque Central", null},
            {"g", "1.5,-2.5?z=15", "1.5,-2.5", "1.5,-2.5"}, {"g", "0,0?q=1.5,-2.5(Mi%20sitio)", "Mi sitio", "1.5,-2.5"},
            {"g", "1.5,-2.5?q=1.5%2C-2.5%28A%20%26%20B%29", "A & B", "1.5,-2.5"}, {"g", "q=1.5,-2.5&mode=d", "1.5,-2.5", "1.5,-2.5"}, {"g", "q=Parque+Central", "Parque Central", null},
            {"e", "https://www.google.com/maps/place/El+Sitio/@9,9,17z/data=!3d1.5!4d-2.5", "El Sitio", "1.5,-2.5"},
            {"e", "https://maps.google.com/?q=1.5,-2.5", "1.5,-2.5", "1.5,-2.5"}, {"e", "https://www.waze.com/ul?ll=1.5%2C-2.5&navigate=yes", "1.5,-2.5", "1.5,-2.5"}};
        for (String[] k : casos) {
            String[] r = k[0].equals("g") ? lugar(k[1]) : enlace(k[1]);
            if (r == null || !k[2].equals(r[0]) || !java.util.Objects.equals(k[3], r[1])) return "FALLA con " + k[1];
        }
        return deMapas("https://maps.app.goo.gl/x") && !deMapas("https://google.com.malo.net/x") ? "ok" : "FALLA deMapas";
    }
}
