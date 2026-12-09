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
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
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

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.Locale;

// ¿Dónde está mi carro? El mapa de Google (si el usuario puso su llave) con el carro donde lo vio el rastreador
// SinoTrack, y abajo una hoja de vidrio: si está parqueado o andando, qué tan lejos está, ir caminando o en carro, y el
// recorrido del día. Se refresca cada 20 s mientras esté a la vista.
public class MiCarroActivity extends Activity {
    private static final int FONDO = 0xff0b0f1e, NARANJA = 0xffff9f43, VERDE = 0xff30d158;
    static final int TINTA = 0xfff5f7ff, GRIS = 0xff9aa3bf;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private MapView vista;
    GoogleMap mapa;
    private LinearLayout hoja;
    private Marker carro;
    Polyline linea;
    private TextView chip, lejos, hoyKm, aviso, bRecorrido, crudo, pctTitulo, bBajar;
    private LinearLayout bateria, hoyEnergia;
    private ScrollView sv;                // la hoja de abajo; bajar() la deja en el tercio inferior para ver el mapa
    private boolean abajo;
    static final int CARTA = 0xe6232d52;  // tarjetas casi sólidas (90 %): no se ve el mapa detrás del texto
    private BateriaView icono;
    private LinearLayout histBox, resumenBox, cargasBox, mantBox, contBox, precioBox, dondeBox;
    private boolean verReinicios, pendienteVivo, verMant, verDetalle;
    private LinearLayout irMenu; private TextView bIr;
    private String frecuente = "";          // el lugar donde más se ha cargado (para marcar casa / público)
    private final Set<Long> diasAbiertos = new HashSet<>();
    private boolean verTodo, verMes;
    private TextView[] dias;
    SinoTrack.Posicion pos;
    private boolean verRecorrido, encuadrado, kmPedido;
    private int dia;                    // 0 hoy, 1 ayer, 2 otro día
    private long otroDia;
    float dp;
    private static final int BARRA = 64;     // alto de la barra de pestañas de abajo, en dp
    private int pestana;                  // 0 Carro, 1 Viajes, 2 Consumo, 3 Cargas
    private TextView[] botones;
    private LinearLayout rastBox;
    private MiCarroHistorial historialRastreador;
    void quitarRecorrido() { if (linea != null) { linea.remove(); linea = null; } }

    private final Runnable cada = new Runnable() {
        @Override public void run() { refrescar(); pintarEnergia(); ui.postDelayed(this, 20000); }
    };
    // el recorrido de hoy se redibuja cada 30 s mientras esté abierto, a la vista y el carro se mueva (sin mover la cámara)
    private final Runnable enVivo = new Runnable() {
        @Override public void run() { if (verRecorrido && dia == 0 && pos != null && pos.andando()) cargarRecorrido(true); ui.postDelayed(this, 30000); }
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
                    if (verRecorrido && pos != null) cargarRecorrido(false);
                });
            } catch (Throwable t) { vista = null; }
        }

        LinearLayout hoja = new LinearLayout(this);
        hoja.setOrientation(LinearLayout.VERTICAL);
        int p = Math.round(18 * dp);
        hoja.setPadding(p, p, p, p);
        hoja.setBackground(vidrio(0xd9141a30, 28));   // vidrio: se alcanza a ver el mapa detrás de la hoja
        FrameLayout.LayoutParams lh = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        lh.setMargins(Math.round(10 * dp), 0, Math.round(10 * dp), Math.round((BARRA + 24) * dp));
        sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(hoja);
        raiz.addView(sv, lh);
        this.hoja = hoja;
        // tirador y botón para bajar la hoja al tercio inferior (se ven en todas las pestañas: etiqueta -1)
        FrameLayout asa = new FrameLayout(this); asa.setTag(-1);
        View tir = new View(this); GradientDrawable gt = new GradientDrawable(); gt.setColor(0x99ffffff); gt.setCornerRadius(3 * dp); tir.setBackground(gt);
        asa.addView(tir, new FrameLayout.LayoutParams(Math.round(44 * dp), Math.round(5 * dp), Gravity.CENTER));
        bBajar = texto("", 24, TINTA, true); bBajar.setGravity(Gravity.CENTER); bBajar.setCompoundDrawables(ico(R.drawable.ic_chev, TINTA, 22), null, null, null); bBajar.setContentDescription("Bajar o subir la hoja");
        bBajar.setPadding(Math.round(14 * dp), 0, Math.round(4 * dp), 0);
        asa.addView(bBajar, new FrameLayout.LayoutParams(-2, -1, Gravity.END));
        asa.setOnClickListener(v -> bajar(!abajo)); bBajar.setOnClickListener(v -> bajar(!abajo));
        hoja.addView(asa, new LinearLayout.LayoutParams(-1, Math.round(30 * dp)));
        sv.addOnLayoutChangeListener((v, l, t, rr, bb, ol, ot, orr, ob) -> { if (t != ot) { ajustarPadding(); pintarMapa(); } });

        String nom = getSharedPreferences("cubi", 0).getString("carroNombre", "");
        // el nombre que se le puso en Conexiones, y al lado la batería dibujada con su %
        LinearLayout titulo = new LinearLayout(this);
        titulo.setOrientation(LinearLayout.HORIZONTAL); titulo.setGravity(Gravity.CENTER_VERTICAL);
        titulo.addView(texto(nom.isEmpty() ? "Mi carro" : nom, 26, TINTA, true), new LinearLayout.LayoutParams(0, -2, 1));
        icono = new BateriaView(this); icono.setVisibility(View.GONE);
        titulo.addView(icono, new LinearLayout.LayoutParams(Math.round(40 * dp), Math.round(20 * dp)));
        pctTitulo = texto("", 16, TINTA, true); pctTitulo.setPadding(Math.round(6 * dp), 0, 0, 0);
        titulo.addView(pctTitulo);
        hoja.addView(titulo);
        // el carro en 3D: 68 cuadros del video de 360° del ORA 5 (de un lado, por el frente, hasta el 3/4 de atrás; sin la parte con las puertas abiertas); se gira deslizando el dedo
        FrameLayout foto = new FrameLayout(this);
        View sombra = new View(this); GradientDrawable gs = new GradientDrawable(); gs.setShape(GradientDrawable.OVAL);
        gs.setGradientType(GradientDrawable.RADIAL_GRADIENT); gs.setGradientRadius(140 * dp); gs.setColors(new int[]{0x99000000, 0x00000000}); sombra.setBackground(gs);
        foto.addView(sombra, new FrameLayout.LayoutParams(Math.round(280 * dp), Math.round(26 * dp), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        giro = new ImageView(this); giro.setScaleType(ImageView.ScaleType.FIT_CENTER);
        FrameLayout.LayoutParams lc = new FrameLayout.LayoutParams(-1, Math.round(170 * dp)); lc.bottomMargin = Math.round(4 * dp);
        foto.addView(giro, lc);
        giro.setContentDescription("Mi carro en 3D: desliza para girarlo");
        girar(35);   // empieza en el 3/4 de frente
        foto.setOnTouchListener(new View.OnTouchListener() {
            float x0, p0;
            @Override public boolean onTouch(View v, android.view.MotionEvent e) {
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) { x0 = e.getX(); p0 = vistaGiro; return true; }
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_MOVE) {
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                    girar(p0 - (e.getX() - x0) / (4.5f * dp)); return true;   // unos 4,5 dp de dedo por cuadro: media vuelta en ~300 dp
                }
                return e.getActionMasked() == android.view.MotionEvent.ACTION_UP;
            }
        });
        LinearLayout.LayoutParams lf = new LinearLayout.LayoutParams(-1, -2); lf.topMargin = Math.round(6 * dp);
        hoja.addView(foto, lf);
        // los colores del carro: bolitas debajo; la escogida lleva el aro claro
        pintura = getSharedPreferences("cubi", 0).getInt("carroPintura", PINTURAS[0]);
        LinearLayout bolas = new LinearLayout(this); bolas.setGravity(Gravity.CENTER);
        for (int c : PINTURAS) {
            View bola = new View(this); bola.setTag(c); bola.setContentDescription("Color del carro");
            LinearLayout.LayoutParams lb = new LinearLayout.LayoutParams(Math.round(26 * dp), Math.round(26 * dp)); lb.setMargins(Math.round(6 * dp), 0, Math.round(6 * dp), 0);
            bola.setOnClickListener(v -> {
                pintura = (int) v.getTag(); getSharedPreferences("cubi", 0).edit().putInt("carroPintura", pintura).apply();
                marcarBolas(bolas); giro.setTag(null); girar(vistaGiro);
            });
            bolas.addView(bola, lb);
        }
        marcarBolas(bolas);
        hoja.addView(bolas, new LinearLayout.LayoutParams(-1, -2));
        giro.setTag(null); girar(vistaGiro);
        aviso = texto(vista == null ? (CubiGoogle.llave(this).isEmpty() ? "Sin llave de Google no hay mapa: pon la tuya en Conexiones." : "Falta aceptar los términos de Google en Conexiones para ver el mapa.") : "", 13, GRIS, false);
        aviso.setVisibility(vista == null ? View.VISIBLE : View.GONE);
        hoja.addView(aviso);
        // Orden de la pestaña Carro (revisado con Neon): estado y distancia, cuánto alcanza, ir al carro / recorrido y
        // Mantenimiento plegado al final. Lo de hoy se fue a Consumo; el texto crudo del rastreador sale con un toque largo al estado.
        LinearLayout fila = new LinearLayout(this);
        fila.setOrientation(LinearLayout.HORIZONTAL); fila.setGravity(Gravity.CENTER_VERTICAL);
        fila.setPadding(0, Math.round(10 * dp), 0, 0);
        chip = pastilla("Buscando el carro…", 0x26ffffff, TINTA);
        chip.setOnLongClickListener(v -> { dialogo("Lo que dice el rastreador").setMessage(crudo.getText()).setPositiveButton("Listo", null).show(); return true; });
        fila.addView(chip, new LinearLayout.LayoutParams(-2, -2));
        fila.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        // volver a preguntarle al rastreador ya mismo
        ImageView act = new ImageView(this); act.setImageDrawable(ico(R.drawable.ic_radar, TINTA, 20));
        act.setScaleType(ImageView.ScaleType.CENTER); act.setBackground(vidrio(0x14ffffff, 999)); act.setContentDescription("Actualizar");
        act.setOnClickListener(v -> { chip.setText("Preguntando al rastreador…"); refrescar(); });
        fila.addView(act, new LinearLayout.LayoutParams(Math.round(38 * dp), Math.round(38 * dp)));
        hoja.addView(fila);
        lejos = texto("", 13, GRIS, false); lejos.setPadding(0, Math.round(6 * dp), 0, 0);
        hoja.addView(lejos);
        hoyKm = texto("", 13, GRIS, false);   // ponytail: ya no se muestra (lo de hoy está en Consumo); se deja porque el recorrido en vivo lo llena
        crudo = texto("", 11, GRIS, false);   // lo que dice el rastreador tal cual: se ve con un toque largo al estado
        // la tarjeta de cuánto alcanza (las otras autonomías van en "Más detalles")
        bateria = new LinearLayout(this);
        bateria.setOrientation(LinearLayout.VERTICAL);
        bateria.setPadding(Math.round(14 * dp), Math.round(10 * dp), Math.round(14 * dp), Math.round(10 * dp));
        bateria.setBackground(vidrio(CARTA, 18));
        LinearLayout.LayoutParams lt = new LinearLayout.LayoutParams(-1, -2); lt.topMargin = Math.round(10 * dp);
        hoja.addView(bateria, lt);

        // Ir a tu carro (despliega caminando / en carro / Google Maps) y Recorrido
        LinearLayout acciones = new LinearLayout(this); acciones.setOrientation(LinearLayout.VERTICAL); acciones.setPadding(0, Math.round(12 * dp), 0, 0);
        LinearLayout ir = new LinearLayout(this); ir.setOrientation(LinearLayout.HORIZONTAL);
        TextView bIr = boton("Ir a tu carro", true, null);
        conIcono(bIr, R.drawable.ic_ir, R.drawable.ic_chev, 0xff4fc3ff);
        ir.addView(bIr, new LinearLayout.LayoutParams(0, -2, 1.25f));
        ir.addView(new View(this), new LinearLayout.LayoutParams(Math.round(10 * dp), 1));
        bRecorrido = boton("Recorrido", false, v -> { verRecorrido = !verRecorrido; pintarDias(); cargarRecorrido(); });
        conIcono(bRecorrido, R.drawable.ic_recorrido, 0, TINTA);
        ir.addView(bRecorrido, new LinearLayout.LayoutParams(0, -2, 1));
        acciones.addView(ir);
        irMenu = new LinearLayout(this); irMenu.setOrientation(LinearLayout.VERTICAL); irMenu.setBackground(vidrio(CARTA, 16)); irMenu.setVisibility(View.GONE);
        irMenu.addView(opcion(R.drawable.ic_caminar, "Caminando", v -> { abrirIr(false); navegar("w"); }));
        irMenu.addView(opcion(R.drawable.ic_en_carro, "En carro", v -> { abrirIr(false); navegar("d"); }));
        // ver el carro en la app de Google Maps (sirve aunque no haya llave para el mapa de aquí)
        irMenu.addView(opcion(R.drawable.ic_mapa, "Ver en Google Maps", v -> { abrirIr(false); verEnMaps(); }));
        LinearLayout.LayoutParams lm = new LinearLayout.LayoutParams(-1, -2); lm.topMargin = Math.round(8 * dp);
        acciones.addView(irMenu, lm);
        this.bIr = bIr; bIr.setOnClickListener(v -> abrirIr(irMenu.getVisibility() != View.VISIBLE));
        hoja.addView(acciones);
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

        // cada caja es de una pestaña: 0 Carro, 1 Viajes, 2 Consumo, 3 Cargas. Mantenimiento va plegado al final de Carro.
        mantBox = caja(0); rastBox = caja(1); historialRastreador = new MiCarroHistorial(this, rastBox); histBox = caja(1); hoyEnergia = caja(2); contBox = caja(2); resumenBox = caja(2); precioBox = caja(2); dondeBox = caja(2); cargasBox = caja(3);
        pintarEnergia();

        // barra de pestañas fija abajo: cada pestaña muestra solo sus tarjetas (las mismas de siempre, solo se esconden o se muestran)
        LinearLayout barra = new LinearLayout(this);
        barra.setOrientation(LinearLayout.HORIZONTAL);
        barra.setBackground(vidrio(0xe6141a30, 999));   // una cápsula de vidrio que flota sobre el mapa
        barra.setPadding(Math.round(6 * dp), Math.round(5 * dp), Math.round(6 * dp), Math.round(5 * dp));
        int[] ic = {R.drawable.ic_tab_carro, R.drawable.ic_tab_viajes, R.drawable.ic_tab_consumo, R.drawable.ic_tab_cargas}; String[] nb = {"Carro", "Viajes", "Consumo", "Cargas"};
        botones = new TextView[4];
        for (int i = 0; i < 4; i++) {
            final int k = i;
            TextView t = texto(nb[i], 12, GRIS, false);
            t.setGravity(Gravity.CENTER); t.setCompoundDrawablePadding(Math.round(2 * dp));
            android.graphics.drawable.Drawable di = getDrawable(ic[i]).mutate(); di.setBounds(0, 0, Math.round(24 * dp), Math.round(24 * dp));
            t.setCompoundDrawables(null, di, null, null);
            t.setOnClickListener(v -> elegirPestana(k));
            botones[i] = t;
            barra.addView(t, new LinearLayout.LayoutParams(0, -1, 1));
        }
        FrameLayout.LayoutParams lb = new FrameLayout.LayoutParams(-1, Math.round(BARRA * dp), Gravity.BOTTOM);
        lb.setMargins(Math.round(18 * dp), 0, Math.round(18 * dp), Math.round(12 * dp));
        raiz.addView(barra, lb);
        elegirPestana(0);                 // siempre abre en Carro: antes volvía a la última pestaña y parecía que Carro abría Cargas
        if (getIntent().getBooleanExtra("vivo", false)) {   // vino del aviso "tu carro se está moviendo": pestaña Carro con el recorrido de hoy en vivo
            verRecorrido = true; dia = 0; pendienteVivo = true; elegirPestana(0); pintarDias();
        }

        setContentView(raiz);
        pos = MiCarroWidget.guardada(this);      // lo último que se supo, mientras llega lo nuevo
        pintar();
        if (!SinoTrack.configurado(this)) chip.setText("Conecta el rastreador en Mascota Auto");
    }

    static final int VISTAS = 68;           // cuadros de la vuelta (res/drawable-nodpi/ora_giro_NN): del lado derecho, por el frente, hasta el 3/4 de atrás
    private ImageView giro; private float vistaGiro;
    // muestra el carro en la posición p (en cuadros; se queda entre el primero y el último)
    private void girar(float p) {
        vistaGiro = Math.max(0, Math.min(VISTAS - 1, p)); int k = Math.round(vistaGiro);
        if (!Integer.valueOf(k).equals(giro.getTag())) {
            // cada cuadro va en dos capas: el carro (con la pintura en gris) y encima la carrocería sola, multiplicada por el color
            android.graphics.drawable.Drawable cuerpo = getDrawable(getResources().getIdentifier(String.format(Locale.US, "ora_cuerpo_%02d", k), "drawable", getPackageName())).mutate();
            cuerpo.setColorFilter(new android.graphics.PorterDuffColorFilter(pintura, android.graphics.PorterDuff.Mode.MULTIPLY));
            giro.setImageDrawable(new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{
                getDrawable(getResources().getIdentifier(String.format(Locale.US, "ora_giro_%02d", k), "drawable", getPackageName())), cuerpo}));
            giro.setTag(k);
        }
    }
    // gris mate (el del carro), blanco, negro, verde, azul y rojo; se multiplican sobre la carrocería en gris
    static final int[] PINTURAS = {0xffeceada, 0xffffffff, 0xff46484c, 0xff3c8c46, 0xff5078c8, 0xffc83232};
    private int pintura = PINTURAS[0];
    private void marcarBolas(LinearLayout bolas) {
        for (int i = 0; i < bolas.getChildCount(); i++) {
            View b = bolas.getChildAt(i); int c = (int) b.getTag();
            GradientDrawable g = new GradientDrawable(); g.setShape(GradientDrawable.OVAL); g.setColor(c);
            g.setStroke(Math.round((c == pintura ? 3 : 1) * dp), c == pintura ? 0xffffffff : 0x55ffffff);
            b.setBackground(g);
        }
    }

    // ---------- piezas de la hoja ----------
    GradientDrawable vidrio(int color, float radio) {
        // estilo liquid glass outline: un brillo arriba (el color se aclara un 12 % hacia el blanco) y el borde fino claro
        int a = color >>> 24, r = (color >> 16) & 255, gr = (color >> 8) & 255, b = color & 255;
        int arriba = Math.min(255, a + 12) << 24 | (r + (255 - r) * 12 / 100) << 16 | (gr + (255 - gr) * 12 / 100) << 8 | (b + (255 - b) * 12 / 100);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{arriba, color});
        g.setCornerRadius(radio * dp); g.setStroke(Math.max(1, Math.round(dp)), 0x5effffff);
        return g;
    }
    private void ajustarPadding() {
        if (mapa == null || hoja == null || !(hoja.getParent() instanceof View) || ((View) hoja.getParent()).getHeight() == 0) return;
        mapa.setPadding(0, Math.round(40 * dp), 0, ((View) hoja.getParent()).getHeight() + Math.round((BARRA + 24) * dp));
    }
    TextView texto(String s, float sp, int color, boolean negrita) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        if (negrita) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
    TextView pastilla(String s, int fondo, int color) {
        TextView t = texto(s, 14, color, false);
        t.setPadding(Math.round(12 * dp), Math.round(6 * dp), Math.round(12 * dp), Math.round(6 * dp));
        t.setBackground(vidrio(fondo, 999));
        return t;
    }
    private TextView boton(String s, boolean principal, View.OnClickListener al) {
        TextView t = texto(s, 16, principal ? Color.WHITE : TINTA, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, Math.round(13 * dp), 0, Math.round(13 * dp));
        GradientDrawable g = vidrio(principal ? 0x330a84ff : 0x14ffffff, 999);   // solo contorno: azul el principal
        if (principal) { g.setStroke(Math.max(1, Math.round(1.5f * dp)), 0xff4fc3ff); t.setTextColor(0xff4fc3ff); }
        t.setBackground(g);
        t.setOnClickListener(al);
        return t;
    }
    private void elegirPestana(int k) {
        pestana = k; if (irMenu != null) abrirIr(false);
        for (int i = 0; i < hoja.getChildCount(); i++) {
            View v = hoja.getChildAt(i);
            int de = v.getTag() instanceof Integer ? (Integer) v.getTag() : 0;
            boolean ver = de == k || de == -1;
            if (v == aviso) ver = ver && vista == null;
            v.setVisibility(ver ? View.VISIBLE : View.GONE);
        }
        for (int i = 0; i < 4; i++) {
            botones[i].setTextColor(i == k ? 0xff4fc3ff : GRIS);
            botones[i].setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(i == k ? 0xff4fc3ff : GRIS));
            botones[i].setTypeface(i == k ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            botones[i].setBackground(i == k ? activo(true) : null);   // la pestaña elegida: pastilla con borde azul
        }
    }
    // un ícono propio de Cubi (res/drawable/ic_*) teñido y del tamaño pedido, en dp
    android.graphics.drawable.Drawable ico(int res, int color, int tam) {
        android.graphics.drawable.Drawable d = getDrawable(res).mutate(); d.setTint(color);
        d.setBounds(0, 0, Math.round(tam * dp), Math.round(tam * dp)); return d;
    }
    // ícono a la izquierda del texto y, si se pide, la flechita de desplegar a la derecha
    void conIcono(TextView t, int izq, int der, int color) {
        t.setCompoundDrawables(izq == 0 ? null : ico(izq, color, 20), null, der == 0 ? null : ico(der, color, 16), null);
        t.setCompoundDrawablePadding(Math.round(8 * dp)); t.setPadding(Math.round(14 * dp), t.getPaddingTop(), Math.round(14 * dp), t.getPaddingBottom());
    }
    // una opción del menú de Ir a tu carro: ícono azul y texto, a lo ancho
    private TextView opcion(int res, String s, View.OnClickListener al) {
        TextView t = texto(s, 15, TINTA, false); t.setGravity(Gravity.CENTER_VERTICAL);
        t.setCompoundDrawables(ico(res, 0xff4fc3ff, 22), null, null, null); t.setCompoundDrawablePadding(Math.round(12 * dp));
        t.setPadding(Math.round(14 * dp), Math.round(12 * dp), Math.round(14 * dp), Math.round(12 * dp));
        t.setOnClickListener(al); return t;
    }
    void abrirIr(boolean si) {
        if (irMenu == null) return;
        android.transition.TransitionManager.beginDelayedTransition(hoja);
        irMenu.setVisibility(si ? View.VISIBLE : View.GONE);
        conIcono(bIr, R.drawable.ic_ir, si ? 0 : R.drawable.ic_chev, 0xff4fc3ff);
    }
    // baja la hoja al tercio inferior (para ver el mapa) o la vuelve a subir
    void bajar(boolean si) {
        abajo = si; bBajar.setRotation(si ? 180 : 0);
        ViewGroup.LayoutParams p = sv.getLayoutParams();
        p.height = si ? getResources().getDisplayMetrics().heightPixels / 3 : ViewGroup.LayoutParams.WRAP_CONTENT;
        sv.setLayoutParams(p);
        if (si) sv.scrollTo(0, 0);
    }
    // selector activo: azul suave con borde (el azul lleno es solo para la acción principal)
    GradientDrawable activo(boolean on) {
        GradientDrawable g = vidrio(on ? 0x590a84ff : 0x26ffffff, 999);
        if (on) g.setStroke(Math.max(1, Math.round(1.5f * dp)), 0xff4fc3ff);
        return g;
    }
    private void pintarDias() {
        bRecorrido.setText(verRecorrido ? "Ocultar recorrido" : "Recorrido");
        for (int i = 0; i < 3; i++) {
            dias[i].setVisibility(verRecorrido ? View.VISIBLE : View.GONE);
            dias[i].setBackground(activo(i == dia));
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
    static String n1(double v) { return String.format(Locale.US, "%.1f", v).replace('.', ','); }
    private static String km0(double v) { return Double.isNaN(v) || v <= 0 ? "—" : Math.round(v) + " km"; }

    // Batería y autonomía (lo último que mandó el carro por Android Auto) y Hoy (del historial). Si el carro no ha dado datos, lo dice.
    private void pintarEnergia() {
        SharedPreferences p = getSharedPreferences("cubi", 0);
        try { CubiHistorialDisco.tic(this); } catch (Throwable ignored) { }     // cierra el tramo o la carga que ya se acabó
        // lo último que mandó el carro; si las preferencias no lo tienen, la última batería que guardó el historial
        double soc = Double.NaN, cap = p.getFloat("energia_capacidad", 58.3f); long hora = 0;
        if (p.getLong("energia_hora", 0) > 0 && p.contains("energia_soc")) { soc = p.getFloat("energia_soc", 0); hora = p.getLong("energia_hora", 0); }
        else { double[] u = CubiHistorialDisco.ultima(this); if (u != null) { soc = u[0]; hora = (long) u[1]; cap = u[2]; } }
        bateria.removeAllViews();
        if (Double.isNaN(soc)) { bateria.addView(fila("Batería: sin dato todavía. Llega por Android Auto cuando el celular está conectado al carro.", TINTA, 14)); icono.setVisibility(View.GONE); pctTitulo.setText(""); }
        else {
            double queda = soc / 100 * cap;
            double nedc = p.getFloat("energia_rango", Float.NaN), rango = nedc * CubiCarro.Lienzo.WLTP_DE_NEDC;     // el carro la da en NEDC; WLTP es la pasada
            double[] h0 = CubiHistorialDisco.hoy(this);
            double cHoy = CubiHistorial.consumo(h0[2], h0[3]), cGen = CubiHistorialDisco.consumoGeneral(this);
            icono.poner(soc); icono.setVisibility(View.VISIBLE); pctTitulo.setText(Math.round(soc) + " %");
            // en grande lo que alcanza con el consumo de siempre (si aún no hay, la WLTP); el resto en "Más detalles"
            double prom = queda / cGen * 100, grande = Double.isNaN(prom) || prom <= 0 ? rango : prom;
            bateria.addView(texto("Te alcanza", 13, GRIS, false));
            TextView n = texto(km0(grande), 34, TINTA, false); n.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
            bateria.addView(n);
            bateria.addView(texto(n1(queda) + " de " + n1(cap) + " kWh · WLTP " + km0(rango) + " · " + MiCarroWidget.hace(hora), 13, GRIS, false));
            LinearLayout det = new LinearLayout(this); det.setOrientation(LinearLayout.VERTICAL); det.setVisibility(verDetalle ? View.VISIBLE : View.GONE);
            det.addView(par("Autonomía del carro (NEDC)", km0(nedc), TINTA));
            det.addView(par("Autonomía WLTP", km0(rango), TINTA));
            det.addView(par("Con el consumo de hoy", km0(queda / cHoy * 100), TINTA));
            det.addView(par("Con el consumo de siempre", km0(prom), TINTA));
            TextView mas = texto(verDetalle ? "Menos detalles" : "Más detalles", 13, 0xff4fc3ff, true); mas.setGravity(Gravity.END); mas.setPadding(0, Math.round(6 * dp), 0, 0);
            mas.setOnClickListener(v -> { verDetalle = !verDetalle; android.transition.TransitionManager.beginDelayedTransition(hoja); det.setVisibility(verDetalle ? View.VISIBLE : View.GONE); mas.setText(verDetalle ? "Menos detalles" : "Más detalles"); });
            bateria.addView(mas); bateria.addView(det);
            double kw = p.getFloat("energia_kw", Float.NaN);
            if (p.getBoolean("energia_cargando", false) && System.currentTimeMillis() - hora < 15 * 60000L) {
                String v = "sí";
                if (kw > 0.3) { double h = (cap - queda) / kw; v = n1(kw) + " kW · lleno en " + (int) h + " h " + String.format(Locale.US, "%02d", (int) (h * 60) % 60) + " min"; }
                bateria.addView(par("Cargando", v, VERDE));
            }
        }
        double[] hy = CubiHistorialDisco.hoy(this);
        double c = CubiHistorial.consumo(hy[2], hy[3]);
        hoyEnergia.removeAllViews();
        if (hy[0] < 0.1) hoyEnergia.addView(fila("Hoy: sin recorridos guardados", TINTA, 14));
        else {
            hoyEnergia.addView(par("Hoy", n1(hy[0]) + " km" + (hy[0] > hy[3] + 0.05 ? " (parte aprox.)" : ""), TINTA));
            hoyEnergia.addView(par("Gastado", Math.round(hy[1]) + " % · " + n1(hy[2]) + " kWh", TINTA));
            hoyEnergia.addView(par("Consumo", (Double.isNaN(c) ? "—" : n1(c)) + " kWh/100 km", TINTA));
        }
        pintarHistorial();
    }

    // ---------- historial, resumen y cargas (salen de historial_carro.json) ----------
    private LinearLayout caja(int pest) {
        LinearLayout l = new LinearLayout(this);
        l.setTag(pest);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(Math.round(12 * dp), Math.round(8 * dp), Math.round(12 * dp), Math.round(8 * dp));
        l.setBackground(vidrio(CARTA, 14));
        LinearLayout.LayoutParams lt = new LinearLayout.LayoutParams(-1, -2); lt.topMargin = Math.round(8 * dp);
        hoja.addView(l, lt);
        return l;
    }
    private static long diaDe(long t) {
        Calendar c = Calendar.getInstance(); c.setTimeInMillis(t);
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }
    private static String lug(String s) { return s == null || s.isEmpty() || s.equals("-") ? "—" : s; }
    static String dur(long ms) { long m = Math.max(0, ms / 60000); return m < 1 ? "< 1 min" : m < 60 ? m + " min" : m / 60 + " h " + String.format(Locale.US, "%02d", m % 60) + " min"; }
    private static String pct0(double v) { return Double.isNaN(v) ? "?" : Math.round(v) + " %"; }
    private static String nombreDia(long d) {
        long hoy = diaDe(System.currentTimeMillis());
        if (d == hoy) return "Hoy";
        if (d == diaDe(hoy - 12 * 3600000L)) return "Ayer";
        String s = new java.text.SimpleDateFormat("EEE d/MM", new Locale("es")).format(new java.util.Date(d));
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
    // {km, kWh con % conocido, km con % conocido} de una lista de tramos
    private double[] suma(List<CubiHistorial.Tramo> l) {
        double km = 0, kwh = 0, kmP = 0;
        for (CubiHistorial.Tramo x : l) { km += x.km; if (x.conPorcentaje() && !x.aprox) { kwh += CubiHistorialDisco.kwh(this, x.pct()); kmP += x.km; } }
        return new double[]{km, kwh, kmP};
    }
    TextView fila(String s, int color, float sp) { TextView t = texto(s, sp, color, false); t.setPadding(0, Math.round(4 * dp), 0, Math.round(4 * dp)); return t; }
    // título de tarjeta: blanco semibold 16
    TextView subtitulo(String s) { TextView t = texto(s, 16, TINTA, false); t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); t.setPadding(0, 0, 0, Math.round(6 * dp)); return t; }
    TextView nota(String s) { return fila(s, GRIS, 12); }
    // fila etiqueta a la izquierda y valor a la derecha: no se parte feo
    LinearLayout par(String etiqueta, String valor, int colorValor) {
        LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.HORIZONTAL); l.setPadding(0, Math.round(4 * dp), 0, Math.round(4 * dp));
        TextView e = texto(etiqueta, 14, GRIS, false), v = texto(valor, 14, colorValor, true);
        v.setGravity(Gravity.END);
        l.addView(e, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams lv = new LinearLayout.LayoutParams(0, -2, 1); lv.leftMargin = Math.round(12 * dp);
        l.addView(v, lv);
        return l;
    }
    // número grande con su unidad chica debajo (contadores)
    private LinearLayout grande(String valor, String unidad) {
        LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); l.setPadding(0, Math.round(4 * dp), 0, Math.round(2 * dp));
        l.addView(texto(valor, 24, TINTA, true)); l.addView(texto(unidad, 12, GRIS, false));
        return l;
    }
    // "Borrar" en rojo apagado
    private TextView peligro(TextView t) { t.setTextColor(0xffff7b72); t.setBackground(vidrio(0x26ff453a, 999)); return t; }
    private static String ciudad(String s) { int i = s.indexOf('|'); return i < 0 ? s : s.substring(0, i); }
    private static String barrio(String s) { int i = s.indexOf('|'); return i < 0 ? "" : s.substring(i + 1); }
    // "Barrio → Barrio" cuando salida y llegada son de la misma ciudad (los nombres viejos solo traen la ciudad); si no, "Ciudad → Ciudad"
    static String corto(String de, String a) {
        de = de == null ? "" : de; a = a == null ? "" : a;
        String d0 = lug(ciudad(de)), a0 = lug(ciudad(a));
        if (!d0.equals("—") && d0.equals(a0)) {
            String bd = barrio(de), ba = barrio(a);
            if (!bd.isEmpty() || !ba.isEmpty()) return (bd.isEmpty() ? d0 : bd) + " → " + (ba.isEmpty() ? a0 : ba);
        }
        return d0 + " → " + a0;
    }
    private static long t0(Object o) { return o instanceof CubiHistorial.Tramo ? ((CubiHistorial.Tramo) o).t0 : ((CubiHistorial.Carga) o).t0; }
    private static void en(TreeMap<Long, List<Object>> m, long d, Object o) { if (!m.containsKey(d)) m.put(d, new ArrayList<>()); m.get(d).add(o); }

    private void pintarHistorial() {
        List<CubiHistorial.Tramo> ts = CubiHistorialDisco.tramos(this);
        List<CubiHistorial.Carga> cs = CubiHistorialDisco.cargas(this);
        frecuente = CubiHistorialDisco.lugarFrecuente(this);
        final double pm = precioMedio(cs);      // 0 = no hay precio puesto: no se muestra ningún costo
        // --- historial por día, el más reciente arriba ---
        histBox.removeAllViews();
        histBox.addView(subtitulo("Del celular (con % de batería)"));
        histBox.addView(nota("Cada recorrido que midió tu celular con el carro: hora, km, % de batería y kWh."));
        TreeMap<Long, List<Object>> porDia = new TreeMap<>(java.util.Collections.reverseOrder());
        for (CubiHistorial.Tramo x : ts) en(porDia, diaDe(x.t0), x);
        for (CubiHistorial.Carga x : cs) en(porDia, diaDe(x.t0), x);
        if (porDia.isEmpty()) histBox.addView(fila("Todavía no hay recorridos guardados.", GRIS, 13));
        int n = 0;
        for (Map.Entry<Long, List<Object>> e : porDia.entrySet()) {
            if (!verTodo && n++ >= 7) break;
            final long dia = e.getKey();
            List<Object> items = e.getValue();
            java.util.Collections.sort(items, (a, b) -> Long.compare(t0(a), t0(b)));
            List<CubiHistorial.Tramo> dts = new ArrayList<>();
            for (Object o : items) if (o instanceof CubiHistorial.Tramo) dts.add((CubiHistorial.Tramo) o);
            double[] r = suma(dts); double c = CubiHistorial.consumo(r[1], r[2]);
            boolean abierto = diasAbiertos.contains(dia);
            TextView cab = fila((abierto ? "▾ " : "▸ ") + nombreDia(dia) + " · " + n1(r[0]) + " km · " + (Double.isNaN(c) ? "—" : n1(c)) + " kWh/100 km", TINTA, 15);
            cab.setTypeface(Typeface.DEFAULT_BOLD);
            cab.setOnClickListener(v -> { if (!diasAbiertos.remove(dia)) diasAbiertos.add(dia); pintarHistorial(); });
            histBox.addView(cab);
            if (!abierto) continue;
            for (Object o : items) {
                TextView t;
                if (o instanceof CubiHistorial.Tramo) {
                    CubiHistorial.Tramo x = (CubiHistorial.Tramo) o;
                    StringBuilder s = new StringBuilder(MiCarroWidget.hora(x.t0) + "–" + MiCarroWidget.hora(x.t1) + " · " + (x.sinCelular ? "sin tu celular · " : "") + corto(x.de, x.a) + "\n" + n1(x.km) + " km · " + dur(x.t1 - x.t0) + " · " + pct0(x.bat0) + " → " + pct0(x.bat1));
                    if (x.conPorcentaje()) {
                        double kwh = CubiHistorialDisco.kwh(this, x.pct()), cx = CubiHistorial.consumo(kwh, x.km);
                        s.append(" · ").append(n1(kwh)).append(" kWh · ").append(Double.isNaN(cx) ? "—" : n1(cx)).append(" kWh/100 km");
                        if (pm > 0) s.append(" · ").append(peso(kwh * pm));
                    }
                    if (x.aprox) s.append(" · aprox.");
                    t = fila(s.toString(), TINTA, 13);
                } else { final CubiHistorial.Carga cg = (CubiHistorial.Carga) o; t = fila("Carga · " + textoCarga(cg, true), VERDE, 13); t.setOnClickListener(v -> cambiarTipo(cg)); }
                t.setPadding(Math.round(14 * dp), Math.round(2 * dp), 0, Math.round(6 * dp));
                histBox.addView(t);
            }
        }
        if (porDia.size() > 7) {
            TextView ver = fila(verTodo ? "Ver menos" : "Ver todo", 0xff4fc3ff, 14); ver.setTypeface(Typeface.DEFAULT_BOLD);
            ver.setOnClickListener(v -> { verTodo = !verTodo; pintarHistorial(); });
            histBox.addView(ver);
        }

        // --- resumen de la semana o del mes ---
        resumenBox.removeAllViews();
        int nd = verMes ? 30 : 7;
        LinearLayout cab = new LinearLayout(this); cab.setOrientation(LinearLayout.HORIZONTAL); cab.setGravity(Gravity.CENTER_VERTICAL);
        cab.addView(subtitulo("Resumen"), new LinearLayout.LayoutParams(0, -2, 1));
        for (int i = 0; i < 2; i++) {
            final boolean mes = i == 1;
            TextView b = pastilla(mes ? "Mes" : "Semana", 0x26ffffff, TINTA); b.setTextSize(13); b.setBackground(activo(mes == verMes));
            b.setOnClickListener(v -> { verMes = mes; pintarHistorial(); });
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-2, -2); l.leftMargin = Math.round(6 * dp);
            cab.addView(b, l);
        }
        resumenBox.addView(cab);
        Calendar k = Calendar.getInstance(); k.setTimeInMillis(diaDe(System.currentTimeMillis())); k.add(Calendar.DAY_OF_MONTH, -(nd - 1));
        long desde = k.getTimeInMillis();
        double[] kmDia = new double[nd]; String[] et = new String[nd];
        List<CubiHistorial.Tramo> dentro = new ArrayList<>();
        for (CubiHistorial.Tramo x : ts) if (x.t0 >= desde) { dentro.add(x); int i = (int) Math.round((diaDe(x.t0) - desde) / 86400000.0); if (i >= 0 && i < nd) kmDia[i] += x.km; }
        int ncargas = 0; for (CubiHistorial.Carga x : cs) if (x.t0 >= desde) ncargas++;
        for (int i = 0; i < nd; i++) {
            k.setTimeInMillis(desde); k.add(Calendar.DAY_OF_MONTH, i);
            et[i] = verMes ? (i % 5 == 0 || i == nd - 1 ? String.valueOf(k.get(Calendar.DAY_OF_MONTH)) : "") : new java.text.SimpleDateFormat("EEE", new Locale("es")).format(k.getTime()).substring(0, 1).toUpperCase() + " " + k.get(Calendar.DAY_OF_MONTH);
        }
        BarrasView barras = new BarrasView(this); barras.poner(kmDia, et, !verMes);
        resumenBox.addView(barras, new LinearLayout.LayoutParams(-1, Math.round(110 * dp)));
        double[] r = suma(dentro); double c = CubiHistorial.consumo(r[1], r[2]);
        resumenBox.addView(par("Distancia", n1(r[0]) + " km", TINTA));
        resumenBox.addView(par("Consumo promedio", (Double.isNaN(c) ? "—" : n1(c)) + " kWh/100 km", TINTA));
        resumenBox.addView(par("Cargas", String.valueOf(ncargas), TINTA));
        if (pm > 0) {
            double gasto = 0, rodar = 0;
            for (CubiHistorial.Carga x : cs) if (x.t0 >= desde) gasto += CubiHistorialDisco.kwh(this, x.bat1 - x.bat0) * CubiCarroCuentas.precioDe(this, CubiHistorial.esCasa(x, frecuente));
            for (CubiHistorial.Tramo x : dentro) if (x.conPorcentaje()) rodar += CubiHistorialDisco.kwh(this, x.pct()) * pm;
            resumenBox.addView(par("Costo de las cargas", peso(gasto), TINTA));
            resumenBox.addView(par("Rodar (estimado)", peso(rodar), TINTA));
        }

        // --- cargas: el total de los últimos 30 días arriba y cada carga con su selector Casa / Público ---
        cargasBox.removeAllViews();
        cargasBox.addView(subtitulo("Cargas"));
        if (cs.isEmpty()) cargasBox.addView(fila("Todavía no hay cargas guardadas.", GRIS, 13));
        else {
            long hace30 = diaDe(System.currentTimeMillis()) - 29 * 86400000L; int n30 = 0; double kwh30 = 0, costo30 = 0;
            for (CubiHistorial.Carga x : cs) if (x.t0 >= hace30) { n30++; double kk = CubiHistorialDisco.kwh(this, x.bat1 - x.bat0); kwh30 += kk; costo30 += kk * CubiCarroCuentas.precioDe(this, CubiHistorial.esCasa(x, frecuente)); }
            cargasBox.addView(par("Últimos 30 días", n30 + (n30 == 1 ? " carga" : " cargas") + " · " + n1(kwh30) + " kWh" + (CubiCarroCuentas.hayPrecio(this) ? " · " + peso(costo30) : ""), TINTA));
        }
        for (int i = cs.size() - 1; i >= 0; i--) {
            final CubiHistorial.Carga x = cs.get(i);
            boolean casa = CubiHistorial.esCasa(x, frecuente);
            View sep = new View(this); sep.setBackgroundColor(0x22ffffff);
            LinearLayout.LayoutParams ls = new LinearLayout.LayoutParams(-1, Math.max(1, Math.round(dp))); ls.topMargin = Math.round(6 * dp); cargasBox.addView(sep, ls);
            cargasBox.addView(fila(nombreDia(diaDe(x.t0)) + " " + MiCarroWidget.hora(x.t0) + "\n" + textoCarga(x, false), VERDE, 13));
            LinearLayout sel = new LinearLayout(this); sel.setOrientation(LinearLayout.HORIZONTAL);
            for (int tp = 1; tp <= 2; tp++) {
                final int tipo = tp;
                TextView b = pastilla(tp == 1 ? "Casa" : "Público", 0x26ffffff, TINTA); b.setTextSize(12); b.setSingleLine(true); b.setBackground(activo((tp == 1) == casa));
                b.setOnClickListener(v -> { CubiHistorialDisco.cambiarTipo(this, x, tipo); pintarHistorial(); });
                LinearLayout.LayoutParams lb = new LinearLayout.LayoutParams(-2, -2); lb.rightMargin = Math.round(8 * dp); sel.addView(b, lb);
            }
            cargasBox.addView(sel);
        }
        pintarMant(ts); pintarContadores(ts); pintarPrecio(); pintarDonde(ts);
    }
    // "Carga en X 38 % → 90 %, +30,3 kWh, 52 min, ~35 kW" (lo que no se midió se omite)
    private String textoCarga(CubiHistorial.Carga x, boolean etiqueta) {
        StringBuilder s = new StringBuilder("Carga en " + lug(x.lugar) + " " + pct0(x.bat0) + " → " + pct0(x.bat1) + ", +" + n1(CubiHistorialDisco.kwh(this, x.bat1 - x.bat0)) + " kWh");
        if (!x.aprox) s.append(", ").append(dur(x.t1 - x.t0));
        if (!Double.isNaN(x.kw)) s.append(", ~").append(Math.round(x.kw)).append(" kW");
        if (x.aprox) s.append(" · aprox.");
        boolean casa = CubiHistorial.esCasa(x, frecuente);
        if (etiqueta) s.append(" · ").append(casa ? "Casa" : "Público");
        if (CubiCarroCuentas.hayPrecio(this)) s.append(" · ").append(peso(CubiHistorialDisco.kwh(this, x.bat1 - x.bat0) * CubiCarroCuentas.precioDe(this, casa)));
        return s.toString();
    }

    // ---------- costo en pesos, contadores, consumo por velocidad y mantenimiento ----------
    private static String peso(double v) { return "$ " + String.format(Locale.US, "%,.0f", v).replace(',', '.'); }
    private static String fecha(long t) { return new java.text.SimpleDateFormat("d/MM/yy", Locale.US).format(new java.util.Date(t)); }
    private static String fechaHora(long t) { return new java.text.SimpleDateFormat("d/MM HH:mm", Locale.US).format(new java.util.Date(t)); }

    // Precio con el que se cuesta cada viaje: el promedio de lo que ha costado el kWh cargado (casa y público, ponderado por
    // kWh); sin cargas, el de casa. 0 = no hay precio puesto y no se muestra ningún costo.
    private double precioMedio(List<CubiHistorial.Carga> cs) {
        if (!CubiCarroCuentas.hayPrecio(this)) return 0;
        double kwh = 0, costo = 0;
        for (CubiHistorial.Carga x : cs) { double k = CubiHistorialDisco.kwh(this, x.bat1 - x.bat0); kwh += k; costo += k * CubiCarroCuentas.precioDe(this, CubiHistorial.esCasa(x, frecuente)); }
        return kwh > 0 ? costo / kwh : CubiCarroCuentas.precioDe(this, true);
    }
    private AlertDialog.Builder dialogo(String titulo) { return new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK).setTitle(titulo); }
    private EditText campo(String pista, double v, boolean numero) {
        EditText e = new EditText(this);
        if (numero) e.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        e.setHint(pista);
        if (v > 0) e.setText(v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v));
        return e;
    }
    private static double leer(EditText e) { try { return Double.parseDouble(e.getText().toString().trim().replace(',', '.')); } catch (Exception x) { return 0; } }
    private LinearLayout columna(View... vs) {
        LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL);
        int p = Math.round(20 * dp); l.setPadding(p, p / 2, p, 0);
        for (View v : vs) l.addView(v);
        return l;
    }
    TextView chica(String s, boolean principal, View.OnClickListener al) {
        TextView t = pastilla(s, principal ? 0x330a84ff : 0x14ffffff, principal ? 0xff4fc3ff : TINTA); t.setTextSize(13); t.setOnClickListener(al);
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-2, -2); l.rightMargin = Math.round(8 * dp); t.setLayoutParams(l);
        return t;
    }
    private LinearLayout filaDe(View... vs) {
        LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.HORIZONTAL); l.setGravity(Gravity.CENTER_VERTICAL); l.setPadding(0, Math.round(4 * dp), 0, Math.round(4 * dp));
        for (View v : vs) l.addView(v);
        return l;
    }

    // la carga fue en casa (1), en cargador público (2) o que decida la app (0)
    private void cambiarTipo(CubiHistorial.Carga x) {
        dialogo("Esta carga fue en…").setItems(new String[]{"Casa", "Cargador público", "Que decida la app"}, (d, i) -> { CubiHistorialDisco.cambiarTipo(this, x, i == 0 ? 1 : i == 1 ? 2 : 0); pintarHistorial(); }).show();
    }

    private void pintarPrecio() {
        precioBox.removeAllViews();
        precioBox.addView(subtitulo("Precio del kWh"));
        boolean hay = CubiCarroCuentas.hayPrecio(this);
        double pc = CubiCarroCuentas.precioCasa(this), pp = CubiCarroCuentas.precioPublico(this);
        precioBox.addView(fila(hay ? "Casa " + (pc > 0 ? peso(pc) : "—") + " · Público " + (pp > 0 ? peso(pp) : "—") : "Con tu tarifa verás lo que cuesta cada viaje y cada carga.", TINTA, 14));
        precioBox.addView(boton("Configurar tarifa", !hay, v -> pedirPrecios()));
    }
    private void pedirPrecios() {
        final EditText a = campo("En casa (pesos por kWh)", CubiCarroCuentas.precioCasa(this), true), b = campo("En cargador público (pesos por kWh)", CubiCarroCuentas.precioPublico(this), true);
        dialogo("Precio del kWh (pesos)").setView(columna(a, b)).setPositiveButton("Guardar", (d, w) -> { CubiCarroCuentas.ponerPrecios(this, leer(a), leer(b)); pintarHistorial(); }).setNegativeButton("Cancelar", null).show();
    }

    private void pintarContadores(List<CubiHistorial.Tramo> ts) {
        contBox.removeAllViews();
        LinearLayout cab = new LinearLayout(this); cab.setOrientation(LinearLayout.HORIZONTAL); cab.setGravity(Gravity.CENTER_VERTICAL);
        cab.addView(subtitulo("Contadores"), new LinearLayout.LayoutParams(0, -2, 1));
        cab.addView(chica("+ Contador", true, v -> nuevoContador()));
        contBox.addView(cab);
        List<CubiCarroCuentas.Contador> l = CubiCarroCuentas.contadores(this);
        for (int i = 0; i < l.size(); i++) {
            final int k = i; final CubiCarroCuentas.Contador ct = l.get(i);
            List<CubiHistorial.Tramo> dentro = new ArrayList<>();
            for (CubiHistorial.Tramo x : ts) if (x.t0 >= ct.t0) dentro.add(x);
            final double[] r = suma(dentro); final double c = CubiHistorial.consumo(r[1], r[2]);
            if (i > 0) { View sep = new View(this); sep.setBackgroundColor(0x33ffffff); LinearLayout.LayoutParams ls = new LinearLayout.LayoutParams(-1, Math.max(1, Math.round(dp))); ls.topMargin = Math.round(10 * dp); ls.bottomMargin = Math.round(6 * dp); contBox.addView(sep, ls); }
            TextView t = fila(ct.nombre, TINTA, 16); t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            contBox.addView(t);
            LinearLayout gr = new LinearLayout(this); gr.setOrientation(LinearLayout.HORIZONTAL);
            gr.addView(grande(n1(r[0]) + " km", "recorridos"), new LinearLayout.LayoutParams(0, -2, 1));
            gr.addView(grande(Double.isNaN(c) ? "—" : n1(c), "kWh/100 km"), new LinearLayout.LayoutParams(0, -2, 1));
            contBox.addView(gr);
            contBox.addView(fila("desde el " + fechaHora(ct.t0), GRIS, 12));
            contBox.addView(filaDe(
                    chica("Reiniciar", false, v -> dialogo("¿Poner en cero " + ct.nombre + "?").setMessage("Lo que lleva contado queda guardado en el registro.")
                            .setPositiveButton("Poner en cero", (d, w) -> { CubiCarroCuentas.reiniciar(this, k, r[0], c); pintarHistorial(); decir(ct.nombre + " en cero (lo anterior quedó en el registro)"); }).setNegativeButton("Cancelar", null).show()),
                    peligro(chica("Borrar", false, v -> dialogo("¿Borrar el contador " + ct.nombre + "?").setMessage("Se pierde lo que lleva contado. Los reinicios anteriores se quedan en el registro.")
                            .setPositiveButton("Borrar", (d, w) -> { CubiCarroCuentas.borrar(this, k); pintarHistorial(); }).setNegativeButton("Cancelar", null).show()))));
        }
        List<String> nombres = new ArrayList<>(); List<double[]> rs = CubiCarroCuentas.reinicios(this, nombres);
        if (!rs.isEmpty()) {
            TextView t = fila((verReinicios ? "▾ " : "▸ ") + "Registro de reinicios (" + rs.size() + ")", 0xff4fc3ff, 13);
            t.setOnClickListener(v -> { verReinicios = !verReinicios; pintarHistorial(); });
            contBox.addView(t);
            for (int i = 0; verReinicios && i < Math.min(15, rs.size()); i++) {
                double[] q = rs.get(i);
                contBox.addView(fila(nombres.get(i) + " · " + fecha((long) q[0]) + " → " + fecha((long) q[1]) + " · " + n1(q[2]) + " km · " + (q[3] < 0 ? "—" : n1(q[3])) + " kWh/100 km", GRIS, 12));
            }
        }
    }
    private void nuevoContador() {
        final EditText e = campo("Nombre (por ejemplo: Semana, Viaje)", 0, false);
        dialogo("Contador nuevo").setView(columna(e)).setPositiveButton("Crear", (d, w) -> {
            String n = e.getText().toString().trim();
            if (!n.isEmpty()) { CubiCarroCuentas.agregar(this, n); pintarHistorial(); }
        }).setNegativeButton("Cancelar", null).show();
    }

    // consumo en ciudad y carretera, y por franja horaria; solo con tramos de % confiable y con 20 km o más en el grupo
    private void pintarDonde(List<CubiHistorial.Tramo> ts) {
        dondeBox.removeAllViews();
        dondeBox.addView(subtitulo("Dónde gastas más"));
        double[][] g = new double[5][2];     // km y kWh de: ciudad, carretera, mañana, tarde, noche
        Calendar cal = Calendar.getInstance();
        for (CubiHistorial.Tramo x : ts) {
            if (x.aprox || !x.conPorcentaje() || x.km <= 0 || x.pct() < 0) continue;
            double v = x.velProm(); if (Double.isNaN(v)) continue;
            double kwh = CubiHistorialDisco.kwh(this, x.pct());
            cal.setTimeInMillis(x.t0); int h = cal.get(Calendar.HOUR_OF_DAY);
            int a = v < 60 ? 0 : 1, b = h >= 5 && h < 12 ? 2 : h >= 12 && h < 19 ? 3 : 4;
            g[a][0] += x.km; g[a][1] += kwh; g[b][0] += x.km; g[b][1] += kwh;
        }
        String[] nm = {"Ciudad (menos de 60 km/h)", "Carretera (60 km/h o más)", "Mañana (5 a 12)", "Tarde (12 a 19)", "Noche (19 a 5)"};
        for (int i = 0; i < 5; i++) {
            if (i == 0 || i == 2) { TextView sg = fila(i == 0 ? "Por vía" : "Por horario", 0xff4fc3ff, 13); sg.setPadding(0, Math.round((i == 0 ? 2 : 10) * dp), 0, 0); dondeBox.addView(sg); }
            dondeBox.addView(par(nm[i], g[i][0] < 20 ? "—" : n1(g[i][1] / g[i][0] * 100) + " kWh/100 km · " + Math.round(g[i][0]) + " km", TINTA));
        }
        dondeBox.addView(nota("Se necesitan al menos 20 km con datos de batería válidos"));
    }

    // el kilometraje del tablero: el odómetro de hoy se estima sumando los km del historial (celular y rastreador)
    // Mantenimiento va plegado: una línea con el resumen (al día, cuántos pendientes o sin configurar) que se abre al tocarla
    private void pintarMant(List<CubiHistorial.Tramo> ts) {
        mantBox.removeAllViews();
        LinearLayout cuerpo = new LinearLayout(this); cuerpo.setOrientation(LinearLayout.VERTICAL);
        int vencidos = pintarMantCuerpo(ts, cuerpo);
        LinearLayout cab = new LinearLayout(this); cab.setOrientation(LinearLayout.HORIZONTAL); cab.setGravity(Gravity.CENTER_VERTICAL);
        cab.setPadding(0, Math.round(4 * dp), 0, Math.round(4 * dp));
        ImageView ic = new ImageView(this); ic.setImageDrawable(ico(R.drawable.ic_mantenimiento, 0xff4fc3ff, 22));
        cab.addView(ic, new LinearLayout.LayoutParams(Math.round(22 * dp), Math.round(22 * dp)));
        TextView tt = texto("Mantenimiento", 15, TINTA, true); tt.setPadding(Math.round(10 * dp), 0, 0, 0);
        cab.addView(tt, new LinearLayout.LayoutParams(0, -2, 1));
        boolean hay = CubiCarroCuentas.hayOdo(this);
        cab.addView(texto(!hay ? "Sin configurar" : vencidos > 0 ? vencidos + (vencidos == 1 ? " pendiente" : " pendientes") : "Al día", 13, !hay ? GRIS : vencidos > 0 ? 0xffff453a : VERDE, false));
        ImageView ch = new ImageView(this); ch.setImageDrawable(ico(R.drawable.ic_chev, GRIS, 18)); ch.setRotation(verMant ? 180 : 0);
        LinearLayout.LayoutParams lc = new LinearLayout.LayoutParams(Math.round(18 * dp), Math.round(18 * dp)); lc.leftMargin = Math.round(8 * dp);
        cab.addView(ch, lc);
        cuerpo.setVisibility(verMant ? View.VISIBLE : View.GONE);
        cab.setOnClickListener(v -> { verMant = !verMant; android.transition.TransitionManager.beginDelayedTransition(hoja); cuerpo.setVisibility(verMant ? View.VISIBLE : View.GONE); ch.animate().rotation(verMant ? 180 : 0).setDuration(180).start(); });
        mantBox.addView(cab); mantBox.addView(cuerpo);
    }
    // lo de adentro de Mantenimiento (odómetro y recordatorios); devuelve cuántos recordatorios están vencidos
    private int pintarMantCuerpo(List<CubiHistorial.Tramo> ts, LinearLayout mantBox) {
        int vencidos = 0;
        if (!CubiCarroCuentas.hayOdo(this)) {
            mantBox.addView(fila("Escribe lo que marca el tablero y la app te dice cuándo toca rotar llantas, la revisión y los frenos.", GRIS, 13));
            mantBox.addView(boton("Poner kilometraje del tablero", false, v -> pedirOdo()));
            return 0;
        }
        final double base = CubiCarroCuentas.odoBase(this), odo = base + CubiCarroCuentas.kmDesde(ts, CubiCarroCuentas.odoBaseT(this));
        mantBox.addView(fila("Odómetro estimado: " + Math.round(odo) + " km (lo pusiste el " + fecha(CubiCarroCuentas.odoBaseT(this)) + " con " + Math.round(base) + " km)", TINTA, 14));
        double[] dif = CubiCarroCuentas.odoDif(this);
        if (dif != null) {
            double z = (dif[0] - dif[1]) / dif[1] * 100;
            mantBox.addView(fila("La app contó " + Math.round(dif[0]) + " km, el tablero " + Math.round(dif[1]) + " km: " + (z > 0 ? "+" : "") + n1(z) + " % de diferencia" + (z > 0.5 ? " (cuenta de más)" : z < -0.5 ? " (cuenta de menos)" : ""), GRIS, 12));
        }
        mantBox.addView(filaDe(chica("Corregir con el tablero", false, v -> pedirOdo())));
        List<CubiCarroCuentas.Recordatorio> rs = CubiCarroCuentas.recordatorios(this);
        long ahora = System.currentTimeMillis();
        for (int i = 0; i < rs.size(); i++) {
            final int k = i; CubiCarroCuentas.Recordatorio r = rs.get(i);
            double uk = r.ultKm >= 0 ? r.ultKm : base; long ut = r.ultT >= 0 ? r.ultT : CubiCarroCuentas.odoBaseT(this);
            List<String> partes = new ArrayList<>(); boolean vencido = false;
            if (r.km > 0) { double falta = uk + r.km - odo; if (falta <= 0) { vencido = true; partes.add("pasado por " + Math.round(-falta) + " km"); } else partes.add("faltan " + Math.round(falta) + " km"); }
            if (r.meses > 0) {
                Calendar c = Calendar.getInstance(); c.setTimeInMillis(ut); c.add(Calendar.MONTH, r.meses);
                if (c.getTimeInMillis() <= ahora) { vencido = true; partes.add("vencido desde el " + fecha(c.getTimeInMillis())); } else partes.add("vence el " + fecha(c.getTimeInMillis()));
            }
            if (vencido) vencidos++;
            TextView t = fila(r.nombre + (partes.isEmpty() ? " · sin intervalo" : " · " + android.text.TextUtils.join(" · ", partes)), vencido ? 0xffff453a : TINTA, 14);
            t.setOnClickListener(v -> editarRecordatorio(k)); t.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
            mantBox.addView(filaDe(chica("Hecho", false, v -> { CubiCarroCuentas.hecho(this, k, odo); pintarHistorial(); }), t));
        }
        mantBox.addView(fila("Toca el nombre de un recordatorio para cambiar cada cuánto toca.", GRIS, 12));
        return vencidos;
    }
    private void pedirOdo() {
        final boolean hay = CubiCarroCuentas.hayOdo(this);
        List<CubiHistorial.Tramo> ts = CubiHistorialDisco.tramos(this);
        final double contado = hay ? CubiCarroCuentas.kmDesde(ts, CubiCarroCuentas.odoBaseT(this)) : 0;
        final EditText e = campo("Kilometraje del tablero (km)", hay ? Math.round(CubiCarroCuentas.odoBase(this) + contado) : 0, true);
        dialogo("Kilometraje del tablero").setMessage("Escribe lo que marca el odómetro ahora.").setView(columna(e)).setPositiveButton("Guardar", (d, w) -> {
            double v = leer(e);
            if (v > 0) { CubiCarroCuentas.ponerOdo(this, v, contado); pintarHistorial(); }
        }).setNegativeButton("Cancelar", null).show();
    }
    private void editarRecordatorio(final int k) {
        List<CubiCarroCuentas.Recordatorio> rs = CubiCarroCuentas.recordatorios(this);
        if (k >= rs.size()) return;
        final EditText a = campo("Cada cuántos km (0 = no cuenta)", rs.get(k).km, true), b = campo("Cada cuántos meses (0 = no cuenta)", rs.get(k).meses, true);
        dialogo(rs.get(k).nombre).setView(columna(a, b)).setPositiveButton("Guardar", (d, w) -> { CubiCarroCuentas.cambiarIntervalo(this, k, (int) leer(a), (int) leer(b)); pintarHistorial(); }).setNegativeButton("Cancelar", null).show();
    }

    // batería dibujada: contorno redondeado, relleno según el % (verde más de 50, naranja 20 a 50, rojo menos de 20)
    static final class BateriaView extends View {
        private double soc;
        private final android.graphics.Paint pn = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        BateriaView(android.content.Context c) { super(c); }
        void poner(double s) { soc = Math.max(0, Math.min(100, s)); invalidate(); }
        @Override protected void onDraw(android.graphics.Canvas cv) {
            float w = getWidth(), h = getHeight(), d = getResources().getDisplayMetrics().density, g = 2 * d, nub = 3 * d;
            int col = soc > 50 ? 0xff30d158 : soc >= 20 ? 0xffff9f43 : 0xffff453a;
            pn.setStyle(android.graphics.Paint.Style.STROKE); pn.setStrokeWidth(g); pn.setColor(0xffdfe4f5);
            android.graphics.RectF cuerpo = new android.graphics.RectF(g / 2, g / 2, w - nub - g / 2, h - g / 2);
            cv.drawRoundRect(cuerpo, 5 * d, 5 * d, pn);
            pn.setStyle(android.graphics.Paint.Style.FILL);
            cv.drawRoundRect(new android.graphics.RectF(w - nub, h * 0.32f, w, h * 0.68f), d, d, pn);
            pn.setColor(col);
            float in = g * 1.8f, ancho = (cuerpo.width() - 2 * in) * (float) (soc / 100);
            if (ancho > 0) cv.drawRoundRect(new android.graphics.RectF(cuerpo.left + in, cuerpo.top + in, cuerpo.left + in + Math.max(ancho, 2 * d), cuerpo.bottom - in), 3 * d, 3 * d, pn);
        }
    }
    // barras de km por día
    static final class BarrasView extends View {
        private double[] v = new double[0]; private String[] et = new String[0]; private boolean valores;
        private final android.graphics.Paint pn = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        BarrasView(android.content.Context c) { super(c); }
        void poner(double[] km, String[] e, boolean val) { v = km; et = e; valores = val; invalidate(); }
        @Override protected void onDraw(android.graphics.Canvas cv) {
            float d = getResources().getDisplayMetrics().density, w = getWidth(), h = getHeight(), pie = 16 * d, tope = 14 * d;
            double max = 1; for (double x : v) max = Math.max(max, x);
            float paso = w / Math.max(1, v.length), ancho = paso * 0.62f;
            pn.setTextAlign(android.graphics.Paint.Align.CENTER); pn.setTextSize(10 * d);
            for (int i = 0; i < v.length; i++) {
                float cx = paso * (i + 0.5f), alto = Math.max((float) (v[i] / max) * (h - pie - tope), 2 * d);
                pn.setColor(v[i] > 0 ? 0xff4fc3ff : 0x26ffffff);
                cv.drawRoundRect(new android.graphics.RectF(cx - ancho / 2, h - pie - alto, cx + ancho / 2, h - pie), 3 * d, 3 * d, pn);
                pn.setColor(0xff9aa3bf);
                cv.drawText(et[i], cx, h - 3 * d, pn);
                if (valores && v[i] > 0) { pn.setColor(0xfff5f7ff); cv.drawText(Math.round(v[i]) + " km", cx, h - pie - alto - 3 * d, pn); }
            }
        }
    }

    // ---------- datos ----------
    private void refrescar() {
        if (!SinoTrack.configurado(this)) return;
        new Thread(() -> {
            SinoTrack.Posicion p = SinoTrack.ultima(this);
            if (p != null) SinoTrack.prefs(this).edit().putString("sinoUltima", p.json().toString()).putLong("sinoUltimaEn", System.currentTimeMillis()).apply();
            String err = SinoTrack.ultimoError;
            if (p != null) CubiHistorialDisco.llenarHuecos(this, false);   // recorridos de cuando el celular no estaba con el carro (como mucho cada 3 min)
            runOnUiThread(() -> {
                if (isFinishing()) return;
                if (p != null) pos = p;
                else if (pos == null) chip.setText("No pude ver el carro: " + err);
                pintar();
                if (p != null && !kmPedido) { kmPedido = true; kmDeHoy(); }
                if (pendienteVivo && pos != null) cargarRecorrido(false);
                pintarHistorial();      // por si entraron recorridos nuevos del rastreador
            });
            MiCarroWidget.pintar(this);
        }).start();
    }

    private void pintar() {
        if (pos == null) return;
        if (pos.andando()) {
            chip.setText("En movimiento " + pos.vel + " km/h");
            chip.setBackground(vidrio(0x3330d158, 999)); chip.setTextColor(VERDE);
        } else {
            long d = pos.parqueadoDesde();
            if (pos.prendido() == 1) {   // prendido pero quieto (en un trancón, esperando a alguien)
                chip.setText("Encendido · quieto" + (d > 0 ? " desde las " + MiCarroWidget.hora(d) : ""));
                chip.setBackground(vidrio(0x3330d158, 999)); chip.setTextColor(VERDE);
            } else {
                chip.setText((pos.prendido() == 0 ? "Apagado · parqueado " : "Parqueado ") + (d > 0 ? MiCarroWidget.hace(d) + " · desde las " + MiCarroWidget.hora(d) : "· visto " + MiCarroWidget.hace(pos.tiempo * 1000)));
                chip.setBackground(vidrio(0x33ff9f43, 999)); chip.setTextColor(NARANJA);
            }
        }
        crudo.setText("Último reporte del rastreador: " + MiCarroWidget.hace(pos.tiempo * 1000) + " (" + MiCarroWidget.hora(pos.tiempo * 1000) + ")"
                + (pos.detalle.isEmpty() ? "" : "\nEstados: " + pos.detalle + (pos.prendido() < 0 ? "" : "  · motor " + (pos.prendido() == 1 ? "encendido" : "apagado"))));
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

    private void cargarRecorrido() { cargarRecorrido(false); }
    // silencioso = el refresco en vivo: no mueve la cámara ni avisa con mensajes
    private void cargarRecorrido(boolean silencioso) {
        if (!silencioso && linea != null) { linea.remove(); linea = null; }
        if (!verRecorrido || pos == null) return;
        if (mapa == null) { if (vista == null && !silencioso) decir("Sin mapa de Google no se puede dibujar el recorrido"); return; }
        pendienteVivo = false;
        final String eq = pos.equipo; final long[] r = rango(); final int cual = dia;
        new Thread(() -> {
            List<double[]> l = SinoTrack.recorrido(this, eq, r[0], r[1]);
            runOnUiThread(() -> {
                if (isFinishing() || mapa == null || !verRecorrido || cual != dia) return;
                if (l.size() < 2) { if (linea != null) { linea.remove(); linea = null; } if (!silencioso) decir("Ese día no hay recorrido"); return; }
                if (linea != null) { linea.remove(); linea = null; }
                PolylineOptions o = new PolylineOptions().width(7 * dp).color(0xff4fc3ff).geodesic(false);
                LatLngBounds.Builder bb = new LatLngBounds.Builder();
                for (double[] q : l) { LatLng x = new LatLng(q[0], q[1]); o.add(x); bb.include(x); }
                linea = mapa.addPolyline(o);
                double km = SinoTrack.km(l);
                if (silencioso) { hoyKm.setText("Hoy " + n1(km) + " km"); return; }
                try { mapa.animateCamera(CameraUpdateFactory.newLatLngBounds(bb.build(), Math.round(50 * dp))); } catch (Throwable ignored) { }
                decir((cual == 0 ? "Hoy " : cual == 1 ? "Ayer " : "Ese día ") + (km < 10 ? String.format(Locale.US, "%.1f", km).replace('.', ',') : String.valueOf(Math.round(km))) + " km");
            });
        }).start();
    }
    void decir(String s) { android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show(); }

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
    @Override protected void onResume() { super.onResume(); if (vista != null) vista.onResume(); ui.post(cada); ui.postDelayed(enVivo, 30000); }
    @Override protected void onPause() { if (historialRastreador != null) historialRastreador.parar(); ui.removeCallbacks(cada); ui.removeCallbacks(enVivo); if (vista != null) vista.onPause(); super.onPause(); }
    @Override protected void onStop() { if (vista != null) vista.onStop(); super.onStop(); }
    @Override protected void onDestroy() { if (vista != null) vista.onDestroy(); super.onDestroy(); }
    @Override public void onLowMemory() { super.onLowMemory(); if (vista != null) vista.onLowMemory(); }
    @Override protected void onSaveInstanceState(Bundle b) {
        super.onSaveInstanceState(b);
        if (vista != null) { Bundle m = new Bundle(); vista.onSaveInstanceState(m); b.putBundle("mapa", m); }
    }
}
