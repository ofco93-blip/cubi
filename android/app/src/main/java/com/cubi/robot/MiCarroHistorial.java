package com.cubi.robot;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.graphics.Color;
import android.location.Address;
import android.location.Geocoder;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import com.google.android.gms.maps.CameraUpdateFactory;
import com.google.android.gms.maps.GoogleMap;
import com.google.android.gms.maps.model.BitmapDescriptorFactory;
import com.google.android.gms.maps.model.LatLng;
import com.google.android.gms.maps.model.LatLngBounds;
import com.google.android.gms.maps.model.Marker;
import com.google.android.gms.maps.model.MarkerOptions;
import com.google.android.gms.maps.model.Polyline;
import com.google.android.gms.maps.model.PolylineOptions;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

// Visor del historial del rastreador (Mi Carro > Viajes): filtro por fecha y hora, ruta coloreada por velocidad,
// paradas, reproducción, resumen y lista de viajes. Solo lee del SinoTrack. Los puntos son
// {lat, lon, hora unix s, km/h, voltios, odómetro m} (ver SinoTrack.recorrido).
final class MiCarroHistorial {
    private static final int PARADA_S = 300, VIAJE_S = 1200, BRINCO_S = 1200, MAX_DIBUJO = 3000;
    private static final long MAX_MS = 31L * 86400000L + 3600000L;
    private static final double ANDA = 3;
    private static final int[] X = {1, 10, 60};
    private final MiCarroActivity a;
    private final LinearLayout box, datos, viajesBox;
    private final TextView bDesde, bHasta, bSolo, estado, bPlay, bVel, lectura;
    private final LinearLayout resumen;                          // cuadrícula 2x3 con los datos del rango
    private final TextView[] chips = new TextView[4];            // Hoy, Ayer, 7 días, Este mes
    private int atajoAct = 0;                                    // el chip de rango activo (-1 = rango escogido a mano)
    private final SeekBar barra;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<Object> marcas = new ArrayList<>();      // Polyline y Marker dibujados, para borrarlos
    private final Map<String, String> nombres = new HashMap<>();
    private List<double[]> todos = new ArrayList<>(), vista = new ArrayList<>(), rep = new ArrayList<>();
    private List<int[]> viajes = new ArrayList<>();
    private Marker cursor;
    private long desde, hasta;          // ms
    private boolean solo, jugando;
    private int consulta, vel;
    private double reloj;               // segundos unix por donde va la reproducción

    private final Runnable tic = new Runnable() {
        @Override public void run() {
            if (!jugando || rep.size() < 2) return;
            int i = barra.getProgress();
            if (i >= rep.size() - 1) { parar(); return; }
            reloj += 0.2 * X[vel];
            while (i < rep.size() - 1 && rep.get(i + 1)[2] <= reloj) i++;
            double frac = 0;
            if (i < rep.size() - 1) {
                double dt = rep.get(i + 1)[2] - rep.get(i)[2];
                if (rep.get(i + 1)[2] - reloj > 300) reloj = rep.get(i + 1)[2];     // hueco largo (parqueado): se salta
                else if (dt > 0) frac = Math.max(0, Math.min(1, (reloj - rep.get(i)[2]) / dt));
            }
            barra.setProgress(i);
            ponerCursor(i, frac);
            ui.postDelayed(this, 200);
        }
    };

    MiCarroHistorial(MiCarroActivity act, LinearLayout caja) {
        a = act; box = caja;
        box.addView(a.subtitulo("Del rastreador (GPS del carro)"));
        box.addView(a.nota("Todos los viajes del carro, con o sin tu celular. No trae % de batería."));
        // atajos
        LinearLayout at = new LinearLayout(a); at.setOrientation(LinearLayout.HORIZONTAL);
        String[] n = {"Hoy", "Ayer", "7 días", "Este mes"};
        for (int i = 0; i < n.length; i++) { final int k = i; chips[i] = a.chica(n[i], false, v -> atajo(k)); at.addView(chips[i]); }
        box.addView(at);
        // desde y hasta
        bDesde = a.pastilla("", 0x26ffffff, MiCarroActivity.TINTA); bHasta = a.pastilla("", 0x26ffffff, MiCarroActivity.TINTA);
        bDesde.setTextSize(13); bHasta.setTextSize(13);
        bDesde.setOnClickListener(v -> elegir(true)); bHasta.setOnClickListener(v -> elegir(false));
        LinearLayout f = new LinearLayout(a); f.setOrientation(LinearLayout.HORIZONTAL); f.setPadding(0, Math.round(6 * a.dp), 0, 0);
        f.addView(bDesde, new LinearLayout.LayoutParams(0, -2, 1));
        f.addView(new View(a), new LinearLayout.LayoutParams(Math.round(8 * a.dp), 1));
        f.addView(bHasta, new LinearLayout.LayoutParams(0, -2, 1));
        box.addView(f);
        bSolo = a.chica("", false, v -> { solo = !solo; pintarSolo(); if (!vista.isEmpty()) dibujar(); });
        LinearLayout g = new LinearLayout(a); g.setOrientation(LinearLayout.HORIZONTAL); g.setPadding(0, Math.round(8 * a.dp), 0, 0);
        g.addView(bSolo);
        g.addView(a.chica("Ver historial", true, v -> consultar()));
        box.addView(g);
        estado = a.fila("Elige el rango (máximo 31 días) y toca Ver historial.", MiCarroActivity.GRIS, 12);
        box.addView(estado);

        // lo que aparece cuando ya hay datos
        datos = new LinearLayout(a); datos.setOrientation(LinearLayout.VERTICAL); datos.setVisibility(View.GONE);
        resumen = new LinearLayout(a); resumen.setOrientation(LinearLayout.VERTICAL);
        datos.addView(resumen);
        bPlay = a.pastilla("", 0x330a84ff, 0xff4fc3ff); bPlay.setCompoundDrawables(a.ico(R.drawable.carro_play, 0xff4fc3ff, 18), null, null, null);   // dibujado, sin emoji
        { android.graphics.drawable.GradientDrawable fp = a.vidrio(0x330a84ff, 999); fp.setStroke(Math.max(1, Math.round(1.5f * a.dp)), 0xff4fc3ff); bPlay.setBackground(fp); }
        bPlay.setOnClickListener(v -> alternar());
        bVel = a.pastilla("x1", 0x26ffffff, MiCarroActivity.TINTA);
        bVel.setOnClickListener(v -> { vel = (vel + 1) % X.length; bVel.setText("x" + X[vel]); });
        barra = new SeekBar(a);
        barra.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean usuario) {
                if (p < rep.size()) { if (usuario) reloj = rep.get(p)[2]; ponerCursor(p, 0); }
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        LinearLayout r = new LinearLayout(a); r.setOrientation(LinearLayout.HORIZONTAL); r.setGravity(android.view.Gravity.CENTER_VERTICAL);
        r.addView(bPlay);
        r.addView(barra, new LinearLayout.LayoutParams(0, -2, 1));
        r.addView(bVel);
        datos.addView(r);
        lectura = a.fila("", MiCarroActivity.TINTA, 13);
        datos.addView(lectura);
        datos.addView(a.subtitulo("Viajes del rango"));
        viajesBox = new LinearLayout(a); viajesBox.setOrientation(LinearLayout.VERTICAL);
        datos.addView(viajesBox);
        box.addView(datos);

        Calendar c = Calendar.getInstance(); hasta = c.getTimeInMillis();
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
        desde = c.getTimeInMillis();
        etiquetas(); pintarSolo(); pintarAtajos();
    }

    // ---------- filtro ----------
    private static String fh(long ms) { return new java.text.SimpleDateFormat("d/MM HH:mm", Locale.US).format(new java.util.Date(ms)); }
    private static String hm(double s) { return new java.text.SimpleDateFormat("HH:mm", Locale.US).format(new java.util.Date((long) (s * 1000))); }
    private void etiquetas() { bDesde.setText("Desde " + fh(desde)); bHasta.setText("Hasta " + fh(hasta)); }
    private void pintarSolo() {
        bSolo.setText("Solo en movimiento");
        bSolo.setBackground(a.activo(solo));
    }
    private void pintarAtajos() { for (int i = 0; i < chips.length; i++) chips[i].setBackground(a.activo(i == atajoAct)); }
    private void atajo(int k) {
        Calendar c = Calendar.getInstance(); hasta = c.getTimeInMillis();
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
        if (k == 1) { hasta = c.getTimeInMillis(); c.add(Calendar.DAY_OF_MONTH, -1); }
        else if (k == 2) c.add(Calendar.DAY_OF_MONTH, -6);
        else if (k == 3) c.set(Calendar.DAY_OF_MONTH, 1);
        desde = c.getTimeInMillis();
        atajoAct = k; pintarAtajos();
        etiquetas(); consultar();
    }
    private void elegir(boolean inicio) {
        final Calendar c = Calendar.getInstance(); c.setTimeInMillis(inicio ? desde : hasta);
        new DatePickerDialog(a, AlertDialog.THEME_DEVICE_DEFAULT_DARK, (v, y, m, d) -> {
            c.set(y, m, d);
            new TimePickerDialog(a, AlertDialog.THEME_DEVICE_DEFAULT_DARK, (v2, h, mi) -> {
                c.set(Calendar.HOUR_OF_DAY, h); c.set(Calendar.MINUTE, mi); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
                if (inicio) desde = c.getTimeInMillis(); else hasta = c.getTimeInMillis();
                atajoAct = -1; pintarAtajos();
                etiquetas();
            }, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), true).show();
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).show();
    }

    // ---------- consulta (por trozos de un día) ----------
    private void consultar() {
        final String eq = a.pos == null ? "" : a.pos.equipo;
        if (eq.isEmpty()) { estado.setText("Todavía no sé cuál es el rastreador: espera a que cargue el carro."); return; }
        if (hasta <= desde) { estado.setText("El fin tiene que ser después del inicio."); return; }
        if (hasta - desde > MAX_MS) { estado.setText("Máximo 31 días por consulta."); return; }
        if (a.mapa == null) { estado.setText("Sin mapa de Google no se puede dibujar el historial."); return; }
        final int mia = ++consulta; final long d0 = desde / 1000, h0 = hasta / 1000;
        parar(); estado.setText("Trayendo el historial…");
        new Thread(() -> {
            SinoTrack.recorridoFallo.set(false);
            List<double[]> t = new ArrayList<>();
            final int dias = (int) Math.ceil((h0 - d0) / 86400.0);
            for (int k = 0; k < dias; k++) {
                if (mia != consulta) return;
                final int kk = k;
                a.runOnUiThread(() -> { if (mia == consulta) estado.setText("Trayendo el historial… día " + (kk + 1) + " de " + dias); });
                long x = d0 + k * 86400L, y = Math.min(x + 86400L, h0);
                for (double[] q : SinoTrack.recorrido(a, eq, x, y))
                    if (!Double.isNaN(q[2]) && (t.isEmpty() || q[2] > t.get(t.size() - 1)[2])) t.add(q);
            }
            final boolean fallo = SinoTrack.recorridoFallo.get();
            a.runOnUiThread(() -> {
                if (a.isFinishing() || mia != consulta) return;
                todos = t;
                if (t.size() < 2) {
                    limpiar(); datos.setVisibility(View.GONE);
                    estado.setText(fallo ? "No pude preguntarle al rastreador (sin red o falló el servidor)." : "No hay recorrido en ese rango.");
                    return;
                }
                estado.setText(t.size() + " puntos" + (fallo ? " · ojo: faltaron partes, vuelve a intentar" : ""));
                viajes = viajesDe(t);
                mostrar(d0, h0);
                pintarViajes(mia);
            });
        }).start();
    }

    // ---------- análisis ----------
    private static boolean mueve(double[] p) { return p[3] > ANDA; }
    private static List<double[]> trozo(List<double[]> l, double t0, double t1) {
        List<double[]> r = new ArrayList<>();
        for (double[] p : l) if (p[2] >= t0 && p[2] <= t1) r.add(p);
        return r;
    }
    // km por odómetro entre el primer y el último valor válido; si no sirve, por GPS
    private static double km(List<double[]> l) {
        double a0 = Double.NaN, a1 = Double.NaN;
        for (double[] p : l) if (!Double.isNaN(p[5]) && p[5] > 0) { if (Double.isNaN(a0)) a0 = p[5]; a1 = p[5]; }
        return !Double.isNaN(a0) && a1 > a0 ? (a1 - a0) / 1000 : SinoTrack.km(l);
    }
    // paradas: tramos quietos de al menos minS segundos, {primer punto quieto, primer punto andando (o el último)}
    private static List<int[]> paradas(List<double[]> l, int minS) {
        List<int[]> r = new ArrayList<>();
        int n = l.size(), i = 0;
        while (i < n) {
            if (mueve(l.get(i))) { i++; continue; }
            int j = i; while (j < n && !mueve(l.get(j))) j++;
            int fin = j < n ? j : n - 1;
            if (l.get(fin)[2] - l.get(i)[2] >= minS) r.add(new int[]{i, fin});
            i = j;
        }
        return r;
    }
    // viajes {primer punto, último punto}: se corta con cada parada de más de 20 min
    private static List<int[]> viajesDe(List<double[]> l) {
        List<int[]> r = new ArrayList<>();
        int ini = 0;
        for (int[] p : paradas(l, VIAJE_S)) { agregar(l, r, ini, p[0]); ini = p[1]; }
        agregar(l, r, ini, l.size() - 1);
        return r;
    }
    private static void agregar(List<double[]> l, List<int[]> r, int i, int j) {
        if (j <= i) return;
        List<double[]> s = l.subList(i, j + 1);
        boolean anda = false; for (double[] p : s) if (mueve(p)) { anda = true; break; }
        if (anda && km(s) >= 0.1) r.add(new int[]{i, j});
    }

    private void mostrar(double t0, double t1) {
        vista = trozo(todos, t0, t1);
        if (vista.size() < 2) { limpiar(); datos.setVisibility(View.GONE); estado.setText("Sin puntos en ese tramo."); return; }
        double max = 0, suma = 0, vmin = Double.NaN, vmax = Double.NaN; int nMov = 0; long andando = 0, prendido = 0;
        for (int i = 0; i < vista.size(); i++) {
            double[] p = vista.get(i);
            if (!Double.isNaN(p[3])) { max = Math.max(max, p[3]); if (mueve(p)) { suma += p[3]; nMov++; } }
            if (!Double.isNaN(p[4])) { vmin = Double.isNaN(vmin) ? p[4] : Math.min(vmin, p[4]); vmax = Double.isNaN(vmax) ? p[4] : Math.max(vmax, p[4]); }
            if (i > 0) {
                double[] q = vista.get(i - 1); double dt = p[2] - q[2];
                if (dt > 0 && dt <= 300) { if (mueve(q)) andando += dt; if (mueve(q) || (!Double.isNaN(q[4]) && q[4] >= SinoTrack.VOLT_PRENDIDO)) prendido += dt; }
            }
        }
        resumen.removeAllViews();
        String vv = Double.isNaN(vmin) ? "—" : MiCarroActivity.n1(vmin) + "–" + MiCarroActivity.n1(vmax) + " V";
        String[][] cel = {{"Distancia", MiCarroActivity.n1(km(vista)) + " km"}, {"En movimiento", MiCarroActivity.dur(andando * 1000)}, {"Encendido", MiCarroActivity.dur(prendido * 1000)},
                {"Vel. máx / prom.", Math.round(max) + " / " + (nMov > 0 ? Math.round(suma / nMov) : 0) + " km/h"}, {"Paradas > 5 min", String.valueOf(paradas(vista, PARADA_S).size())}, {"Batería 12 V", vv}};
        for (int f = 0; f < 2; f++) {
            LinearLayout fl = new LinearLayout(a); fl.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 3; c++) {
                String[] ce = cel[f * 3 + c];
                LinearLayout x = new LinearLayout(a); x.setOrientation(LinearLayout.VERTICAL); x.setPadding(0, Math.round(6 * a.dp), 0, Math.round(6 * a.dp));
                x.addView(a.texto(ce[1], 14, MiCarroActivity.TINTA, true)); x.addView(a.texto(ce[0], 11, MiCarroActivity.GRIS, false));
                fl.addView(x, new LinearLayout.LayoutParams(0, -2, 1));
            }
            resumen.addView(fl);
        }
        datos.setVisibility(View.VISIBLE);
        dibujar();
    }

    // ---------- mapa ----------
    private void limpiar() {
        for (Object o : marcas) { if (o instanceof Polyline) ((Polyline) o).remove(); else if (o instanceof Marker) ((Marker) o).remove(); }
        marcas.clear(); cursor = null; rep = new ArrayList<>();
    }
    // verde lento → amarillo → rojo rápido, en 8 escalones (cada escalón es una sola línea)
    private static int color(double v) {
        int b = Double.isNaN(v) ? 0 : (int) Math.max(0, Math.min(7, v / 12.5));
        return Color.HSVToColor(new float[]{120f - b * (120f / 7f), 0.9f, 1f});
    }
    private void cerrar(GoogleMap m, PolylineOptions o) { if (o != null) marcas.add(m.addPolyline(o)); }
    private void punto(GoogleMap m, double[] p, float tono, String titulo, String sub) {
        Marker k = m.addMarker(new MarkerOptions().position(new LatLng(p[0], p[1])).icon(BitmapDescriptorFactory.defaultMarker(tono)).title(titulo).snippet(sub));
        if (k != null) marcas.add(k);
    }
    private void dibujar() {
        GoogleMap m = a.mapa; if (m == null) return;
        parar(); limpiar(); a.quitarRecorrido();
        if (solo) { List<double[]> s = new ArrayList<>(); for (double[] p : vista) if (mueve(p)) s.add(p); rep = s; } else rep = vista;
        if (rep.size() < 2) { estado.setText("No hay puntos en movimiento en ese rango."); barra.setMax(0); return; }
        // para no ahogar el mapa: como mucho ~3000 puntos dibujados
        int paso = Math.max(1, (rep.size() + MAX_DIBUJO - 1) / MAX_DIBUJO);
        List<double[]> dib = new ArrayList<>();
        for (int i = 0; i < rep.size(); i += paso) dib.add(rep.get(i));
        if (dib.get(dib.size() - 1) != rep.get(rep.size() - 1)) dib.add(rep.get(rep.size() - 1));
        LatLngBounds.Builder bb = new LatLngBounds.Builder();
        PolylineOptions cur = null; int curC = 0; double[] prev = null;
        for (double[] q : dib) {
            LatLng x = new LatLng(q[0], q[1]); bb.include(x);
            if (prev != null) {
                boolean brinco = q[2] - prev[2] > BRINCO_S || CubiRadares.metros(prev[0], prev[1], q[0], q[1]) > 5000;
                if (brinco) { cerrar(m, cur); cur = null; }
                else {
                    int c = color(q[3]);
                    if (cur == null || c != curC) { cerrar(m, cur); cur = new PolylineOptions().width(7 * a.dp).color(c).zIndex(1).add(new LatLng(prev[0], prev[1])); curC = c; }
                    cur.add(x);
                }
            }
            prev = q;
        }
        cerrar(m, cur);
        for (int[] p : paradas(vista, PARADA_S)) {
            double[] s = vista.get(p[0]);
            punto(m, s, BitmapDescriptorFactory.HUE_ORANGE, "Parada " + hm(s[2]), MiCarroActivity.dur((long) ((vista.get(p[1])[2] - s[2]) * 1000)) + " quieto");
        }
        punto(m, rep.get(0), BitmapDescriptorFactory.HUE_GREEN, "Inicio " + hm(rep.get(0)[2]), "");
        punto(m, rep.get(rep.size() - 1), BitmapDescriptorFactory.HUE_RED, "Fin " + hm(rep.get(rep.size() - 1)[2]), "");
        try { m.animateCamera(CameraUpdateFactory.newLatLngBounds(bb.build(), Math.round(50 * a.dp))); } catch (Throwable ignored) { }
        barra.setMax(rep.size() - 1); barra.setProgress(0);
        reloj = rep.get(0)[2];
        ponerCursor(0, 0);
    }

    // ---------- reproducción ----------
    private void ponerCursor(int i, double frac) {
        GoogleMap m = a.mapa; if (m == null || i < 0 || i >= rep.size()) return;
        double[] p = rep.get(i), q = frac > 0 && i + 1 < rep.size() ? rep.get(i + 1) : p;
        LatLng ll = new LatLng(p[0] + (q[0] - p[0]) * frac, p[1] + (q[1] - p[1]) * frac);
        if (cursor == null) { cursor = m.addMarker(new MarkerOptions().position(ll).anchor(0.5f, 0.5f).zIndex(20).icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_AZURE))); if (cursor != null) marcas.add(cursor); }
        else cursor.setPosition(ll);
        lectura.setText(fh((long) (p[2] * 1000)) + " · " + Math.round(Double.isNaN(p[3]) ? 0 : p[3]) + " km/h" + (Double.isNaN(p[4]) ? "" : " · " + MiCarroActivity.n1(p[4]) + " V"));
        try { if (jugando && !m.getProjection().getVisibleRegion().latLngBounds.contains(ll)) m.animateCamera(CameraUpdateFactory.newLatLng(ll)); } catch (Throwable ignored) { }
    }
    private void alternar() {
        if (jugando) { parar(); return; }
        if (rep.size() < 2) return;
        if (barra.getProgress() >= rep.size() - 1) barra.setProgress(0);
        reloj = rep.get(barra.getProgress())[2];
        jugando = true; bPlay.setCompoundDrawables(a.ico(R.drawable.carro_pausa, 0xff4fc3ff, 18), null, null, null); ui.post(tic);
        a.bajar(true);                                    // la hoja baja sola para que se vea el mapa
    }
    void parar() { jugando = false; ui.removeCallbacks(tic); bPlay.setCompoundDrawables(a.ico(R.drawable.carro_play, 0xff4fc3ff, 18), null, null, null); }

    // ---------- viajes ----------
    private static String clave(double[] p) { return String.format(Locale.US, "%.3f,%.3f", p[0], p[1]); }
    private String lugar(double[] p) {
        synchronized (nombres) { String n = nombres.get(clave(p)); if (n != null) return n; }
        try {
            List<Address> as = new Geocoder(a, new Locale("es")).getFromLocation(p[0], p[1], 1);
            if (as == null) return "—";
            String n = "—";
            if (!as.isEmpty()) {
                Address d = as.get(0); String s = d.getLocality() != null ? d.getLocality() : d.getSubAdminArea() != null ? d.getSubAdminArea() : d.getAdminArea();
                if (s != null) { n = s; String b = d.getSubLocality() != null ? d.getSubLocality() : d.getThoroughfare(); if (b != null && !b.isEmpty() && b.length() <= 28) n = s + "|" + b; }   // "Ciudad|Barrio"
            }
            synchronized (nombres) { nombres.put(clave(p), n); }
            return n;
        } catch (Throwable e) { return "—"; }
    }
    private void pintarViajes(final int mia) {
        viajesBox.removeAllViews();
        if (viajes.isEmpty()) { viajesBox.addView(a.fila("No hubo viajes en ese rango.", MiCarroActivity.GRIS, 13)); return; }
        final List<TextView> filas = new ArrayList<>();
        for (int[] v : viajes) {
            final long t0 = (long) todos.get(v[0])[2], t1 = (long) todos.get(v[1])[2];
            TextView t = a.fila("", MiCarroActivity.TINTA, 13);
            t.setText(textoViaje(v, null));
            TextView fl = a.texto("›", 22, MiCarroActivity.GRIS, false); fl.setPadding(Math.round(12 * a.dp), 0, Math.round(4 * a.dp), 0);
            LinearLayout fv = new LinearLayout(a); fv.setOrientation(LinearLayout.HORIZONTAL); fv.setGravity(android.view.Gravity.CENTER_VERTICAL);
            fv.addView(t, new LinearLayout.LayoutParams(0, -2, 1)); fv.addView(fl);
            fv.setOnClickListener(x -> { desde = t0 * 1000; hasta = t1 * 1000; atajoAct = -1; pintarAtajos(); etiquetas(); mostrar(t0, t1); a.bajar(true); });
            viajesBox.addView(fv); filas.add(t);
        }
        viajesBox.addView(a.fila("Toca un viaje para verlo solo en el mapa.", MiCarroActivity.GRIS, 12));
        final List<int[]> vs = viajes; final List<double[]> pts = todos;
        new Thread(() -> {
            for (int i = 0; i < vs.size() && i < 40; i++) {
                if (mia != consulta) return;
                final int[] v = vs.get(i); final TextView t = filas.get(i);
                final String lugares = MiCarroActivity.corto(lugar(pts.get(v[0])), lugar(pts.get(v[1])));
                a.runOnUiThread(() -> { if (mia == consulta) t.setText(textoViaje(v, lugares)); });
            }
        }).start();
    }
    private String textoViaje(int[] v, String lugares) {
        double[] p0 = todos.get(v[0]), p1 = todos.get(v[1]);
        return fh((long) (p0[2] * 1000)) + " – " + hm(p1[2]) + " · " + MiCarroActivity.n1(km(todos.subList(v[0], v[1] + 1))) + " km · " + MiCarroActivity.dur((long) ((p1[2] - p0[2]) * 1000))
                + bateriaDe(p0[2], p1[2]) + (lugares == null ? "" : "\n" + lugares);
    }
    // si el celular midió ese mismo recorrido, su % de batería y kWh (el rastreador solo no los trae)
    private String bateriaDe(double s0, double s1) {
        for (CubiHistorial.Tramo x : CubiHistorialDisco.tramos(a)) {
            if (x.sinCelular || x.aprox || !x.conPorcentaje() || x.t1 < s0 * 1000 - 120000 || x.t0 > s1 * 1000 + 120000) continue;
            return " · " + Math.round(x.pct()) + " % · " + MiCarroActivity.n1(CubiHistorialDisco.kwh(a, x.pct())) + " kWh";
        }
        return "";
    }
}
