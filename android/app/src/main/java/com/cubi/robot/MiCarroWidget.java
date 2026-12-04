package com.cubi.robot;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.widget.RemoteViews;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Calendar;
import java.util.Locale;

// "Mi carro" en la pantalla de inicio, la revisión de fondo del rastreador y el aviso de "tu carro arrancó".
// La revisión corre cada ~2 min mientras CubiService esté prendido (y el aviso activado) y si no, cada ~15 min con
// JobScheduler (Android la junta con otras cosas: casi no gasta pila). Cada revisión también refresca el widget.
public class MiCarroWidget extends AppWidgetProvider {
    private static final int TAREA = 7307, AVISO = 7308;
    private static long revisado;

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        pintar(c);                                   // con lo último guardado, al instante
        programar(c);
        final PendingResult pr = goAsync();
        new Thread(() -> { try { revisar(c, true); } finally { pr.finish(); } }).start();
    }

    // el botón 🔄 del widget: vuelve a pedir la posición y el estado al rastreador (no toca ningún firmware)
    @Override
    public void onReceive(Context c, Intent i) {
        if (!"cubi.CARRO_ACTUALIZAR".equals(i.getAction())) { super.onReceive(c, i); return; }
        final PendingResult pr = goAsync();
        new Thread(() -> { try { revisar(c, true); } finally { pr.finish(); } }).start();
    }

    // "SOY YO": no vuelve a avisar hasta que el carro se parquee otra vez (receptor aparte, no exportado: otra app no
    // puede callar el aviso)
    public static class SoyYo extends android.content.BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            SinoTrack.prefs(c).edit().putBoolean("sinoSoyYo", true).apply();
            c.getSystemService(NotificationManager.class).cancel(AVISO);
        }
    }

    // ---------- la tarea de cada ~15 min ----------
    static void programar(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (!SinoTrack.configurado(c)) { js.cancel(TAREA); return; }
        if (js.getPendingJob(TAREA) != null) return;
        js.schedule(new JobInfo.Builder(TAREA, new ComponentName(c, Tarea.class))
                .setPeriodic(15 * 60000L).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build());
    }
    public static class Tarea extends JobService {
        @Override public boolean onStartJob(JobParameters p) {
            new Thread(() -> { try { revisar(getApplicationContext(), false); } finally { jobFinished(p, false); } }).start();
            return true;
        }
        @Override public boolean onStopJob(JobParameters p) { return false; }
    }

    // ---------- una revisión: pide la posición, guarda, avisa si hace falta y pinta el widget (en un hilo aparte) ----------
    static synchronized void revisar(Context c, boolean forzar) {
        long ahora = System.currentTimeMillis();
        if (!forzar && ahora - revisado < 50000) return;
        revisado = ahora;
        if (!SinoTrack.configurado(c)) { pintar(c); return; }
        SinoTrack.Posicion p = SinoTrack.ultima(c);
        if (p != null) {
            SinoTrack.prefs(c).edit().putString("sinoUltima", p.json().toString()).putLong("sinoUltimaEn", ahora).apply();
            vigilar(c, p);
            mapaChiquito(c, p);
        }
        pintar(c);
    }
    static SinoTrack.Posicion guardada(Context c) {
        try { return SinoTrack.Posicion.de(new JSONObject(SinoTrack.prefs(c).getString("sinoUltima", ""))); } catch (Exception e) { return null; }
    }

    // "con el carro" = Gigi o Mapi conectados por Bluetooth, o la pantalla del carro abierta hace menos de 60 s
    static boolean conElCarro() {
        CubiService s = CubiService.yo;
        return CubiMapi.listo() || (s != null && (s.conGigi() || System.currentTimeMillis() - s.carroViendo < 60000));
    }

    // un aviso por viaje: se rearma cuando el carro lleva más de 5 min parqueado
    private static void vigilar(Context c, SinoTrack.Posicion p) {
        SharedPreferences sp = SinoTrack.prefs(c);
        long ahora = System.currentTimeMillis();
        if (!p.andando() && p.prendido() != 1) {   // quieto y apagado (o sin saber): parqueado
            long desde = sp.getLong("sinoParoEn", 0);
            if (desde == 0) sp.edit().putLong("sinoParoEn", desde = ahora).apply();
            long pq = p.parqueadoDesde();
            if (ahora - desde > 5 * 60000 || (pq > 0 && ahora - pq > 5 * 60000)) sp.edit().putBoolean("sinoAvisado", false).putBoolean("sinoSoyYo", false).apply();
            return;
        }
        sp.edit().putLong("sinoParoEn", 0).apply();
        boolean fresca = ahora - p.tiempo * 1000 < 10 * 60000;   // una posición vieja (rastreador sin señal) no cuenta
        if (!sp.getBoolean("sinoAviso", true) || !fresca || sp.getBoolean("sinoAvisado", false) || sp.getBoolean("sinoSoyYo", false) || conElCarro()) return;
        sp.edit().putBoolean("sinoAvisado", true).apply();
        CubiCarroDatos.registrar(c, p.andando() ? "MOVIMIENTO_SIN_CEL" : "SINO aviso: el carro arrancó sin nadie conectado");
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("micarro", "Mi carro", NotificationManager.IMPORTANCE_HIGH));
        PendingIntent ver = PendingIntent.getActivity(c, 1, new Intent(c, MiCarroActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("vivo", true), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);   // "vivo": abre en la pestaña Carro con el recorrido de hoy refrescándose
        PendingIntent yo = PendingIntent.getBroadcast(c, 2, new Intent(c, SoyYo.class), PendingIntent.FLAG_IMMUTABLE);
        nm.notify(AVISO, new Notification.Builder(c, "micarro")
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(p.andando() ? "🚨 Tu carro se está moviendo" : "🚨 Tu carro arrancó")
                .setContentText(p.andando() ? "Se está moviendo y tú no vas en él. Va a " + p.vel + " km/h." : "Lo prendieron y tú no estás en él.")
                .setCategory(Notification.CATEGORY_ALARM)
                .setContentIntent(ver).setAutoCancel(true)
                .addAction(new Notification.Action.Builder((android.graphics.drawable.Icon) null, "VER DÓNDE VA", ver).build())
                .addAction(new Notification.Action.Builder((android.graphics.drawable.Icon) null, "SOY YO", yo).build())
                .build());
    }

    // ---------- el mapita del widget (Google Static Maps con la llave del usuario); solo se baja si el carro se movió ----------
    static File archivoMapa(Context c) { return new File(c.getCacheDir(), "micarro_mapa.png"); }
    private static void mapaChiquito(Context c, SinoTrack.Posicion p) {
        String k = CubiGoogle.llave(c);
        File f = archivoMapa(c);
        if (k.isEmpty()) { f.delete(); return; }
        SharedPreferences sp = SinoTrack.prefs(c);
        double la = sp.getFloat("sinoMapaLa", 0), lo = sp.getFloat("sinoMapaLo", 0);
        if (f.exists() && CubiRadares.metros(la, lo, p.lat, p.lon) < 30) return;
        try {
            String ll = String.format(Locale.US, "%.6f,%.6f", p.lat, p.lon);
            HttpURLConnection h = (HttpURLConnection) new URL("https://maps.googleapis.com/maps/api/staticmap?center=" + ll + "&zoom=16&size=160x160&scale=2&maptype=roadmap"
                    + "&style=element:geometry%7Ccolor:0x101b38&style=element:labels.text.fill%7Ccolor:0xc8d4f0&style=feature:road%7Celement:geometry%7Ccolor:0x2a3a66"
                    + "&markers=color:0xff9f43%7C" + ll + "&key=" + k).openConnection();
            h.setConnectTimeout(8000); h.setReadTimeout(10000);
            h.setRequestProperty("X-Android-Package", c.getPackageName());
            String hu = CubiGoogleApis.huella(c); if (!hu.isEmpty()) h.setRequestProperty("X-Android-Cert", hu);
            if (h.getResponseCode() != 200) { f.delete(); return; }
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            try (InputStream in = h.getInputStream()) { byte[] buf = new byte[8192]; for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n); }
            try (FileOutputStream o = new FileOutputStream(f)) { o.write(b.toByteArray()); }
            sp.edit().putFloat("sinoMapaLa", (float) p.lat).putFloat("sinoMapaLo", (float) p.lon).apply();
        } catch (Throwable t) { f.delete(); }
    }

    // ---------- textos que comparten el widget y la pantalla de Mi carro ----------
    static String hace(long ms) {
        long s = Math.max(0, (System.currentTimeMillis() - ms) / 1000);
        return s < 60 ? "hace " + s + " s" : s < 3600 ? "hace " + s / 60 + " min" : s < 86400 ? "hace " + s / 3600 + " h" : "hace " + s / 86400 + (s < 172800 ? " día" : " días");
    }
    static String hora(long ms) {
        Calendar c = Calendar.getInstance(); c.setTimeInMillis(ms);
        String h = String.format(Locale.US, "%d:%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE));
        Calendar hoy = Calendar.getInstance();
        return c.get(Calendar.DAY_OF_YEAR) == hoy.get(Calendar.DAY_OF_YEAR) && c.get(Calendar.YEAR) == hoy.get(Calendar.YEAR) ? h
                : String.format(Locale.US, "%d/%02d ", c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.MONTH) + 1) + h;
    }

    // ---------- pintar todos los widgets ----------
    static void pintar(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        int[] ids = m.getAppWidgetIds(new ComponentName(c, MiCarroWidget.class));
        if (ids.length == 0) return;
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.mi_carro_widget);
        SinoTrack.Posicion p = guardada(c);
        File f = archivoMapa(c);
        Bitmap b = f.exists() ? BitmapFactory.decodeFile(f.getPath()) : null;
        if (b != null) v.setImageViewBitmap(R.id.wMapa, b); else v.setImageViewResource(R.id.wMapa, R.drawable.carro_ora);
        if (!SinoTrack.configurado(c)) {
            v.setTextViewText(R.id.wEstado, "Mi carro"); v.setTextColor(R.id.wPunto, 0xff8890a8);
            v.setTextViewText(R.id.wGrande, "Sin conectar"); v.setTextViewText(R.id.wChico, "Conecta el rastreador en la app");
        } else if (p == null) {
            v.setTextViewText(R.id.wEstado, "Mi carro"); v.setTextColor(R.id.wPunto, 0xff8890a8);
            v.setTextViewText(R.id.wGrande, "…"); v.setTextViewText(R.id.wChico, "Buscando el carro");
        } else if (p.andando()) {
            v.setTextViewText(R.id.wEstado, "Andando"); v.setTextColor(R.id.wPunto, 0xff30d158);
            v.setTextViewText(R.id.wGrande, p.vel + " km/h"); v.setTextViewText(R.id.wChico, hace(p.tiempo * 1000));
        } else {
            long d = p.parqueadoDesde();
            boolean on = p.prendido() == 1;
            v.setTextViewText(R.id.wEstado, on ? "Prendido" : p.prendido() == 0 ? "Apagado" : "Parqueado"); v.setTextColor(R.id.wPunto, on ? 0xff30d158 : 0xffff9f43);
            v.setTextViewText(R.id.wGrande, d > 0 ? hace(d) : "Quieto");
            v.setTextViewText(R.id.wChico, d > 0 ? "desde las " + hora(d) : "visto " + hace(p.tiempo * 1000));
        }
        v.setOnClickPendingIntent(R.id.wTodo, PendingIntent.getActivity(c, 3, new Intent(c, MiCarroActivity.class), PendingIntent.FLAG_IMMUTABLE));
        v.setOnClickPendingIntent(R.id.wActualizar, PendingIntent.getBroadcast(c, 4, new Intent(c, MiCarroWidget.class).setAction("cubi.CARRO_ACTUALIZAR"), PendingIntent.FLAG_IMMUTABLE));
        m.updateAppWidget(ids, v);
    }

    static boolean avisoActivo(Context c) { return SinoTrack.prefs(c).getBoolean("sinoAviso", true); }
}
