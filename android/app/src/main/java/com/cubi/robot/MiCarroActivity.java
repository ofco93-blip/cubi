package com.cubi.robot;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.android.gms.maps.CameraUpdateFactory;
import com.google.android.gms.maps.GoogleMap;
import com.google.android.gms.maps.MapView;
import com.google.android.gms.maps.model.BitmapDescriptorFactory;
import com.google.android.gms.maps.model.LatLng;
import com.google.android.gms.maps.model.LatLngBounds;
import com.google.android.gms.maps.model.MapStyleOptions;
import com.google.android.gms.maps.model.Marker;
import com.google.android.gms.maps.model.MarkerOptions;
import com.google.android.gms.maps.model.Polyline;
import com.google.android.gms.maps.model.PolylineOptions;

import java.util.Calendar;
import java.util.List;
import java.util.Locale;

// ¿Dónde está mi carro? El mapa de Google (si el usuario puso su llave) con el carro donde lo vio el rastreador
// SinoTrack, y abajo una hoja de vidrio: si está parqueado o andando, qué tan lejos está, ir caminando o en carro, y el
// recorrido del día. Se refresca cada 20 s mientras esté a la vista.
public class MiCarroActivity extends Activity {
    private static final int FONDO = 0xff0b0f1e, NARANJA = 0xffff9f43, VERDE = 0xff30d158, TINTA = 0xfff5f7ff, GRIS = 0xff9aa3bf;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private MapView vista;
    private GoogleMap mapa;
    private LinearLayout hoja;
    private Marker carro;
    private Polyline linea;
    private TextView chip, lejos, hoyKm, aviso, bRecorrido, crudo, bateria, hoyEnergia;
    private TextView[] dias;
    private SinoTrack.Posicion pos;
    private boolean verRecorrido, encuadrado, kmPedido;
    private int dia;                    // 0 hoy, 1 ayer, 2 otro día
    private long otroDia;
    private float dp;

    private final Runnable cada = new Runnable() {
        @Override public void run() { refrescar(); pintarEnergia(); ui.postDelayed(this, 20000); }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        dp = getResources().getDisplayMetrics().density;
        getWindow().setStatusBarColor(FONDO);
        getWindow().setNavigationBarColor(FONDO);
        FrameLayout raiz = new FrameLayout(this);
        raiz.setBackgroundColor(FONDO);

        if (CubiGoogle.puede(this)) {          // la llave ya quedó puesta adentro de puede()
            try {
                vista = new MapView(this);
                vista.onCreate(b == null ? null : b.getBundle("mapa"));
                raiz.addView(vista, new FrameLayout.LayoutParams(-1, -1));
                vista.getMapAsync(m -> {
                    mapa = m;
                    try { m.setMapStyle(new MapStyleOptions(CubiGoogle.ESTILO)); } catch (Throwable t) { }
                    try { if (puedoUbicar()) m.setMyLocationEnabled(true); } catch (Throwable t) { }
                    m.getUiSettings().setMapToolbarEnabled(false);
                    ajustarPadding();
                    pintarMapa();
                });
            } catch (Throwable t) { vista = null; }
        }

        LinearLayout hoja = new LinearLayout(this);
        hoja.setOrientation(LinearLayout.VERTICAL);
        int p = Math.round(18 * dp);
        hoja.setPadding(p, p, p, p);
        hoja.setBackground(vidrio(0xeb141a30, 28));
        FrameLayout.LayoutParams lh = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        lh.setMargins(Math.round(10 * dp), 0, Math.round(10 * dp), Math.round(12 * dp));
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(hoja);
        raiz.addView(sv, lh);
        this.hoja = hoja;
        sv.addOnLayoutChangeListener((v, l, t, rr, bb, ol, ot, orr, ob) -> { if (t != ot) { ajustarPadding(); pintarMapa(); } });

        String nom = getSharedPreferences("cubi", 0).getString("carroNombre", "");
        hoja.addView(texto(nom.isEmpty() ? "Mi carro" : nom, 26, TINTA, true));   // el nombre que se le puso en Conexiones
        aviso = texto(vista == null ? (CubiGoogle.llave(this).isEmpty() ? "Sin llave de Google no hay mapa: pon la tuya en Conexiones." : "Falta aceptar los términos de Google en Conexiones para ver el mapa.") : "", 13, GRIS, false);
        aviso.setVisibility(vista == null ? View.VISIBLE : View.GONE);
        hoja.addView(aviso);
        // las dos tarjetas de energía: batería y autonomía, y lo de hoy (salen del historial guardado en el celular)
        bateria = texto("", 14, TINTA, false); hoyEnergia = texto("", 14, TINTA, false);
        for (TextView t : new TextView[]{bateria, hoyEnergia}) {
            t.setPadding(Math.round(12 * dp), Math.round(8 * dp), Math.round(12 * dp), Math.round(8 * dp));
            t.setBackground(vidrio(0x1fffffff, 14));
            LinearLayout.LayoutParams lt = new LinearLayout.LayoutParams(-1, -2); lt.topMargin = Math.round(8 * dp);
            hoja.addView(t, lt);
        }
        pintarEnergia();

        LinearLayout fila = new LinearLayout(this);
        fila.setOrientation(LinearLayout.HORIZONTAL);
        fila.setPadding(0, Math.round(10 * dp), 0, 0);
        chip = pastilla("Buscando el carro…", 0x26ffffff, TINTA);
        chip.setSingleLine(true); chip.setEllipsize(android.text.TextUtils.TruncateAt.END);
        fila.addView(chip, new LinearLayout.LayoutParams(0, -2, 1));
        // volver a preguntarle al rastreador ya mismo
        TextView act = pastilla("🔄", 0x26ffffff, TINTA);
        act.setContentDescription("Actualizar");
        act.setOnClickListener(v -> { chip.setText("Preguntando al rastreador…"); refrescar(); });
        LinearLayout.LayoutParams la = new LinearLayout.LayoutParams(-2, -2); la.leftMargin = Math.round(8 * dp);
        fila.addView(act, la);
        hoja.addView(fila);
        lejos = texto("", 15, TINTA, false); lejos.setPadding(0, Math.round(10 * dp), 0, 0);
        hoja.addView(lejos);
        hoyKm = texto("", 13, GRIS, false);
        hoja.addView(hoyKm);

        LinearLayout ir = new LinearLayout(this);
        ir.setOrientation(LinearLayout.HORIZONTAL);
        ir.setPadding(0, Math.round(14 * dp), 0, 0);
        ir.addView(boton("🚶 Caminando", true, v -> navegar("w")), new LinearLayout.LayoutParams(0, -2, 1));
        View hueco = new View(this); ir.addView(hueco, new LinearLayout.LayoutParams(Math.round(10 * dp), 1));
        ir.addView(boton("🚕 En carro", false, v -> navegar("d")), new LinearLayout.LayoutParams(0, -2, 1));
        hoja.addView(ir);

        bRecorrido = boton("Recorrido", false, v -> { verRecorrido = !verRecorrido; pintarDias(); cargarRecorrido(); });
        LinearLayout ir2 = new LinearLayout(this);
        ir2.setOrientation(LinearLayout.HORIZONTAL);
        ir2.setPadding(0, Math.round(10 * dp), 0, 0);
        ir2.addView(bRecorrido, new LinearLayout.LayoutParams(0, -2, 1));
        ir2.addView(new View(this), new LinearLayout.LayoutParams(Math.round(10 * dp), 1));
        // ver el carro en la app de Google Maps (sirve aunque no haya llave para el mapa de aquí)
        ir2.addView(boton("🗺️ Google Maps", vista == null, v -> verEnMaps()), new LinearLayout.LayoutParams(0, -2, 1));
        hoja.addView(ir2);
        LinearLayout fd = new LinearLayout(this);
        fd.setOrientation(LinearLayout.HORIZONTAL);
        fd.setPadding(0, Math.round(10 * dp), 0, 0);
        String[] nd = {"Hoy", "Ayer", "Otro día"};
        dias = new TextView[3];
        for (int i = 0; i < 3; i++) {
            final int k = i;
            dias[i] = pastilla(nd[i], 0x26ffffff, TINTA);
            dias[i].setOnClickListener(v -> elegirDia(k));
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-2, -2); l.rightMargin = Math.round(8 * dp);
            fd.addView(dias[i], l);
        }
        hoja.addView(fd);
        pintarDias();
        // lo que dice el rastreador tal cual (estado del carro, alarmas): para ver qué cambia al prender y apagar
        crudo = texto("", 11, GRIS, false); crudo.setPadding(0, Math.round(12 * dp), 0, 0); crudo.setTextIsSelectable(true);
        hoja.addView(crudo);

        setContentView(raiz);
        pos = MiCarroWidget.guardada(this);      // lo último que se supo, mientras llega lo nuevo
        pintar();
        if (!SinoTrack.configurado(this)) chip.setText("Conecta el rastreador en Mascota Auto");
    }

    // ---------- piezas de la hoja ----------
    private GradientDrawable vidrio(int color, float radio) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color); g.setCornerRadius(radio * dp); g.setStroke(Math.max(1, Math.round(dp)), 0x29ffffff);
        return g;
    }
    private void ajustarPadding() {
        if (mapa == null || hoja == null || !(hoja.getParent() instanceof View) || ((View) hoja.getParent()).getHeight() == 0) return;
        mapa.setPadding(0, Math.round(40 * dp), 0, ((View) hoja.getParent()).getHeight() + Math.round(12 * dp));
    }
    private TextView texto(String s, float sp, int color, boolean negrita) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        if (negrita) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
    private TextView pastilla(String s, int fondo, int color) {
        TextView t = texto(s, 14, color, false);
        t.setPadding(Math.round(12 * dp), Math.round(6 * dp), Math.round(12 * dp), Math.round(6 * dp));
        t.setBackground(vidrio(fondo, 999));
        return t;
    }
    private TextView boton(String s, boolean principal, View.OnClickListener al) {
        TextView t = texto(s, 16, principal ? Color.WHITE : TINTA, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, Math.round(13 * dp), 0, Math.round(13 * dp));
        t.setBackground(vidrio(principal ? 0xff0a84ff : 0x24ffffff, 16));
        t.setOnClickListener(al);
        return t;
    }
    private void pintarDias() {
        bRecorrido.setText(verRecorrido ? "Ocultar recorrido" : "Recorrido");
        for (int i = 0; i < 3; i++) {
            dias[i].setVisibility(verRecorrido ? View.VISIBLE : View.GONE);
            dias[i].setBackground(vidrio(i == dia ? 0xff0a84ff : 0x26ffffff, 999));
        }
        if (otroDia > 0) dias[2].setText(String.format(Locale.US, "%1$td/%1$tm", otroDia));
    }
    private void elegirDia(int k) {
        if (k < 2) { dia = k; pintarDias(); cargarRecorrido(); return; }
        Calendar c = Calendar.getInstance(); if (otroDia > 0) c.setTimeInMillis(otroDia);
        DatePickerDialog d = new DatePickerDialog(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK, (v, y, m, dd) -> {
            Calendar x = Calendar.getInstance(); x.set(y, m, dd, 12, 0, 0);
            otroDia = x.getTimeInMillis(); dia = 2; pintarDias(); cargarRecorrido();
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH));
        d.getDatePicker().setMaxDate(System.currentTimeMillis());
        d.show();
    }

    // ---------- tarjetas de energía ----------
    private static String n1(double v) { return String.format(Locale.US, "%.1f", v).replace('.', ','); }
    private static String km0(double v) { return Double.isNaN(v) || v <= 0 ? "—" : Math.round(v) + " km"; }

    // Batería y autonomía (lo último que mandó el carro por Android Auto) y Hoy (del historial). Si el carro no ha dado datos, lo dice.
    private void pintarEnergia() {
        SharedPreferences p = getSharedPreferences("cubi", 0);
        try { CubiHistorialDisco.tic(this); } catch (Throwable ignored) { }     // cierra el tramo o la carga que ya se acabó
        long hora = p.getLong("energia_hora", 0);
        if (hora == 0 || !p.contains("energia_soc")) bateria.setText("Batería: sin dato todavía. Llega por Android Auto cuando el celular está conectado al carro.");
        else {
            double cap = p.getFloat("energia_capacidad", 58.3f), soc = p.getFloat("energia_soc", 0), queda = soc / 100 * cap;
            double rango = p.getFloat("energia_rango", Float.NaN) * CubiCarro.Lienzo.WLTP_DE_NEDC;     // la del carro, en WLTP
            double[] hy = CubiHistorialDisco.hoy(this);
            double cHoy = CubiHistorial.consumo(hy[2], hy[3]), cGen = CubiHistorialDisco.consumoGeneral(this);
            StringBuilder s = new StringBuilder("🔋 " + Math.round(soc) + " % · " + n1(queda) + " de " + n1(cap) + " kWh · último dato " + MiCarroWidget.hace(hora));
            s.append("\nAutonomía: carro ").append(km0(rango)).append(" · hoy ").append(km0(queda / cHoy * 100)).append(" · promedio ").append(km0(queda / cGen * 100));
            double kw = p.getFloat("energia_kw", Float.NaN);
            if (p.getBoolean("energia_cargando", false) && System.currentTimeMillis() - hora < 15 * 60000L) {
                s.append("\n⚡ Cargando");
                if (kw > 0.3) { double h = (cap - queda) / kw; s.append(' ').append(n1(kw)).append(" kW · lleno en ").append((int) h).append(" h ").append(String.format(Locale.US, "%02d", (int) (h * 60) % 60)).append(" min"); }
            }
            bateria.setText(s);
        }
        double[] hy = CubiHistorialDisco.hoy(this);
        double c = CubiHistorial.consumo(hy[2], hy[3]);
        hoyEnergia.setText(hy[0] < 0.1 ? "Hoy: sin recorridos guardados"
                : "Hoy: " + n1(hy[0]) + " km · " + Math.round(hy[1]) + " % gastado · " + n1(hy[2]) + " kWh · " + (Double.isNaN(c) ? "—" : n1(c)) + " kWh/100 km" + (hy[0] > hy[3] + 0.05 ? " (parte aprox.)" : ""));
    }

    // ---------- datos ----------
    private void refrescar() {
        if (!SinoTrack.configurado(this)) return;
        new Thread(() -> {
            SinoTrack.Posicion p = SinoTrack.ultima(this);
            if (p != null) SinoTrack.prefs(this).edit().putString("sinoUltima", p.json().toString()).putLong("sinoUltimaEn", System.currentTimeMillis()).apply();
            String err = SinoTrack.ultimoError;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                if (p != null) pos = p;
                else if (pos == null) chip.setText("No pude ver el carro: " + err);
                pintar();
                if (p != null && !kmPedido) { kmPedido = true; kmDeHoy(); }
            });
            MiCarroWidget.pintar(this);
        }).start();
    }

    private void pintar() {
        if (pos == null) return;
        if (pos.andando()) {
            chip.setText("Andando " + pos.vel + " km/h");
            chip.setBackground(vidrio(0x3330d158, 999)); chip.setTextColor(VERDE);
        } else {
            long d = pos.parqueadoDesde();
            if (pos.prendido() == 1) {   // prendido pero quieto (en un trancón, esperando a alguien)
                chip.setText("Prendido · quieto" + (d > 0 ? " desde las " + MiCarroWidget.hora(d) : ""));
                chip.setBackground(vidrio(0x3330d158, 999)); chip.setTextColor(VERDE);
            } else {
                chip.setText((pos.prendido() == 0 ? "Apagado · parqueado " : "Parqueado ") + (d > 0 ? MiCarroWidget.hace(d) + " · desde las " + MiCarroWidget.hora(d) : "· visto " + MiCarroWidget.hace(pos.tiempo * 1000)));
                chip.setBackground(vidrio(0x33ff9f43, 999)); chip.setTextColor(NARANJA);
            }
        }
        crudo.setText("Último reporte del rastreador: " + MiCarroWidget.hace(pos.tiempo * 1000) + " (" + MiCarroWidget.hora(pos.tiempo * 1000) + ")"
                + (pos.detalle.isEmpty() ? "" : "\nEstados: " + pos.detalle + (pos.prendido() < 0 ? "" : "  · motor " + (pos.prendido() == 1 ? "prendido" : "apagado"))));
        Location yo = dondeEstoy();
        if (yo != null) {
            double m = CubiRadares.metros(yo.getLatitude(), yo.getLongitude(), pos.lat, pos.lon);
            lejos.setText(m < 30 ? "Estás junto a tu carro" : "A " + (m < 1000 ? Math.round(m / 10) * 10 + " m" : CubiGoogleApis.km(m)) + " de ti");
        } else lejos.setText(puedoUbicar() ? "" : "Dale permiso de ubicación a la app para saber qué tan lejos está.");
        pintarMapa();
    }

    private void pintarMapa() {
        if (mapa == null || pos == null) return;
        LatLng ll = new LatLng(pos.lat, pos.lon);
        try {
            if (carro == null) {
                int col = SinoTrack.prefs(this).getInt("carroAuto", 1); if (col <= 0 || col >= CubiGoogle.COLOR_CARRO.length) col = 1;
                carro = mapa.addMarker(new MarkerOptions().position(ll).anchor(0.5f, 0.5f).flat(true).zIndex(10)
                        .icon(BitmapDescriptorFactory.fromBitmap(CubiGoogle.dibujoCarro(this, col, Math.round(48 * dp)))));
            }
            if (carro != null) { carro.setPosition(ll); carro.setRotation(pos.rumbo); }
            if (!encuadrado) {
                encuadrado = true;
                Location yo = dondeEstoy();
                if (yo != null && CubiRadares.metros(yo.getLatitude(), yo.getLongitude(), pos.lat, pos.lon) < 20000 && CubiRadares.metros(yo.getLatitude(), yo.getLongitude(), pos.lat, pos.lon) > 50)
                    mapa.moveCamera(CameraUpdateFactory.newLatLngBounds(new LatLngBounds.Builder().include(ll).include(new LatLng(yo.getLatitude(), yo.getLongitude())).build(), Math.round(60 * dp)));
                else mapa.moveCamera(CameraUpdateFactory.newLatLngZoom(ll, 16.5f));
            } else if (pos.andando() && !verRecorrido) mapa.animateCamera(CameraUpdateFactory.newLatLng(ll));
        } catch (Throwable ignored) { }
    }

    // el día escogido, de medianoche a medianoche (hora del celular), en segundos unix
    private long[] rango() {
        Calendar c = Calendar.getInstance();
        if (dia == 1) c.add(Calendar.DAY_OF_MONTH, -1);
        else if (dia == 2 && otroDia > 0) c.setTimeInMillis(otroDia);
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
        long a = c.getTimeInMillis() / 1000; c.add(Calendar.DAY_OF_MONTH, 1);
        return new long[]{a, c.getTimeInMillis() / 1000};
    }
    private void kmDeHoy() {
        if (pos == null) return;
        final String eq = pos.equipo; final long[] r = rangoDe(0);
        new Thread(() -> {
            List<double[]> l = SinoTrack.recorrido(this, eq, r[0], r[1]);
            double km = SinoTrack.km(l);
            runOnUiThread(() -> hoyKm.setText(l.size() < 2 ? "" : "Hoy " + (km < 10 ? String.format(Locale.US, "%.1f", km).replace('.', ',') : String.valueOf(Math.round(km))) + " km"));
        }).start();
    }
    private long[] rangoDe(int d) { int antes = dia; dia = d; long[] r = rango(); dia = antes; return r; }

    private void cargarRecorrido() {
        if (linea != null) { linea.remove(); linea = null; }
        if (!verRecorrido || pos == null) return;
        if (mapa == null) { decir("Sin mapa de Google no se puede dibujar el recorrido"); return; }
        final String eq = pos.equipo; final long[] r = rango(); final int cual = dia;
        new Thread(() -> {
            List<double[]> l = SinoTrack.recorrido(this, eq, r[0], r[1]);
            runOnUiThread(() -> {
                if (isFinishing() || mapa == null || !verRecorrido || cual != dia) return;
                if (linea != null) { linea.remove(); linea = null; }
                if (l.size() < 2) { decir("Ese día no hay recorrido"); return; }
                PolylineOptions o = new PolylineOptions().width(7 * dp).color(0xff4fc3ff).geodesic(false);
                LatLngBounds.Builder bb = new LatLngBounds.Builder();
                for (double[] q : l) { LatLng x = new LatLng(q[0], q[1]); o.add(x); bb.include(x); }
                linea = mapa.addPolyline(o);
                try { mapa.animateCamera(CameraUpdateFactory.newLatLngBounds(bb.build(), Math.round(50 * dp))); } catch (Throwable ignored) { }
                double km = SinoTrack.km(l);
                decir((cual == 0 ? "Hoy " : cual == 1 ? "Ayer " : "Ese día ") + (km < 10 ? String.format(Locale.US, "%.1f", km).replace('.', ',') : String.valueOf(Math.round(km))) + " km");
            });
        }).start();
    }
    private void decir(String s) { android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show(); }

    // ---------- dónde estoy yo (solo si ya hay permiso; no se pide aquí) ----------
    private boolean puedoUbicar() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == 0 || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == 0;
    }
    // ponytail: la última ubicación que tenga Android (sin prender el GPS); si está muy vieja, el "a X m" puede fallar.
    private Location dondeEstoy() {
        if (!puedoUbicar()) return null;
        LocationManager lm = getSystemService(LocationManager.class);
        Location mejor = null;
        try {
            for (String pr : lm.getProviders(true)) {
                Location l = lm.getLastKnownLocation(pr);
                if (l != null && (mejor == null || l.getTime() > mejor.getTime())) mejor = l;
            }
        } catch (SecurityException ignored) { }
        return mejor;
    }

    private void verEnMaps() {
        if (pos == null) { decir("Todavía no sé dónde está el carro"); return; }
        String ll = String.format(Locale.US, "%.6f,%.6f", pos.lat, pos.lon);
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("geo:" + ll + "?q=" + ll + "(Mi carro)"))); }
        catch (Exception e) { try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/search/?api=1&query=" + ll))); } catch (Exception e2) { decir("No encontré Google Maps"); } }
    }
    // Google Maps con la ruta hasta el carro: w caminando, d en carro
    private void navegar(String modo) {
        if (pos == null) { decir("Todavía no sé dónde está el carro"); return; }
        String ll = String.format(Locale.US, "%.6f,%.6f", pos.lat, pos.lon);
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + ll + "&mode=" + modo)).setPackage("com.google.android.apps.maps");
        try { startActivity(i); }
        catch (Exception e) {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/dir/?api=1&destination=" + ll + "&travelmode=" + (modo.equals("w") ? "walking" : "driving")))); }
            catch (Exception e2) { decir("No encontré Google Maps"); }
        }
    }

    // ---------- el ciclo de vida del mapa ----------
    @Override protected void onStart() { super.onStart(); if (vista != null) vista.onStart(); }
    @Override protected void onResume() { super.onResume(); if (vista != null) vista.onResume(); ui.post(cada); }
    @Override protected void onPause() { ui.removeCallbacks(cada); if (vista != null) vista.onPause(); super.onPause(); }
    @Override protected void onStop() { if (vista != null) vista.onStop(); super.onStop(); }
    @Override protected void onDestroy() { if (vista != null) vista.onDestroy(); super.onDestroy(); }
    @Override public void onLowMemory() { super.onLowMemory(); if (vista != null) vista.onLowMemory(); }
    @Override protected void onSaveInstanceState(Bundle b) {
        super.onSaveInstanceState(b);
        if (vista != null) { Bundle m = new Bundle(); vista.onSaveInstanceState(m); b.putBundle("mapa", m); }
    }
}
