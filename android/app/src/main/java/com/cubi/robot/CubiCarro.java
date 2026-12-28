package com.cubi.robot;

import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Surface;

import androidx.annotation.NonNull;
import androidx.car.app.AppManager;
import androidx.car.app.CarAppService;
import androidx.car.app.CarContext;
import androidx.car.app.Screen;
import androidx.car.app.Session;
import androidx.car.app.SurfaceCallback;
import androidx.car.app.SurfaceContainer;
import androidx.car.app.model.Action;
import androidx.car.app.model.ActionStrip;
import androidx.car.app.model.CarIcon;
import androidx.car.app.model.ItemList;
import androidx.car.app.model.ListTemplate;
import androidx.car.app.model.Row;
import androidx.car.app.model.Template;
import androidx.car.app.navigation.model.NavigationTemplate;
import androidx.car.app.validation.HostValidator;
import androidx.core.graphics.drawable.IconCompat;

import java.util.List;
import java.util.Locale;

// Cubi en la pantalla del carro (Android Auto). Se anuncia como app de navegación porque solo esas pueden dibujar
// libremente y salir en la vista dividida; no navega: pinta la carita, el giro que el celular lee de Maps o Waze, el
// mini mapa de calles (si "Modo mapa" está prendido) y lo que suena. Todo sale de CubiService; nada toca el carro.
public class CubiCarro extends CarAppService {
    @NonNull @Override public HostValidator createHostValidator() { return HostValidator.ALLOW_ALL_HOSTS_VALIDATOR; }

    @NonNull @Override public Session onCreateSession() {
        return new Session() {
            @NonNull @Override public Screen onCreateScreen(@NonNull Intent intent) {
                if (CubiService.yo != null) CubiService.yo.carroPrende();
                else { servicio(getCarContext()); new Handler(Looper.getMainLooper()).postDelayed(() -> { if (CubiService.yo != null) CubiService.yo.carroPrende(); }, 2000); }
                navegar(intent);
                return new Pantalla(getCarContext());
            }
            @Override public void onNewIntent(@NonNull Intent intent) { navegar(intent); }
            // "Ok Google, llévame a tal parte": el carro se lo pide a la app de navegación que esté abierta, o sea a Cubi.
            // Cubi traza su ruta a ese sitio y le pasa el viaje a Google Maps, que es quien da las indicaciones.
            // ponytail: abrir Maps desde aquí depende de que el celular lo permita (permiso de mostrarse sobre otras apps);
            // si no arranca, queda la ruta de Cubi y el botón "Ir con Google Maps" de la app.
            private void navegar(Intent i) {
                android.net.Uri d = i == null ? null : i.getData();
                if (d == null || !androidx.car.app.CarContext.ACTION_NAVIGATE.equals(i.getAction())) return;
                String[] l = IrActivity.lugar(d.getEncodedSchemeSpecificPart());
                if (l == null) return;
                String q = l[0], punto = l[1];
                if (punto != null) { irA(getCarContext(), q, punto); return; }
                final String qq = q; final CarContext cc = getCarContext();
                // después de este llamado: al arrancar todavía no está puesta la pantalla principal
                new Handler(Looper.getMainLooper()).post(() -> { try { cc.getCarService(androidx.car.app.ScreenManager.class).push(new Buscar(cc, qq)); } catch (Exception e) { irA(cc, qq); } });
            }
        };
    }
    // Si el carro abre Mascota Auto y en el celular no se ha abierto (tras reiniciarlo, por ejemplo), el servicio no está:
    // sin él no hay baches, Mapi, destino ni mapa. Se prende desde aquí.
    private static long servicioPedido;
    // la mascota de Mascota Auto: 0 Zelda, 1 Charlotte, 2 Polo (antes solo estaba "charlotte" sí o no)
    static int mascota(SharedPreferences p) { return Math.min(2, Math.max(0, p.getInt("mascota", p.getBoolean("charlotte", false) ? 1 : 0))); }
    static void servicio(android.content.Context c) {
        long t = System.currentTimeMillis();
        if (CubiService.yo != null || t - servicioPedido < 15000) return;
        servicioPedido = t;
        try {
            Intent i = new Intent(c.getApplicationContext(), CubiService.class);
            if (android.os.Build.VERSION.SDK_INT >= 26) c.getApplicationContext().startForegroundService(i); else c.getApplicationContext().startService(i);
            CubiCarroDatos.registrar(c, "SERVICIO lo prendió el carro");
        } catch (Throwable e) { CubiCarroDatos.registrar(c, "SERVICIO el carro no pudo prenderlo: " + e.getClass().getSimpleName()); }
    }
    // el servicio apenas está arrancando: se le da el destino en cuanto esté (hasta 10 s)
    private static void destinoLuego(String punto, String nombre, int n) {
        if (CubiService.yo != null) CubiService.yo.destino(punto, nombre);
        else if (n < 20) new Handler(Looper.getMainLooper()).postDelayed(() -> destinoLuego(punto, nombre, n + 1), 500);
    }
    // Cubi traza su ruta a ese sitio y trata de arrancar el viaje en Google Maps
    private static String irQ = ""; private static long irCuando;
    static void irA(CarContext c, String q) { irA(c, q, q); }
    // q: lo que se le pide a Maps (el nombre). paraCubi: lo que busca Cubi (el punto exacto si el carro lo mandó).
    static void irA(CarContext c, String q, String paraCubi) {
        long ya = System.currentTimeMillis();
        if (q.equalsIgnoreCase(irQ) && ya - irCuando < 15000) return;   // el mismo pedido que vuelve (ver abajo)
        irQ = q; irCuando = ya;
        if (CubiService.yo != null) CubiService.yo.destino(paraCubi, q); else destinoLuego(paraCubi, q, 0);
        if (Buscar.esPunto(paraCubi) && q.indexOf(',') < 0) q = paraCubi;   // "Casa" a secas no le dice nada a Maps: va el punto
        if (CubiGoogle.lista(c)) return;                             // con la llave puesta navega Google dentro de Cubi: no se abre la app de Maps
        // Por la vía del carro: se le pide a la app de navegación del carro. No depende de que el celular esté desbloqueado.
        // Si el carro se lo devuelve a Cubi, llega aquí otra vez y lo frena la línea de arriba.
        try { c.startCarApp(new Intent(CarContext.ACTION_NAVIGATE, android.net.Uri.parse("geo:0,0?q=" + android.net.Uri.encode(q)))); } catch (Exception e) { }
        // Maps se abre en la pantalla del celular (y el carro lo proyecta). Desde el contexto del carro Android lo intenta
        // abrir en la pantalla virtual del carro y lo niega ("Permission Denial ... launchDisplayId"): visto en el registro.
        try {
            android.content.Context app = CubiService.yo != null ? CubiService.yo : c.getApplicationContext();
            app.startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("google.navigation:q=" + android.net.Uri.encode(q)))
                    .setPackage("com.google.android.apps.maps").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    android.app.ActivityOptions.makeBasic().setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY).toBundle());
        } catch (Exception e) { }
    }

    // Las listas de Spotify del usuario (con Spotify conectado en la app): tocar una la pone a sonar. De a 5 por pantalla.
    static class Listas extends Screen {
        private java.util.List<String[]> ls; private String aviso = ""; private int desde;
        Listas(CarContext c) {
            super(c);
            new Thread(() -> {
                java.util.List<String[]> r = null; String a = "";
                try { SpotifyApi sp = new SpotifyApi(c); if (!sp.conectado()) a = "Conecta Spotify en la app Mascota Auto del celular."; else r = sp.listas(); }
                catch (Exception e) { a = "No pude traer tus listas (¿hay internet?)."; }
                final java.util.List<String[]> rr = r == null ? new java.util.ArrayList<>() : r; final String aa = a;
                new Handler(Looper.getMainLooper()).post(() -> { if (getLifecycle().getCurrentState() == androidx.lifecycle.Lifecycle.State.DESTROYED) return; ls = rr; aviso = aa; invalidate(); });
            }).start();
        }
        @NonNull @Override public Template onGetTemplate() {
            ListTemplate.Builder b = new ListTemplate.Builder().setTitle("Tus listas de Spotify").setHeaderAction(Action.BACK);
            if (ls == null) return b.setLoading(true).build();
            ItemList.Builder l = new ItemList.Builder().setNoItemsMessage(aviso.isEmpty() ? "No tienes listas guardadas." : aviso);
            for (int i = desde; i < ls.size() && i < desde + 5; i++) {
                final String[] o = ls.get(i);
                Row.Builder f = new Row.Builder().setTitle(o[0].isEmpty() ? "Lista" : o[0]).setOnClickListener(() -> {
                    if (o[1].isEmpty()) return;                       // solo es un aviso: falta volver a conectar Spotify
                    final CarContext cc = getCarContext();
                    new Thread(() -> {
                        if (!new SpotifyApi(cc).poner(o[1])) new Handler(Looper.getMainLooper()).post(() -> {
                            try { androidx.car.app.CarToast.makeText(cc, "Spotify no pudo poner esa lista", androidx.car.app.CarToast.LENGTH_LONG).show(); } catch (Exception ignored) { }
                        });
                    }).start();
                    getScreenManager().popToRoot();
                });
                if (!o[2].isEmpty()) f.addText(o[2]);
                l.addItem(f.build());
            }
            if (ls.size() > 5) l.addItem(new Row.Builder().setTitle(desde + 5 < ls.size() ? "Más listas…" : "Volver al principio").setOnClickListener(() -> { desde = desde + 5 < ls.size() ? desde + 5 : 0; invalidate(); }).build());
            return b.setSingleList(l.build()).build();
        }
    }

    // El buscador de destino. Abre con el teclado guardado y la lista de los últimos destinos; al buscar (escrito o
    // dictado) muestra los sitios que se llaman así, del más cercano al más lejano, para escoger uno.
    static class Buscar extends Screen {
        private java.util.List<String[]> ops;                         // {nombre, dónde queda, "lat,lon", "12 km"}
        private boolean buscando; private String aviso = "";
        private String inicial = "";                                  // lo que se pidió por voz: se busca apenas abre
        private String sesion = java.util.UUID.randomUUID().toString(); private long tecleo;   // sugerencias de Google: una sesión por búsqueda
        Buscar(CarContext c) {
            super(c); ops = favoritos(c);
            for (String[] r : recientes(c)) { boolean ya = false; for (String[] f : ops) ya |= f[2].equals(r[2]) || f[0].equals(r[0]); if (!ya) ops.add(r); }
        }
        Buscar(CarContext c, String q) { this(c, q, true); }
        Buscar(CarContext c, String q, boolean solo) { this(c); inicial = q; buscar(q, solo); }
        // solo: viene de la voz; si no hay de dónde escoger (uno solo o ninguno) se va derecho, como antes
        private void buscar(final String q, final boolean solo) {
            buscando = true; aviso = ""; invalidate();
            new Thread(() -> {
                java.util.List<String[]> r = null; String a = "";
                try { r = CubiService.yo == null ? null : CubiService.yo.sitios(q, true); r = conFavoritos(getCarContext(), q, r); if (r == null || r.isEmpty()) a = "No encontré “" + q + "”. Prueba con otro nombre o agrega la ciudad."; }
                catch (Exception e) { a = "No pude buscar (¿hay internet?)."; }
                final java.util.List<String[]> rr = r; final String aa = a;
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (getLifecycle().getCurrentState() == androidx.lifecycle.Lifecycle.State.DESTROYED) return;   // ya se salió de esta pantalla
                    buscando = false; aviso = aa; if (rr != null && !rr.isEmpty()) ops = rr;
                    if (solo && rr != null && rr.size() == 1) { escoger(rr.get(0)); return; }
                    if (solo && (rr == null || rr.isEmpty())) { irA(getCarContext(), q); getScreenManager().popToRoot(); return; }
                    invalidate();
                });
            }).start();
        }
        // "primero lo de casa": los favoritos (Casa, Trabajo...) que coinciden con lo escrito salen de primeros, con su
        // distancia, si quedan a menos de 50 km (si no, estoy lejos de casa y no estorban)
        private static String sinTilde(String t) {
            return java.text.Normalizer.normalize(t.toLowerCase(Locale.ROOT), java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", "").trim();
        }
        static java.util.List<String[]> conFavoritos(android.content.Context c, String q, java.util.List<String[]> r) {
            String n = sinTilde(q);
            CubiService sv = CubiService.yo;
            if (n.length() < 3) return r;
            java.util.ArrayList<String[]> l = new java.util.ArrayList<>();
            for (String[] f : favoritosConPunto(c)) {
                String nom = sinTilde(f[0]), dst = sinTilde(f[1]);
                if (!nom.contains(n) && !dst.contains(n)) continue;
                String km = "fav";
                try {
                    String[] ll = f[2].split(",");
                    if (sv != null && !Double.isNaN(sv.posLat)) {
                        double la = Double.parseDouble(ll[0]), d = Math.hypot((la - sv.posLat) * 111.32, (Double.parseDouble(ll[1]) - sv.posLon) * 111.32 * Math.cos(Math.toRadians(la)));
                        if (d > 50) continue;
                        km = CubiGoogleApis.km(d * 1000);
                    }
                } catch (Exception e) { continue; }
                l.add(new String[]{"★ " + f[0], f[1], f[2], km});
            }
            if (r != null) l.addAll(r);
            return l;
        }
        // los favoritos se guardan desde la app (pestaña Mapa): nombre y destino escrito; van con estrella y sin punto fijo
        static java.util.List<String[]> favoritos(android.content.Context c) {
            java.util.ArrayList<String[]> l = new java.util.ArrayList<>();
            for (String r : c.getSharedPreferences("cubi", 0).getString("destinosFav", "").split("\n")) { String[] p = r.split("\t"); if (p.length == 2) l.add(esPunto(p[1]) ? new String[]{"★ " + p[0], "", p[1], ""} : new String[]{"★ " + p[0], p[1], "", ""}); }
            return l;
        }
        // los favoritos con su punto (se busca una vez al guardarlos, o la primera vez que se necesitan): para la tarjeta
        // de recomendados, como Casa y Trabajo en Google. Casa y Trabajo primero.
        private static final java.util.concurrent.ConcurrentHashMap<String, Long> favBuscado = new java.util.concurrent.ConcurrentHashMap<>();   // cuándo se intentó: si falla, otra vez a los 10 min
        static boolean esPunto(String t) { return t.matches("-?\\d+\\.\\d+,-?\\d+\\.\\d+"); }
        // "Guardar donde estoy" (Casa, Trabajo...): el favorito es el punto mismo, sin buscar ninguna dirección. Solo queda en
        // el celular. Google no deja leer la Casa ni los sitios guardados de Maps. Responde true si quedó.
        @android.annotation.SuppressLint("MissingPermission")
        static void favAqui(android.content.Context c, String nombre, java.util.function.Consumer<Boolean> listo) { favAqui(c, nombre, "", listo); }
        @android.annotation.SuppressLint("MissingPermission")
        private static void favAqui(android.content.Context c, String nombre, String sin, java.util.function.Consumer<Boolean> listo) {   // sin: las fuentes que ya fallaron
            try {
                android.location.LocationManager lm = c.getSystemService(android.location.LocationManager.class);
                String pr = null;
                for (String x : new String[]{"fused", "network", "gps"}) if (pr == null && !sin.contains(x) && lm.getAllProviders().contains(x) && lm.isProviderEnabled(x)) pr = x;
                final String este = pr;
                if (pr == null) { listo.accept(false); return; }
                // una ubicación de ahora, no la última guardada; con más de 100 m de error no sirve para una casa
                androidx.core.location.LocationManagerCompat.getCurrentLocation(lm, pr, (android.os.CancellationSignal) null, androidx.core.content.ContextCompat.getMainExecutor(c), l -> {
                    boolean sirve = l != null && l.hasAccuracy() && l.getAccuracy() <= 100 && Math.abs(l.getLatitude()) + Math.abs(l.getLongitude()) > 0.001;
                    if (sirve) {
                        SharedPreferences p = c.getSharedPreferences("cubi", 0);
                        StringBuilder sb = new StringBuilder(nombre + "\t" + String.format(Locale.US, "%.6f,%.6f", l.getLatitude(), l.getLongitude()));
                        for (String r : p.getString("destinosFav", "").split("\n")) if (r.contains("\t") && !r.split("\t")[0].equalsIgnoreCase(nombre)) sb.append('\n').append(r);
                        p.edit().putString("destinosFav", sb.toString()).apply();
                    }
                    if (sirve) listo.accept(true); else favAqui(c, nombre, sin + este + " ", listo);   // con la siguiente fuente, hasta que no queden
                });
            } catch (Exception e) { listo.accept(false); }           // sin permiso de ubicación
        }
        static void favPunto(android.content.Context c, String nombre, String destino) {
            if (CubiService.yo == null) return;
            favBuscado.put(nombre + "\t" + destino, System.currentTimeMillis());
            try {
                String pt = null;
                java.util.List<String[]> r = CubiService.yo.sitios(destino);
                if (r != null) for (String[] o : r) if (o[2].contains(",")) { pt = o[2]; break; }
                if (pt == null && CubiGoogleApis.hay(c)) {
                    r = CubiService.yo.sitios(destino, true);
                    if (r != null && !r.isEmpty()) pt = r.get(0)[2].startsWith("pid:") ? CubiGoogleApis.punto(c, r.get(0)[2].substring(4), java.util.UUID.randomUUID().toString()) : r.get(0)[2];
                }
                if (pt != null) c.getSharedPreferences("cubi", 0).edit().putString("favPt\t" + nombre + "\t" + destino, pt).apply();
            } catch (Exception ignored) { }
        }
        static java.util.List<String[]> favoritosConPunto(android.content.Context c) {
            java.util.ArrayList<String[]> l = new java.util.ArrayList<>();
            SharedPreferences p = c.getSharedPreferences("cubi", 0);
            for (String r : p.getString("destinosFav", "").split("\n")) {
                String[] q = r.split("\t"); if (q.length != 2) continue;
                String pt = esPunto(q[1]) ? q[1] : p.getString("favPt\t" + q[0] + "\t" + q[1], "");
                if (esPunto(q[1])) q[1] = "";                             // para no mostrar las coordenadas
                if (pt.isEmpty()) {                                       // esto corre en cada cuadro: el hilo solo se abre cuando toca
                    final String n = q[0], d = q[1]; Long t = favBuscado.get(n + "\t" + d); long ya = System.currentTimeMillis();
                    if (CubiService.yo != null && (t == null || ya - t > 600000)) { favBuscado.put(n + "\t" + d, ya); new Thread(() -> favPunto(c, n, d)).start(); }
                    if (q[1].isEmpty()) continue;                            // sin punto ni dirección no hay a dónde ir
                    // sin punto todavía (la dirección no se encontró): sale igual, sin tiempo; tocarlo busca la dirección
                }
                String low = q[0].toLowerCase(Locale.ROOT);
                if (low.contains("casa") || low.contains("hogar") || low.contains("trabajo") || low.contains("oficina")) l.add(0, new String[]{q[0], q[1], pt, "fav"});
                else l.add(new String[]{q[0], q[1], pt, "fav"});
            }
            return l;
        }
        static java.util.List<String[]> recientes(android.content.Context c) {
            java.util.ArrayList<String[]> l = new java.util.ArrayList<>();
            for (String r : c.getSharedPreferences("cubi", 0).getString("destinosUsados", "").split("\n")) { String[] p = r.split("\t"); if (p.length == 3) l.add(new String[]{p[0], p[1], p[2], ""}); }
            return l;
        }
        static void usado(android.content.Context c, String[] o) {    // a la lista de los últimos destinos
            SharedPreferences p = c.getSharedPreferences("cubi", 0);
            StringBuilder sb = new StringBuilder(o[0] + "\t" + o[1] + "\t" + o[2]); int n = 1;
            for (String[] r : recientes(c)) if (!r[2].equals(o[2]) && n++ < 6) sb.append('\n').append(r[0]).append('\t').append(r[1]).append('\t').append(r[2]);
            p.edit().putString("destinosUsados", sb.toString()).apply();
        }
        private void escoger(String[] o) {
            if (o[2].startsWith("pid:")) {                            // una sugerencia de Google: primero se pide su punto
                final String id = o[2].substring(4), ses = sesion; sesion = java.util.UUID.randomUUID().toString();
                buscando = true; invalidate();
                new Thread(() -> {
                    String p = CubiGoogleApis.punto(getCarContext(), id, ses);
                    new Handler(Looper.getMainLooper()).post(() -> {
                        buscando = false;
                        if (p == null) { irA(getCarContext(), o[0] + (o[1].isEmpty() ? "" : ", " + o[1])); getScreenManager().popToRoot(); }
                        else escoger(new String[]{o[0], o[1], p, o[3]});
                    });
                }).start();
                return;
            }
            if (o[2].isEmpty()) { irA(getCarContext(), o[1]); getScreenManager().popToRoot(); return; }   // un favorito: se busca por su texto, el más cercano
            if (!o[0].startsWith("★ ")) usado(getCarContext(), o);   // los favoritos ya tienen su puesto
            irA(getCarContext(), o[0].replace("★ ", "") + (o[1].isEmpty() ? "" : ", " + o[1]), o[2]);
            getScreenManager().popToRoot();
        }
        @NonNull @Override public Template onGetTemplate() {
            androidx.car.app.model.SearchTemplate.Builder b = new androidx.car.app.model.SearchTemplate.Builder(new androidx.car.app.model.SearchTemplate.SearchCallback() {
                // mientras se escribe: las sugerencias de Google (como en Google Maps), a los 0,35 s de dejar de escribir
                @Override public void onSearchTextChanged(@NonNull String t) {
                    final String q = t.trim(); final long yo = ++tecleo;
                    if (q.length() < 3 || !CubiGoogleApis.hay(getCarContext())) return;
                    new Handler(Looper.getMainLooper()).postDelayed(() -> {
                        if (yo != tecleo) return;
                        new Thread(() -> {
                            CubiService sv = CubiService.yo;
                            java.util.List<String[]> r = CubiGoogleApis.sugerencias(getCarContext(), q, sv == null ? Double.NaN : sv.posLat, sv == null ? 0 : sv.posLon, sesion);
                            new Handler(Looper.getMainLooper()).post(() -> { if (yo == tecleo && r != null && !r.isEmpty()) { ops = conFavoritos(getCarContext(), q, r); aviso = ""; invalidate(); } });
                        }).start();
                    }, 350);
                }
                @Override public void onSearchSubmitted(@NonNull String t) {
                    final String q = t.trim();
                    if (!q.isEmpty() && !buscando) buscar(q, false);
                }
            }).setHeaderAction(Action.BACK).setSearchHint("¿A dónde vamos?").setShowKeyboardByDefault(false);
            if (!inicial.isEmpty()) b.setInitialSearchText(inicial);
            if (buscando) return b.setLoading(true).build();
            ItemList.Builder l = new ItemList.Builder().setNoItemsMessage(aviso.isEmpty() ? "Toca arriba para escribir o dictar el destino" : aviso);
            int n = 0;
            if (aviso.isEmpty()) for (String[] o : ops) {
                if (n++ >= 6) break;
                Row.Builder f = new Row.Builder().setTitle(o[0] + (o[3].isEmpty() ? "" : "  ·  " + o[3])).setOnClickListener(() -> escoger(o));
                if (!o[1].isEmpty()) f.addText(o[1]);
                l.addItem(f.build());
            }
            return b.setItemList(l.build()).build();
        }
    }

    static class Pantalla extends Screen implements SurfaceCallback {
        private final Handler h = new Handler(Looper.getMainLooper());
        private final SharedPreferences prefs;
        private final Rect zona = new Rect(), firme = new Rect();   // lo que se ve, y lo que además queda libre de botones
        private final Lienzo lienzo = new Lienzo();
        private Surface sup;
        private int ancho, alto;
        private boolean sonaba;
        private final Runnable cuadro = new Runnable() {
            // Repinta justo cuando toca el cuadro siguiente de la gata (24 por segundo). Antes esperaba 33 ms DESPUÉS de dibujar:
            // con lo que tarda el dibujo el ritmo quedaba desparejo y unos cuadros se veían dos veces y otros se saltaban.
            @Override public void run() {
                long t0 = System.currentTimeMillis(); pintar(); long ya = System.currentTimeMillis();
                dibujoMs += ((ya - t0) - dibujoMs) * 0.1f;
                if (sup != null) h.postDelayed(this, Math.max(1, ((ya * 24 / 1000 + 1) * 1000 + 23) / 24 - ya));
            }
        };
        private float dibujoMs;                                       // lo que tarda un dibujo, promediado (va a la caja negra)

        Pantalla(CarContext c) {
            super(c);
            prefs = c.getSharedPreferences("cubi", 0);
            lienzo.assets = c.getAssets();
            try { lienzo.botones = c.getCarAppApiLevel() >= 5; } catch (Exception e) { lienzo.botones = false; }   // desde ese nivel el carro avisa los toques
            c.getCarService(AppManager.class).setSurfaceCallback(this);
        }

        @NonNull @Override public Template onGetTemplate() {
            // Con pantalla táctil la música, Destino y las listas ya tienen su botón dibujado en la pantalla: en las tiras
            // del carro (que aparecen y se van solas, encima de todo) solo queda Opciones.
            ActionStrip.Builder tira = new ActionStrip.Builder();
            if (!lienzo.botones) tira.addAction(tecla(R.drawable.carro_antes, -1)).addAction(tecla(sonaba ? R.drawable.carro_pausa : R.drawable.carro_play, 0)).addAction(tecla(R.drawable.carro_sigue, 1));
            NavigationTemplate.Builder b = new NavigationTemplate.Builder().setActionStrip(tira
                    .addAction(new Action.Builder().setTitle("Opciones").setOnClickListener(() -> getScreenManager().push(new Opciones(getCarContext()))).build()).build());
                    // la lupa: buscar destino (va en la tira del mapa, que solo admite dibujitos; también está en Opciones)
            int nivel = 1; try { nivel = getCarContext().getCarAppApiLevel(); } catch (Exception e) { }
            if (nivel >= 2 && lienzo.botones) b.setMapActionStrip(new ActionStrip.Builder().addAction(new Action.Builder(Action.PAN).setIcon(new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), R.drawable.carro_mover)).build()).build()).build());
            else if (nivel >= 2) b.setMapActionStrip(new ActionStrip.Builder().addAction(new Action.Builder().setIcon(new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), R.drawable.carro_buscar)).build())
                            .setOnClickListener(() -> getScreenManager().push(new Buscar(getCarContext()))).build())
                    // el botón de mover: en los carros que no mandan los dedos directo, activa el modo de arrastrar el mapa
                    .addAction(new Action.Builder().setIcon(new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), R.drawable.carro_listas)).build())
                            .setOnClickListener(() -> getScreenManager().push(new Listas(getCarContext()))).build())   // tus listas de Spotify
                    .addAction(new Action.Builder(Action.PAN).setIcon(new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), R.drawable.carro_mover)).build()).build()).build());
            return b.build();
        }

        private Action tecla(int icono, int cual) {
            return new Action.Builder().setIcon(new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), icono)).build())
                    .setOnClickListener(() -> { if (CubiService.yo != null) CubiService.yo.musicaTecla(cual); }).build();
        }

        private long carroMedido;
        private CubiGoogle goo;                                       // el mapa de Google, si el usuario puso su llave; null = el mapa propio
        private double gLat = Double.NaN, gLon;                       // el destino que ya se le pasó a Google
        @Override public void onSurfaceAvailable(@NonNull SurfaceContainer s) {
            CubiCarroDatos.registrar(getCarContext(), "PANTALLA_CARRO superficie lista " + s.getWidth() + "x" + s.getHeight());
            sup = s.getSurface(); ancho = s.getWidth(); alto = s.getHeight();
            if (goo != null) { goo.cerrar(); goo = null; }
            lienzo.google = false; gLat = Double.NaN;
            if (CubiGoogle.lista(getCarContext())) {
                CubiGoogle.preparar(getCarContext());
                CubiGoogle g = new CubiGoogle();
                if (g.abrir(getCarContext(), s, this::dibujarEn, Math.min(alto, ancho * 0.5f) / 100f)) { goo = g; lienzo.google = true; }
            }
            h.removeCallbacks(cuadro); h.post(cuadro);
        }
        @Override public void onVisibleAreaChanged(@NonNull Rect r) { zona.set(r); }
        // un toque en el dibujo (los carros con Android Auto reciente lo avisan): si cayó en un botón de música, lo manda
        @Override public void onClick(float x, float y) {
            if (lienzo.tocaMuneco(x, y)) { if (CubiService.yo != null) CubiService.yo.charla(); return; }   // el muñequito: te escucha
            int gt = lienzo.tocaGata(x, y, System.currentTimeMillis());   // la carita de arriba a la izquierda y su menú
            if (gt >= 0) prefs.edit().putInt("mascota", gt).putBoolean("charlotte", gt == 1).apply();
            if (gt != -1) return;
            float parte = lienzo.tocaProgreso(x, y);              // la barrita de avance de la canción
            if (parte >= 0) { if (CubiService.yo != null) CubiService.yo.musicaIr(parte); return; }
            if (lienzo.tocaListas(x, y)) { getScreenManager().push(new Listas(getCarContext())); return; }   // la pastilla de la canción: tus listas de Spotify
            if (lienzo.tocaVoz(x, y)) { CubiGoogle.vozSiguiente(getCarContext()); return; }   // el parlante: voz completa, solo alertas o callada
            if (lienzo.tocaCentrar(x, y)) { if (goo != null) goo.centrar(); return; }                    // el botón de centrar: el mapa vuelve al carro
            int cam = lienzo.tocaCamino(x, y); if (cam >= 0) { CubiGoogle.elegir(cam); return; }   // uno de los caminos de "¿Por dónde vamos?"
            if (lienzo.tocaCancelar(x, y)) {                      // la X pregunta primero: dos veces se quitó la ruta con un toque sin querer
                long ya = System.currentTimeMillis();
                if (ya - lienzo.quitarPide > 4000) { lienzo.quitarPide = ya; return; }
                lienzo.quitarPide = 0;
                CubiCarroDatos.registrar(getCarContext(), "DESTINO_QUITADO la X de la pantalla del carro (confirmada)"); if (CubiService.yo != null) CubiService.yo.destino(""); return;
            }   // la X: quita el destino y su ruta
            if (lienzo.tocaDestino(x, y)) { getScreenManager().push(new Buscar(getCarContext())); return; }   // el botón Destino del mapa
            String[] rec = lienzo.tocaReciente(x, y);                // un reciente de la tarjeta: se va de una
            if (rec != null && "buscar".equals(rec[3])) { getScreenManager().push(new Buscar(getCarContext(), rec[1], false)); return; }   // "Cargadores cerca": la lista para escoger
            if (rec != null) { irA(getCarContext(), rec[0] + (rec[1].isEmpty() ? "" : ", " + rec[1]), rec[2]); return; }
            int k = lienzo.boton(x, y);
            if (k != 2 && CubiService.yo != null) CubiService.yo.musicaTecla(k);
        }
        @Override public void onStableAreaChanged(@NonNull Rect r) { firme.set(r); }
        // arrastrar mueve el mapa y pellizcar lo acerca o aleja; a los 10 s sin tocar vuelve solo al carro
        @Override public void onScroll(float dx, float dy) { if (goo != null) goo.mover(dx, dy); else lienzo.mover(-dx, -dy); }
        @Override public void onScale(float fx, float fy, float factor) { if (goo != null) goo.acercar(factor, fx, fy); else lienzo.acercar(factor); }
        @Override public void onSurfaceDestroyed(@NonNull SurfaceContainer s) {
            CubiCarroDatos.registrar(getCarContext(), "PANTALLA_CARRO se cerró la superficie (el carro dejó de mostrar Mascota Auto)");
            sup = null; h.removeCallbacks(cuadro);
            if (goo != null) { goo.cerrar(); goo = null; lienzo.google = false; }
        }

        private void pintar() {
            boolean suena = CubiService.yo != null && CubiService.yo.musicaPlay;
            if (suena != sonaba) { sonaba = suena; invalidate(); }   // el botón cambia entre pausa y seguir
            Surface s = sup;
            if (s == null || !s.isValid()) return;
            CubiService sv = CubiService.yo;                       // le avisa al servicio que la pantalla del carro está a la vista (para el mapa)
            if (sv == null) servicio(getCarContext());
            if (sv != null) { if (sv.carroMapa()) sv.carroViendo = System.currentTimeMillis(); else sv.carroEntra(); sv.navRefrescar(); }
            if (goo != null) {                                     // con Google: el dibujo lo pide su capa; aquí solo se acomoda el mapa y se le pasa el destino
                lienzo.googleVoz = CubiGoogle.voz(getCarContext());
                long yaC = System.currentTimeMillis();
                if (yaC - carroMedido > 250) {                     // dónde quedó el carrito de verdad, para que la letra no lo tape
                    carroMedido = yaC;
                    if (!goo.dondeCarro(lienzo.carroP)) lienzo.carroP.set(Float.NaN, Float.NaN);
                    else if (alto > 0 && lienzo.karY > 0) CubiCarroDatos.cada(getCarContext(), "CARRITO", 30000, () -> "x=" + Math.round(lienzo.carroP.x * 20 / ancho) * 5 + "% y=" + Math.round(lienzo.carroP.y * 20 / alto) * 5 + "% | la letra empieza en y=" + Math.round(lienzo.karY * 20 / alto) * 5 + "%" + (lienzo.karAdentro ? " y va dentro del reproductor" : ""));
                }
                goo.cuadro(lienzo.googleR, lienzo.googleM, sv == null ? Double.NaN : sv.posLat, sv == null ? 0 : sv.posLon);
                double[] d = sv == null ? null : sv.destinoPunto();
                if (d != null && (d[0] != gLat || d[1] != gLon)) { gLat = d[0]; gLon = d[1]; CubiGoogle.ir(gLat, gLon); }
                else if (d == null && !Double.isNaN(gLat)) { gLat = Double.NaN; CubiGoogle.parar(); }
                return;
            }
            Canvas c;
            try { c = s.lockHardwareCanvas(); } catch (Exception e) { return; }
            try { dibujarEn(c); } finally {
                try { s.unlockCanvasAndPost(c); } catch (Throwable t) { }
            }
        }
        private void dibujarEn(Canvas c) {
            try {
                CubiService sv0 = CubiService.yo;
                CubiCarroDatos.cada(getCarContext(), "PANTALLA_CARRO", 30000, () -> "dibujando " + Math.round(dibujoMs) + " ms | google=" + (goo != null) + " | suena=" + (sv0 != null && sv0.musicaPlay)
                        + " | " + (sv0 == null ? "" : sv0.cancionTitulo) + " " + (sv0 == null ? "" : String.valueOf(sv0.musicaPos / 1000)) + " s");
                Rect a = zona.isEmpty() ? new Rect(0, 0, ancho, alto) : zona;
                lienzo.pila = prefs.getInt("carroPila", 0);
                lienzo.zEsc = new float[]{0.7f, 0.56f, 0.43f}[prefs.getInt("carroZeldaTam", 0) % 3];   // la mascota, al 70% de lo que era
                lienzo.gata = Lienzo.GATAS[mascota(prefs)];
                lienzo.munecoForma = prefs.getInt("muneco", 2);   // cuál de las dos gatas (mismos clips, otra carpeta)
                lienzo.dibujar(c, a, firme, CubiService.yo, prefs.getInt("carroVista", prefs.getBoolean("carroSola", false) ? 1 : 0), prefs.getInt("ojos", 0xffffff), true, prefs.getInt("carroFondo", -1));   // siempre una gata (Gigi ya no va en esta pantalla)
                final String f = lienzo.falla;   // lo que falló al leer los clips (sale en letra chiquita y aquí queda guardado)
                if (f != null) CubiCarroDatos.cada(getCarContext(), "CLIP_FALLA", 60000, () -> f + " | assets=" + (lienzo.assets != null) + " gata=" + lienzo.gata);
            } catch (Throwable t) {
                // un error al dibujar no puede tumbar la app: se apagan los clips (queda la Zelda dibujada) y el error
                // sale en letra pequeña en la pantalla del carro, para poder verlo
                boolean conClips = lienzo.assets != null;
                lienzo.assets = null; lienzo.falla = String.valueOf(t);
                // a la caja negra con dónde fue, y los clips vuelven a intentar a los 15 s (antes quedaban apagados hasta reconectar)
                StackTraceElement[] st = t.getStackTrace(); StringBuilder donde = new StringBuilder();
                for (int i = 0; i < Math.min(4, st.length); i++) donde.append(" ← ").append(st[i].getMethodName()).append(':').append(st[i].getLineNumber());
                CubiCarroDatos.cada(getCarContext(), "DIBUJO_FALLA", 60000, () -> t + donde.toString());
                if (conClips) h.postDelayed(() -> { lienzo.assets = getCarContext().getAssets(); lienzo.falla = null; }, 15000);
            }
        }
    }

    // El muñequito del asistente y cuánto se puede gastar en Claude al mes (al llegar al tope solo hace lo que sabe sin Claude)
    static class Asistente extends Screen {
        static final String[] MUNECOS = {"Cuadradito naranja", "Bolita menta", "Ninguno"};
        Asistente(CarContext c) { super(c); }
        @NonNull @Override public Template onGetTemplate() {
            SharedPreferences p = getCarContext().getSharedPreferences("cubi", 0);
            float tope = CubiService.topeClaude(getCarContext());
            ItemList lista = new ItemList.Builder()
                    .addItem(fila("Muñequito (tócalo para hablarle)", MUNECOS[p.getInt("muneco", 2) % 3], () -> p.edit().putInt("muneco", (p.getInt("muneco", 2) + 1) % 3).apply()))
                    .addItem(fila("Tope de Claude al mes", String.format(Locale.US, "US$%.0f · este mes van US$%.2f", tope, CubiService.gastoMes(getCarContext())),
                            () -> p.edit().putFloat("topeClaude", tope < 2 ? 2 : tope < 5 ? 5 : tope < 10 ? 10 : tope < 20 ? 20 : 2).apply()))
                    .build();
            return new ListTemplate.Builder().setTitle("Asistente").setHeaderAction(Action.BACK).setSingleList(lista).build();
        }
        private Row fila(String titulo, String valor, Runnable alTocar) {
            return new Row.Builder().setTitle(titulo).addText(valor).setOnClickListener(() -> { alTocar.run(); invalidate(); }).build();
        }
    }

    // Las opciones: tres renglones; cada toque pasa a la siguiente opción de ese renglón. El personaje es solo de esta pantalla: el robot sigue con el suyo.
    static class Opciones extends Screen {
        static final String[] FONDOS = {"Automático (según el clima)", "Cielo", "Chicle", "Menta", "Lila", "Noche"};
        static final String[] TAMANOS = {"Grande", "Mediana", "Pequeña (mapa más amplio)"};
        static final String[] VISTAS = {"Personaje, y mapa cuando hay ruta", "Solo el personaje", "Solo el mapa"};
        Opciones(CarContext c) { super(c); }

        @NonNull @Override public Template onGetTemplate() {
            SharedPreferences p = getCarContext().getSharedPreferences("cubi", 0);
            int masc = mascota(p);
            int fondo = p.getInt("carroFondo", -1), vista = p.getInt("carroVista", p.getBoolean("carroSola", false) ? 1 : 0);
            ItemList.Builder lb = new ItemList.Builder();
            if (CubiGoogle.puede(getCarContext())) {                    // con llave de Google: cuál de los dos mapas sale
                boolean g = CubiGoogle.elegido(getCarContext());
                lb.addItem(fila("Mapa", g ? "Google (cambia al volver a conectar el carro)" : "El propio (cambia al volver a conectar el carro)", () -> p.edit().putBoolean("mapaGoogle", !g).apply()));
            }
            ItemList lista = lb
                    .addItem(new Row.Builder().setTitle("Buscar destino").addText("Traza la ruta y la abre en Google Maps").setOnClickListener(() -> getScreenManager().push(new Buscar(getCarContext()))).build())
                    .addItem(fila("Mascota en esta pantalla", Lienzo.NOMBRES[masc], () -> p.edit().putInt("mascota", (masc + 1) % 3).putBoolean("charlotte", (masc + 1) % 3 == 1).apply()))
                    .addItem(fila("Fondo de la mascota", FONDOS[fondo + 1], () -> p.edit().putInt("carroFondo", fondo >= 4 ? -1 : fondo + 1).apply()))
                    .addItem(fila("Tamaño de la mascota junto al mapa", TAMANOS[p.getInt("carroZeldaTam", 0) % 3], () -> p.edit().putInt("carroZeldaTam", (p.getInt("carroZeldaTam", 0) + 1) % 3).apply()))
                    .addItem(fila("Vista", VISTAS[vista], () -> p.edit().putInt("carroVista", (vista + 1) % 3).apply()))
                    .addItem(new Row.Builder().setTitle("Asistente").addText("El muñequito y el tope de gasto de Claude").setOnClickListener(() -> getScreenManager().push(new Asistente(getCarContext()))).build())
                    .build();
            return new ListTemplate.Builder().setTitle("Opciones de Mascota Auto").setHeaderAction(Action.BACK).setSingleList(lista).build();
        }

        private Row fila(String titulo, String valor, Runnable alTocar) {
            return new Row.Builder().setTitle(titulo).addText(valor).setOnClickListener(() -> { alTocar.run(); invalidate(); }).build();
        }
    }

    // El dibujo. Las medidas van en "u" (una centésima del alto útil) para que sirva en cualquier pantalla.
    static class Lienzo {
        static final int AZUL = 0xff46a5ff, TINTA = 0xffe6ecfb, GRIS = 0xff93a3c7, PANEL = 0xff0c1322, VELO = 0x55000000;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final Path flecha = new Path(), recorte = new Path();
        private final Path[] calles = {new Path(), new Path(), new Path()};   // 0 calles, 1 avenidas, 2 la ruta
        private List<String> callesDe;

        // vista: 0 personaje con mapa, 1 solo el personaje, 2 solo el mapa. zelda: el personaje es la gata (si no, los ojos de Cubi)
        void dibujar(Canvas c, Rect a, Rect firme, CubiService s, int vista, int ojos, boolean zelda, int fondo) {
            long ahora = System.currentTimeMillis();
            googleR.setEmpty();
            c.drawColor(0xff000000);
            giroAbajo = -1; barraArriba = -1;
            dibujarTodo(c, a, firme, s, vista, ojos, zelda, fondo, ahora);
            final CubiEnergia en = CubiCarroDatos.cuentas;
            float kv = CubiCarroDatos.kmhCarro(); if (kv < 0 && s != null) kv = s.kmh;
            if ((en.cargando || CubiCarroDatos.cargaInferida) && !Double.isNaN(en.energia) && kv < 1) carga(c, a, ahora, (int) Math.max(0, Math.min(100, Math.round(en.bateria))));
            // la carita de perfil: siempre; si salió la tarjeta del giro (arriba a la izquierda), justo debajo de ella
            gataR.setEmpty(); menuR.setEmpty();
            if (zelda && vista != 2) botonGata(c, a, ahora);
            munecoR.setEmpty();
            if (munecoForma < 2) muneco(c, firme.isEmpty() ? a : firme, s, ahora);
            if (falla != null) texto(c, falla, a.left + 12, a.bottom - 10, 14, GRIS, false, Paint.Align.LEFT, a.width() - 24);
        }
        private void dibujarTodo(Canvas c, Rect a, Rect firme, CubiService s, int vista, int ojos, boolean zelda, int fondo, long ahora) {
            boolean musica = s != null && !s.cancionTitulo.isEmpty(), suena = musica && s.musicaPlay;
            String cancion = !musica ? "" : s.cancionTitulo + (s.cancionArtista.isEmpty() ? "" : " · " + s.cancionArtista);
            boolean nav = s != null && !s.navDir.isEmpty() && ahora - s.navCuando < 120000;
            boolean hayMapa = s != null && s.carroDatos != null && !Double.isNaN(s.posLat) && ahora - s.mapaCuando < 30000;   // calles y GPS al día: el mapa sale aunque no haya ruta
            boolean aLoAncho = a.width() >= a.height() * 1.5f;
            // angosta = la vista dividida de Android Auto: los botones quedan sobre la carita (se baja todo a la zona libre)
            // y al lado ya está la tarjeta de música, así que la franja de la canción sobra
            // ponytail: una pantalla vertical a pantalla completa también cae aquí y se queda sin franja; darle su propio caso si aparece
            if (!aLoAncho && !firme.isEmpty()) a = firme;
            navT += ((nav && aLoAncho ? 1 : 0) - navT) * 0.12f; if (navT < 0.01f) navT = 0;
            if (zEsc >= 1 && navT > 0) zEsc = 1 - 0.34f * navT;          // la gata grande tapaba la tarjeta del giro: mientras haya giro se achica
            boolean franja = musica && aLoAncho && !(zelda && vista == 0);   // con Zelda la canción ya va en su cajita
            fundido = false; sinCaja = false; sinHora = false; reprAncho = false; karAlto = 0; colAntes = colPie; colPie = 0; listaR.setEmpty(); giroDer = -1; progR.setEmpty();
            float u = Math.min(a.height(), a.width() * (aLoAncho ? 0.5f : 1f)) / 100f;
            int modo = suena ? 2 : nav ? 1 : (ahora / 1000) % 34 >= 28 ? 1 : 0;   // Zelda: canta con música, va despierta manejando y, si no, duerme (y cada rato se despierta)
            if (vista == 1) {
                if (zelda) { zelda(c, a.left, a.top, a.right, a.bottom, 0, ahora, modo, fondo, s, 1); return; }
                cara(c, a.centerX(), a.centerY() - (franja ? 5 * u : 0), 60 * u, ojos, suena, ahora);
                if (franja) texto(c, cancion, a.centerX(), a.bottom - 9 * u, 5.5f * u, GRIS, false, Paint.Align.CENTER, a.width() - 12 * u);
                return;
            }
            if (zelda && vista == 0 && !nav && !hayMapa && !google) { zelda(c, a.left, a.top, a.right, a.bottom, 0, ahora, modo, fondo, s, 1); return; }   // sin ruta: Zelda en grande
            // la carita a un lado (arriba si la pantalla es angosta) y el panel con lo demás
            float corte = aLoAncho ? a.left + a.width() * 0.38f : a.top + a.height() * 0.46f, m = 3 * u;
            if (vista == 2) corte = aLoAncho ? a.left : a.top;                      // solo el mapa: el panel ocupa todo
            else if (zelda) {                                                       // con ruta: el mapa en grande y, a un lado (abajo si es angosta), los datos del viaje y Zelda
                // el fondo del clip llena toda la pantalla y encima, translúcidos, van el mapa y los datos: así cambian de
                // color con el clip (azul, o violeta con rap) y todo queda fundido
                fundido = true;
                if (aLoAncho) {                                                     // Zelda a la izquierda, el mapa en lo que queda libre y la cajita abajo
                    // El mapa y el aviso del giro van por DETRÁS de Zelda (sus orejas les pasan por encima): se pintan desde
                    // adentro de zelda(), después del fondo y antes de ella. La letra va abajo, en una tarjeta bajita.
                    final float aL = a.left, aT = a.top, aR = a.right, aW = a.width(), mZ = m, uZ = u, aB = a.bottom;
                    reprAncho = musica;                                                         // la letra ya no va en su caja: va dentro del reproductor de la barra
                    karAlto = google && reprAncho && s != null && s.hayLetra() ? Math.max(a.height() * 0.2f, 30) * 1.2f * Lienzo.CAJA + u : 0;   // lo que ocupa la letra: se le pide a Google que deje el carrito más arriba
                    final float abajo = a.bottom - Math.max(a.height() * (reprAncho ? 0.2f : 0.16f), 30) - m;
                    final boolean mapZ = !google && s != null && (hayMapa || (nav && s.carroDatos != null && !Double.isNaN(s.posLat))), navZ = mapZ && nav;
                    final Canvas cZ = c; final CubiService sZ = s;
                    final boolean navG = google && nav && s != null;
                    sinHora = (navZ || navG) && zEsc < 1;                                                 // el aviso del giro ocupa el puesto de la hora
                    detras = google ? () -> { googleR.set(0, 0, cZ.getWidth(), cZ.getHeight()); float pisoG = abajo + mZ - karAlto;   // hasta dónde se ve el mapa: el borde de arriba de la letra (o de la barra)
                        // sin ruta, el carrito centrado en un hueco bajito pegado a ese borde: queda justo encima; navegando, el hueco de siempre
                        googleM.set(googleR.right - aR, navG ? aT : Math.max(aT, pisoG - 26 * uZ), googleR.right - aR, googleR.bottom - pisoG); /* igual a los dos lados: la flecha del carro va en la mitad */ cZ.drawRect(googleR, borra); if (navG) tarjetaGiro(cZ, sZ, zEsc < 1 ? aL : googleM.left, Math.max(uZ, aT - 5 * uZ), 81 * uZ, uZ, 1); }   // toda la pantalla: Zelda y la barra flotan sobre el mapa
                            : !mapZ ? null : () -> {
                        float iz = Math.max(zLibre, aL + aW * 0.3f * zEsc);
                        sinCaja = true; this.corte = abajo + mZ; mapaExt = iz - aL;
                        mapa(cZ, sZ, iz, aT, aR, abajo + mZ, uZ);
                        mapaExt = 0;
                        if (navZ) tarjetaGiro(cZ, sZ, zEsc < 1 ? aL : iz, aT, 81 * uZ, uZ, 1);   // con Zelda grande no cabe encima de ella (le taparía los metros): va al lado
                    };
                    zelda(c, a.left, a.top, a.right, a.bottom, 0, ahora, modo, fondo, s, 2); detras = null;
                    float izq = Math.max(zLibre, a.left + a.width() * 0.3f * zEsc) + m;
                    // El mapa es el fondo de todo lo que deja libre Zelda, hasta los bordes y hasta la barra. La letra va
                    // encima, en su tarjeta (se pinta después del mapa); "corte" es hasta dónde queda el mapa a la vista.
                    r.set(izq - m, a.top, a.right, abajo + m);
                    sinCaja = true; corte = abajo + m;
                } else {                                                            // angosta: el mapa arriba; abajo Zelda y los datos del viaje
                    float cy = a.top + a.height() * 0.62f, cx = a.left + a.width() * 0.42f;
                    zelda(c, a.left, cy, cx, a.bottom, 0, ahora, modo, fondo, s, 3); viaje(c, cx + m / 2, cy, a.right - m, a.bottom - m, s, u);
                    r.set(a.left + m, a.top, a.right - m, cy - m);
                }
            }
            else if (aLoAncho) cara(c, (a.left + corte) / 2, a.centerY(), 46 * u, ojos, suena, ahora);
            else cara(c, a.centerX(), (a.top + corte) / 2, Math.min(46 * u, (corte - a.top) * 0.95f), ojos, suena, ahora);
            if (zelda && vista == 0) { }                                             // el panel ya quedó puesto arriba
            else if (aLoAncho) r.set(corte, a.top + m, a.right - m, a.bottom - m); else r.set(a.left + m, corte, a.right - m, a.bottom - m);
            float x0 = r.left, y0 = r.top, x1 = r.right, y1 = r.bottom, w = x1 - x0;
            recorte.rewind(); recorte.addRoundRect(r, sinCaja ? 0 : 5 * u, sinCaja ? 0 : 5 * u, Path.Direction.CW);
            c.save(); c.clipPath(recorte);
            boolean conMapa = google || hayMapa || (nav && s.carroDatos != null && !Double.isNaN(s.posLat));
            p.setStyle(Paint.Style.FILL); p.setColor(fundido ? VELO : PANEL); if (!(fundido && conMapa)) c.drawRect(r, p);   // fundido y con mapa: el velo lo pone el mapa, desvanecido
            final float yf = sinCaja ? corte : y1;                       // el pie del mapa a la vista (encima de la letra, si la hay)
            this.corte = corte;                                          // mapa() lo lee: sin esto valía 0 y el carrito quedaba arriba, fuera de la vista
            if (google && googleR.isEmpty()) { googleM.setEmpty(); googleR.set(x0, y0, x1, yf); c.drawRect(googleR, borra); }   // (con Zelda a lo ancho ya se abrió, por detrás de ella)
            else if (conMapa && !sinCaja) mapa(c, s, x0, y0, x1, y1, u);   // sin recuadro ya se pintó, por detrás de Zelda
            if (google) nav = false;                                     // el giro y lo que falta los muestra Google dentro de su recuadro
            float pie = franja ? 22 * u : 0;
            if (nav && conMapa) {
                // el giro sobre el mapa: una tarjeta arriba a la izquierda (sin recuadro ya se pintó, por detrás de Zelda)
                if (!sinCaja) tarjetaGiro(c, s, x0, y0, w, u, yf - y0 < 62 * u ? 0.72f : 1f);
            } else if (nav) {
                // el giro sin mapa: grande y al centro
                boolean llego = s.navDir.equals("llegamos");
                String dist = llego ? "Llegaste" : metros(s.metrosGiro()), calle = llego ? "" : s.navCalle;
                float k = 1.5f, fx = x0 + 15 * u * k, fy = (y0 + y1 - pie) / 2;
                if (!llego) flecha(c, fx, fy, 9 * u * k, s.navDir, s.navForma, s.navAng, s.navNum);
                float tx = llego ? x0 + 8 * u * k : fx + 15 * u * k, tw = x1 - 4 * u - tx;
                if (dist.isEmpty()) { tp.setTypeface(Typeface.DEFAULT_BOLD); tp.setTextSize(6.5f * u * k); float an = tp.measureText(calle); texto(c, calle, tx, fy + 2.5f * u * k, Math.max(4 * u * k, 6.5f * u * k * Math.min(1, tw / Math.max(1, an))), TINTA, true, Paint.Align.LEFT, tw); }   // indicación sin metros
                else {
                    texto(c, dist, tx, fy - (calle.isEmpty() ? -4 * u * k : 1 * u * k), 12 * u * k, TINTA, true, Paint.Align.LEFT, tw);
                    if (!calle.isEmpty()) texto(c, calle, tx, fy + 8 * u * k, 5.5f * u * k, fundido ? 0xffdbe4f7 : GRIS, false, Paint.Align.LEFT, tw);
                }
            } else if (!conMapa) {
                // sin ruta ni mapa: la hora y, si hay GPS, la velocidad
                java.util.Calendar cal = java.util.Calendar.getInstance();
                float cy = (y0 + y1 - pie) / 2;
                texto(c, String.format(Locale.US, "%d:%02d", cal.get(java.util.Calendar.HOUR_OF_DAY), cal.get(java.util.Calendar.MINUTE)), x0 + w / 2, cy + 4 * u, 28 * u, TINTA, true, Paint.Align.CENTER, w);
                if (s != null && s.kmh >= 3) texto(c, Math.round(s.kmh) + " km/h", x0 + w / 2, cy + 17 * u, 7 * u, GRIS, false, Paint.Align.CENTER, w);
                if (s == null) texto(c, "Abre la app Mascota Auto en el celular", x0 + w / 2, cy + 20 * u, 5.5f * u, GRIS, false, Paint.Align.CENTER, w - 8 * u);
            }
            if (nav && !conMapa)                                         // sin mapa: por qué (sin GPS, bajando las calles, sin internet…)
                texto(c, s.gpsActivo() ? s.carroEstado : "Para ver el mapa, prende “Usar el GPS” en la app Mascota Auto", x0 + w / 2, y0 + (y1 - y0) * 0.9f, 4.5f * u, fundido ? 0xe6ffffff : GRIS, false, Paint.Align.CENTER, w - 8 * u);
            if ((nav || conMapa) && fundido && aLoAncho && !google && !(sinCaja && conMapa)) {
                String f = falta(s, nav), av = s.rutaAviso(), dn = s.destinoNombre();
                final String pre = !dn.isEmpty() && !f.isEmpty() ? "→ " + dn : conMapa ? calleAhora : "";   // con destino va su nombre; sin destino, la calle por la que va
                String d = pre;
                if (ahora - s.resumenCuando < 45000 && !s.resumen.isEmpty()) { d = s.resumen; f = ""; av = ""; }
                else if (!avisoVia.isEmpty()) { d = avisoVia; f = ""; av = ""; }
                if (!f.isEmpty()) d += (d.isEmpty() ? "" : "  ·  ") + f;
                else if (!av.isEmpty()) d = av;
                boolean haySeg = nav && s.metrosGiro() >= 0 && s.kmh >= 8 && s.metrosGiro() * 3.6 / s.kmh < 100;
                if (haySeg) d += (d.isEmpty() ? "" : "  ·  ") + "giro en " + Math.round(s.metrosGiro() * 3.6 / s.kmh) + " s";
                if (!d.isEmpty()) {
                    p.setColor(0x8005070c);
                    if (sinCaja) { gr.set(x0 + 6 * u, yf - 14 * u, x1 - 4 * u, yf - 2 * u); c.drawRoundRect(gr, 6 * u, 6 * u, p); }
                    else c.drawRect(x0, y1 - 13 * u, x1, y1, p);
                    // que nunca se corte: si no cabe, primero se va la calle (5 = el separador) y después se achica la letra
                    float cabe = w - (sinCaja ? 18 : 8) * u, tamF = 6 * u;
                    tp.setTypeface(Typeface.DEFAULT_BOLD); tp.setTextSize(tamF);
                    if (tp.measureText(d) > cabe && !pre.isEmpty() && pre.equals(calleAhora) && d.length() > pre.length() + 5) d = d.substring(pre.length() + 5);
                    float an = tp.measureText(d);
                    if (an > cabe) tamF = Math.max(4.2f * u, tamF * cabe / an);
                    texto(c, d, x0 + w / 2 + (sinCaja ? u : 0), yf - (sinCaja ? 6f : 4.5f) * u, tamF, TINTA, true, Paint.Align.CENTER, cabe);
                }
            }
            // El botón Destino, siempre a la vista arriba a la derecha del mapa (si el carro avisa los toques): abre el
            // buscador, donde se escribe o se dicta con el micrófono del teclado del carro.
            destR.setEmpty(); cancR.setEmpty(); destIzq = x1 - 31 * u; for (int i = 0; i < recR.length; i++) { recR[i].setEmpty(); recO[i] = null; camR[i].setEmpty(); }
            float pieDest = y0 + 14 * u;                                 // hasta dónde llega lo del destino: debajo van la brújula y el de centrar
            if (sinCaja && conMapa && s != null) {
                String dn = s.destinoNombre(), f = falta(s, nav), av = s.rutaAviso(), sub;
                if (ahora - s.resumenCuando < 45000 && !s.resumen.isEmpty()) sub = s.resumen;
                else if (!avisoVia.isEmpty()) sub = avisoVia;
                else {
                    sub = !f.isEmpty() ? f : !av.isEmpty() ? av : dn.isEmpty() ? calleAhora : "";   // sin destino, la calle por la que va
                    if (nav && s.metrosGiro() >= 0 && s.kmh >= 8 && s.metrosGiro() * 3.6 / s.kmh < 100) sub += (sub.isEmpty() ? "" : "  ·  ") + "giro en " + Math.round(s.metrosGiro() * 3.6 / s.kmh) + " s";
                }
                if (google) { String gf = CubiGoogle.falta(); if (!gf.isEmpty()) sub = gf; }   // con Google: lo que falta lo dice él
                boolean dos = !sub.isEmpty(), hayDest = !s.destinoTexto().isEmpty();
                java.util.List<String[]> rec = new java.util.ArrayList<>();
                if (botones && !hayDest && !nav && avisoVia.isEmpty() && (s.resumen.isEmpty() || ahora - s.resumenCuando >= 45000)) {   // en ruta, nunca
                    rec = sugeridos(s, ahora);                          // según la hora, el día y la ciudad (CubiSugeridos)
                }
                if (!rec.isEmpty()) {
                    // sin destino: "Buscar" y debajo los dos últimos destinos con lo que se tarda (tocar uno arranca el viaje)
                    tiempos(s, rec);
                    float bw = 70 * u, ph = 9 * u, rh = 11.5f * u, bh = 1.6f * u + ph + u + rec.size() * rh + 0.6f * u, bx1 = x1 - 5 * u, bx0 = bx1 - bw, by0 = Math.max(7 * u, y0 + 2 * u), rr = 5.5f * u;   // más abajo y más adentro: arriba y a la derecha se cortaba con el borde redondeado de la pantalla del carro
                    gr.set(bx0, by0, bx1, by0 + bh); destIzq = bx0; pieDest = by0 + bh;
                    p.setStyle(Paint.Style.FILL); p.setColor(0x5005070c); c.drawRoundRect(bx0, by0 + 0.8f * u, bx1, by0 + bh + 0.8f * u, rr, rr, p);
                    p.setColor(0x8c0a1430); c.drawRoundRect(gr, rr, rr, p);
                    p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Math.max(1.5f, 0.35f * u)); p.setColor(0x80ffffff); c.drawRoundRect(gr, rr, rr, p);
                    destR.set(bx0 + 1.6f * u, by0 + 1.6f * u, bx1 - 1.6f * u, by0 + 1.6f * u + ph);   // la pastilla "Buscar": abre el buscador
                    p.setStyle(Paint.Style.FILL); p.setColor(0x33ffffff); c.drawRoundRect(destR, ph / 2, ph / 2, p);
                    float lr = 1.8f * u, lx = destR.left + 5.5f * u, ly = destR.centerY() - 0.5f * u;
                    p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeWidth(0.9f * u); p.setColor(0xffffffff);
                    c.drawCircle(lx, ly, lr, p); c.drawLine(lx + lr * 0.75f, ly + lr * 0.75f, lx + lr * 1.7f, ly + lr * 1.7f, p);
                    p.setStyle(Paint.Style.FILL);
                    texto(c, "Buscar", destR.centerX(), destR.centerY() + 1.5f * u, 4.3f * u, 0xffffffff, true, Paint.Align.CENTER, bw - 16 * u);
                    for (int i = 0; i < Math.min(rec.size(), recR.length); i++) {
                        String[] o = rec.get(i); float ry = destR.bottom + u + i * rh;
                        recR[i].set(bx0, ry, bx1, ry + rh); recO[i] = o;
                        if (i > 0) { p.setColor(0x33ffffff); c.drawRect(bx0 + 6 * u, ry, bx1 - 6 * u, ry + Math.max(1, 0.25f * u), p); }
                        float kx = bx0 + 7 * u, ky = ry + rh / 2, kr = 2.8f * u;   // el dibujito: casita, maletín, estrella o el relojito de "reciente"
                        String lowN = o[0].toLowerCase(Locale.ROOT); boolean esFav = "fav".equals(o[3]);
                        p.setColor(esFav ? 0x554f8cff : 0x33ffffff); c.drawCircle(kx, ky, kr, p);
                        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(0.6f * u); p.setColor(0xffffffff); p.setStrokeJoin(Paint.Join.ROUND);
                        if (esFav && (lowN.contains("casa") || lowN.contains("hogar"))) {
                            android.graphics.Path casaP = new android.graphics.Path(); float ka = kr * 0.55f;
                            casaP.moveTo(kx - ka, ky - ka * 0.05f); casaP.lineTo(kx, ky - ka * 0.85f); casaP.lineTo(kx + ka, ky - ka * 0.05f);
                            casaP.moveTo(kx - ka * 0.7f, ky - ka * 0.25f); casaP.lineTo(kx - ka * 0.7f, ky + ka * 0.75f); casaP.lineTo(kx + ka * 0.7f, ky + ka * 0.75f); casaP.lineTo(kx + ka * 0.7f, ky - ka * 0.25f);
                            c.drawPath(casaP, p);
                        } else if (esFav && (lowN.contains("trabajo") || lowN.contains("oficina"))) {
                            float ka = kr * 0.55f; c.drawRect(kx - ka, ky - ka * 0.45f, kx + ka, ky + ka * 0.65f, p); c.drawRect(kx - ka * 0.35f, ky - ka * 0.8f, kx + ka * 0.35f, ky - ka * 0.45f, p);
                        } else if (esFav) {
                            android.graphics.Path estrella = new android.graphics.Path(); float ka = kr * 0.62f;
                            for (int kk = 0; kk < 10; kk++) { double an = -Math.PI / 2 + kk * Math.PI / 5; float rr2 = kk % 2 == 0 ? ka : ka * 0.45f; float sx2 = kx + (float) Math.cos(an) * rr2, sy2 = ky + (float) Math.sin(an) * rr2; if (kk == 0) estrella.moveTo(sx2, sy2); else estrella.lineTo(sx2, sy2); }
                            estrella.close(); c.drawPath(estrella, p);
                        } else if ("buscar".equals(o[3])) {                 // la lupa
                            c.drawCircle(kx - kr * 0.12f, ky - kr * 0.12f, kr * 0.4f, p); c.drawLine(kx + kr * 0.18f, ky + kr * 0.18f, kx + kr * 0.52f, ky + kr * 0.52f, p);
                        } else {
                            c.drawCircle(kx, ky, kr * 0.58f, p);
                            c.drawLine(kx, ky, kx, ky - kr * 0.36f, p); c.drawLine(kx, ky, kx + kr * 0.3f, ky + kr * 0.12f, p);
                        }
                        p.setStyle(Paint.Style.FILL);
                        float tx = bx0 + 12.5f * u, cabeR = bx1 - 2.5f * u - tx;
                        texto(c, o[0], tx, ry + 5.1f * u, 3.8f * u, 0xffffffff, true, Paint.Align.LEFT, cabeR);
                        double[] t = recT.get(o[2]); String mn = "", km = "";
                        if (t != null) { int mm = (int) Math.max(1, Math.round(t[0] / 60)); mn = mm < 60 ? mm + " min" : mm / 60 + " h " + mm % 60 + " min"; km = CubiGoogleApis.km(t[1]); }
                        else if (!Double.isNaN(s.posLat) && Buscar.esPunto(o[2])) { String[] pt = o[2].split(","); km = "≈ " + CubiGoogleApis.km(CubiRadares.metros(s.posLat, s.posLon, Double.parseDouble(pt[0].trim()), Double.parseDouble(pt[1].trim()))); }
                        if ("buscar".equals(o[3])) km = "toca para escoger";
                        boolean lento = t != null && t[0] > t[2] * 1.25 + 60;   // va más lento de lo normal: los minutos en amarillo, como Google
                        tp.setTypeface(Typeface.DEFAULT); tp.setTextSize(3.2f * u); float wm = mn.isEmpty() ? 0 : tp.measureText(mn);
                        if (!mn.isEmpty()) texto(c, mn, tx, ry + 9.4f * u, 3.2f * u, lento ? 0xffffd24d : 0xe6ffffff, false, Paint.Align.LEFT, cabeR);
                        if (!km.isEmpty()) texto(c, (mn.isEmpty() ? "" : " · ") + km, tx + wm, ry + 9.4f * u, 3.2f * u, 0xe6ffffff, false, Paint.Align.LEFT, cabeR - wm);
                    }
                }
                else if (botones || dos || !dn.isEmpty()) {
                    float bh = (dos ? 18 : 11) * u, bw = (dos || !dn.isEmpty() ? 73 : 42) * u, by0 = Math.max(5 * u, y0 + 2 * u), bx1 = x1 - 31 * u, bx0 = bx1 - bw, rr = Math.min(6 * u, bh / 2);   // entera adentro de la pantalla (antes subía 4 u y parecía cortada por arriba); a la derecha queda libre la esquina donde aparece por ratos "Opciones"
                    gr.set(bx0, by0, bx1, by0 + bh); destIzq = bx0;
                    p.setStyle(Paint.Style.FILL); p.setColor(0x5005070c); c.drawRoundRect(bx0, by0 + 0.8f * u, bx1, by0 + bh + 0.8f * u, rr, rr, p);
                    p.setColor(0x3cffffff); c.drawRoundRect(gr, rr, rr, p);
                    p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Math.max(1.5f, 0.35f * u)); p.setColor(0xb3ffffff); c.drawRoundRect(gr, rr, rr, p);
                    if (botones) destR.set(gr);                          // tocarla abre el buscador
                    float ix = bx0 + 7.6f * u, iy = by0 + bh / 2;
                    p.setStrokeCap(Paint.Cap.ROUND);
                    if (botones && hayDest) {                            // la X: quita el destino
                        float xr = (dos ? 4.6f : 3.8f) * u, g = xr * 0.4f;
                        cancR.set(ix - xr, iy - xr, ix + xr, iy + xr);
                        p.setStyle(Paint.Style.FILL); p.setColor(0xe6b3261e); c.drawOval(cancR, p);
                        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.1f * u); p.setColor(0xffffffff);
                        c.drawLine(ix - g, iy - g, ix + g, iy + g, p); c.drawLine(ix - g, iy + g, ix + g, iy - g, p);
                    } else {                                             // la lupa
                        float lr = 2.3f * u, lx = ix - 0.6f * u, ly = iy - 0.6f * u;
                        p.setStrokeWidth(0.9f * u); p.setColor(0xffffffff);
                        c.drawCircle(lx, ly, lr, p); c.drawLine(lx + lr * 0.75f, ly + lr * 0.75f, lx + lr * 1.7f, ly + lr * 1.7f, p);
                    }
                    p.setStyle(Paint.Style.FILL);
                    boolean pregunta = hayDest && ahora - quitarPide < 4000;
                    texto(c, pregunta ? "¿Quitar la ruta?" : dn.isEmpty() ? "Destino" : dn, bx0 + 14 * u, dos ? by0 + 7.6f * u : iy + 2 * u, (dos ? 4.5f : 5.5f) * u, pregunta ? 0xffffd24d : 0xffffffff, true, Paint.Align.LEFT, bw - 17 * u);
                    if (pregunta && dos) { texto(c, "Toca la X otra vez", bx0 + 14 * u, by0 + 14.2f * u, 3.7f * u, 0xffffd24d, false, Paint.Align.LEFT, bw - 17 * u); dos = false; }
                    if (dos) texto(c, sub, bx0 + 14 * u, by0 + 14.2f * u, 3.7f * u, 0xe0ffffff, false, Paint.Align.LEFT, bw - 17 * u);
                    if (google && botones && hayDest && CubiGoogle.hayOpciones()) {   // ¿por dónde vamos?: los caminos con su tiempo y sus peajes; el azul es por el que va
                        java.util.List<CubiGoogleApis.Opcion> ops = CubiGoogle.opciones; int nOp = Math.min(camR.length, ops.size());
                        float oy = by0 + bh + 1.5f * u, rh = 12.5f * u, ob = oy + 8 * u + nOp * rh + u, ox0 = bx1 - Math.max(bw, 78 * u), or = 5.5f * u;
                        gr.set(ox0, oy, bx1, ob); pieDest = ob; destIzq = ox0;
                        p.setStyle(Paint.Style.FILL); p.setColor(0xd90a1430); c.drawRoundRect(gr, or, or, p);
                        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Math.max(1.5f, 0.35f * u)); p.setColor(0x80ffffff); c.drawRoundRect(gr, or, or, p);
                        p.setStyle(Paint.Style.FILL);
                        texto(c, nOp > 1 ? "¿Por dónde vamos?" : "Tu ruta", ox0 + 5 * u, oy + 6 * u, 3.8f * u, 0xffffd24d, true, Paint.Align.LEFT, 60 * u);
                        for (int i = 0; i < nOp; i++) {
                            CubiGoogleApis.Opcion o = ops.get(i); float ry = oy + 8 * u + i * rh; boolean esta = i == CubiGoogle.elegida;
                            camR[i].set(ox0 + 1.5f * u, ry, bx1 - 1.5f * u, ry + rh - u);
                            p.setColor(esta ? 0x994f8cff : 0x26ffffff); c.drawRoundRect(camR[i], 3.5f * u, 3.5f * u, p);
                            texto(c, o.nombre(), ox0 + 5 * u, ry + 4.9f * u, 3.7f * u, 0xffffffff, true, Paint.Align.LEFT, bx1 - ox0 - 9 * u);
                            texto(c, o.detalle(), ox0 + 5 * u, ry + 9.4f * u, 3.3f * u, 0xe6ffffff, false, Paint.Align.LEFT, bx1 - ox0 - 9 * u);
                        }
                    }
                }
            }
            else if (conMapa && botones && !google) {
                float bh = 11 * u, bw = 36 * u, by0 = y0 + (sinCaja ? 17 : 3) * u;   // sin recuadro va más abajo: arriba aparece por ratos "Opciones"
                destR.set(x1 - 3 * u - bw, by0, x1 - 3 * u, by0 + bh);
                p.setStyle(Paint.Style.FILL); p.setColor(0xd905070c); c.drawRoundRect(destR, bh / 2, bh / 2, p);
                float lx = destR.left + 7 * u, ly = destR.centerY() - 0.6f * u, lr = 2.3f * u;
                p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeWidth(0.9f * u); p.setColor(TINTA);
                c.drawCircle(lx, ly, lr, p); c.drawLine(lx + lr * 0.75f, ly + lr * 0.75f, lx + lr * 1.7f, ly + lr * 1.7f, p);
                p.setStyle(Paint.Style.FILL);
                texto(c, "Destino", destR.left + 13 * u, destR.centerY() + 2 * u, 5.5f * u, TINTA, true, Paint.Align.LEFT, bw - 15 * u);
            }
            if (!sinCaja && !destR.isEmpty() && s != null && !s.destinoTexto().isEmpty()) {
                float bh = destR.height();
                cancR.set(destR.left - 2.5f * u - bh, destR.top, destR.left - 2.5f * u, destR.bottom);
                p.setStyle(Paint.Style.FILL); p.setColor(0xe6b3261e); c.drawOval(cancR, p);
                float g = bh * 0.2f, ex = cancR.centerX(), ey = cancR.centerY();
                p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeWidth(1.1f * u); p.setColor(0xffffffff);
                c.drawLine(ex - g, ey - g, ex + g, ey + g, p); c.drawLine(ex - g, ey + g, ex + g, ey - g, p);
                p.setStyle(Paint.Style.FILL);
            }
            // el radar que viene (OpenStreetMap): una pastilla roja arriba al centro desde 500 m; a 150 m late
            if (conMapa && s != null && !Double.isNaN(s.posLat)) {
                double[] dr = new double[1];
                CubiRadares.Radar rd = CubiRadares.adelante(s.posLat, s.posLon, s.kmh >= 8 ? s.mapaRumbo : Double.NaN, dr);
                if (rd != null && dr[0] < 500) {
                    String t = "Radar a " + Math.max(10, Math.round(dr[0] / 10) * 10) + " m" + (rd.max > 0 ? "  ·  " + rd.max + " km/h" : "");
                    tp.setTypeface(Typeface.DEFAULT_BOLD); tp.setTextSize(5.5f * u);
                    float th = 12 * u, tw = tp.measureText(t) + 22 * u, cxr = Math.min((x0 + x1) / 2, destIzq - 3 * u - tw / 2), ry0 = Math.max(u, y0 - 4 * u);
                    float late = dr[0] < 150 ? 0.5f + 0.5f * (float) Math.sin(ahora / 140.0) : 0;
                    radR.set(cxr - tw / 2, ry0, cxr + tw / 2, ry0 + th);
                    if (late > 0) { p.setStyle(Paint.Style.FILL); p.setColor(0xffd93025); p.setAlpha((int) (90 * late)); c.drawRoundRect(radR.left - 2 * u, radR.top - 2 * u, radR.right + 2 * u, radR.bottom + 2 * u, th, th, p); p.setAlpha(255); }
                    p.setStyle(Paint.Style.FILL); p.setColor(0x5005070c); c.drawRoundRect(radR.left, radR.top + 0.8f * u, radR.right, radR.bottom + 0.8f * u, th / 2, th / 2, p);
                    p.setColor(0xf0d93025); c.drawRoundRect(radR, th / 2, th / 2, p);
                    p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Math.max(1.5f, 0.35f * u)); p.setColor(0xccffffff); c.drawRoundRect(radR, th / 2, th / 2, p); p.setStyle(Paint.Style.FILL);
                    float kx = radR.left + 8 * u, ky = radR.centerY(), k = 2.4f * u;   // la camarita
                    p.setColor(0xffffffff); c.drawRoundRect(kx - k, ky - k * 0.55f, kx + k, ky + k * 0.75f, k * 0.25f, k * 0.25f, p); c.drawRect(kx - k * 0.4f, ky - k * 0.85f, kx + k * 0.3f, ky - k * 0.45f, p);
                    p.setColor(0xffd93025); c.drawCircle(kx, ky + k * 0.08f, k * 0.38f, p);
                    texto(c, t, radR.left + 13 * u, ky + 2 * u, 5.5f * u, 0xffffffff, true, Paint.Align.LEFT, tw - 15 * u);
                }
            }
            centR.setEmpty(); vozR.setEmpty();
            if ((sinCaja || google) && conMapa) {                        // la brújula (el mapa gira con el carro: la punta roja es el norte)
                float br = 6 * u, bx = x1 - 3 * u - br, by = pieDest + 3 * u + br;
                colPie = by + br + (google && botones ? br * 2 + 3 * u : 0);
                if (!google) {                                           // (el mapa de Google no gira con la brújula de Cubi)
                p.setStyle(Paint.Style.FILL); p.setColor(0xd905070c); c.drawCircle(bx, by, br, p);
                c.save(); c.rotate(Float.isNaN(rumboS) ? 0 : -rumboS, bx, by);
                gp.rewind(); gp.moveTo(bx, by - br * 0.78f); gp.lineTo(bx + br * 0.28f, by); gp.lineTo(bx - br * 0.28f, by); gp.close(); p.setColor(0xffff5a4d); c.drawPath(gp, p);
                gp.rewind(); gp.moveTo(bx, by + br * 0.78f); gp.lineTo(bx + br * 0.28f, by); gp.lineTo(bx - br * 0.28f, by); gp.close(); p.setColor(0xffffffff); c.drawPath(gp, p);
                c.restore();
                }
                if (botones && (google || panX != 0 || panY != 0 || zoom != 1)) {  // el mapa está corrido o acercado: botón para volver al carro
                    float my = by, ar = br * 0.45f, cxb = google ? bx : bx - br * 2 - 3 * u;   // a la izquierda de la brújula (debajo taparía la franja del destino)
                    centR.set(cxb - br, my - br, cxb + br, my + br);
                    p.setStyle(Paint.Style.FILL); p.setColor(0xf22f7bff); c.drawCircle(cxb, my, br, p);
                    p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeWidth(0.9f * u); p.setColor(0xffffffff);
                    c.drawCircle(cxb, my, ar, p);
                    c.drawLine(cxb, my - br * 0.78f, cxb, my - ar, p); c.drawLine(cxb, my + ar, cxb, my + br * 0.78f, p);
                    c.drawLine(cxb - br * 0.78f, my, cxb - ar, my, p); c.drawLine(cxb + ar, my, cxb + br * 0.78f, my, p);
                    p.setStyle(Paint.Style.FILL); c.drawCircle(cxb, my, br * 0.14f, p);
                }
                if (google && botones) {                                 // el parlante, debajo del de centrar: cada toque pasa a voz completa, solo alertas o callada
                    float vy = by + br * 2 + 3 * u, vx = bx;
                    if (vy + br > yf - u) { vy = by; vx = bx - br * 2 - 3 * u; }   // abajo no cabe: al lado
                    vozR.set(vx - br, vy - br, vx + br, vy + br);
                    p.setStyle(Paint.Style.FILL); p.setColor(0xd905070c); c.drawCircle(vx, vy, br, p);
                    p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Math.max(1.5f, 0.35f * u)); p.setColor(0x80ffffff); c.drawCircle(vx, vy, br, p);
                    float px = vx - br * 0.12f;
                    gp.rewind(); gp.moveTo(px - br * 0.5f, vy - br * 0.17f); gp.lineTo(px - br * 0.27f, vy - br * 0.17f); gp.lineTo(px, vy - br * 0.42f); gp.lineTo(px, vy + br * 0.42f); gp.lineTo(px - br * 0.27f, vy + br * 0.17f); gp.lineTo(px - br * 0.5f, vy + br * 0.17f); gp.close();
                    p.setStyle(Paint.Style.FILL); p.setColor(0xffffffff); c.drawPath(gp, p);
                    p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeWidth(0.8f * u);
                    if (googleVoz == 0) { c.drawArc(px - br * 0.28f, vy - br * 0.28f, px + br * 0.28f, vy + br * 0.28f, -45, 90, false, p); c.drawArc(px - br * 0.52f, vy - br * 0.52f, px + br * 0.52f, vy + br * 0.52f, -45, 90, false, p); }
                    else if (googleVoz == 1) { p.setColor(0xffffc94d); c.drawLine(px + br * 0.36f, vy - br * 0.36f, px + br * 0.36f, vy + br * 0.08f, p); p.setStyle(Paint.Style.FILL); c.drawCircle(px + br * 0.36f, vy + br * 0.34f, 0.5f * u, p); }
                    else { p.setColor(0xffff5a4d); c.drawLine(vx - br * 0.5f, vy - br * 0.5f, vx + br * 0.5f, vy + br * 0.5f, p); }
                    p.setStyle(Paint.Style.FILL);
                }
            }
            // La pila del carro: la batería y la autonomía que entrega Android Auto (las cuentas van en CubiEnergia).
            // Sin destino: una pastilla arriba, a la izquierda de la tarjeta Destino, con la autonomía real y el consumo.
            // Con destino, o si no cabe: solo el gatito con el número, en la columna de botones de la derecha.
            final CubiEnergia en = CubiCarroDatos.cuentas;
            if ((sinCaja || google) && conMapa && pila != 3 && !Double.isNaN(en.energia)) {
                int pc = (int) Math.max(0, Math.min(100, Math.round(en.bateria)));
                float br = 6 * u, by = pieDest + 3 * u + br, prop = pila == 2 ? 160 / 96f : 100 / 96f;
                float ih = 12 * u, iw = ih * prop, pr = destIzq - 3 * u, pl = pr - iw - 45 * u, pt = y0 + 3 * u, pb = pt + 16 * u;
                boolean conDest = s != null && !s.destinoTexto().isEmpty();
                String kmW = kmWltp(en);
                if (giroDer > 0 && giroDer + 3 * u + 17 * u * prop < destIzq) {      // hay giro en pantalla: el gatito va pegado a su cuadrito, con los km debajo
                    pilaIcono(c, giroDer + 3 * u, giroCy - 10.5f * u, 17 * u, pc, en.cargando, s);
                    if (!kmW.isEmpty()) texto(c, kmW, giroDer + 3 * u + 17 * u * prop / 2, giroCy + 11 * u, 3.8f * u, 0xffffffff, true, Paint.Align.CENTER, 30 * u);
                } else if (!conDest) {
                    // sin destino la pila va junto al reloj (pilaReloj): aquí no se repite
                } else {
                    float my = by + (br * 2 + 3 * u) * (google && botones ? 2 : 1), mh = br * 2.1f, mw = mh * prop, mx = pila == 2 ? x1 - 3 * u - mw : x1 - 3 * u - br - mw / 2;
                    pilaIcono(c, mx, my - mh / 2, mh, pc, en.cargando, s);
                    colPie = my + mh / 2 + 5 * u;
                    if (!kmW.isEmpty()) texto(c, kmW, mx + mw / 2, my + mh / 2 + 4 * u, 3.4f * u, 0xffffffff, true, Paint.Align.CENTER, 26 * u);
                }
            }
            if (franja) {
                p.setColor(0xe605070c); c.drawRect(x0, y1 - pie, x1, y1, p);
                float tx = x0 + 5 * u;
                android.graphics.Bitmap car = s.cancionCaratula;
                if (car != null && !car.isRecycled()) {
                    r.set(x0 + 3 * u, y1 - pie + 3 * u, x0 + pie - 3 * u, y1 - 3 * u);
                    recorte.rewind(); recorte.addRoundRect(r, 2 * u, 2 * u, Path.Direction.CW);
                    c.save(); c.clipPath(recorte); p.setColor(0xffffffff); p.setFilterBitmap(true); c.drawBitmap(car, null, r, p); c.restore();
                    tx = x0 + pie + u;
                }
                texto(c, s.cancionTitulo, tx, y1 - pie / 2 - 0.5f * u, 6.5f * u, suena ? TINTA : GRIS, true, Paint.Align.LEFT, x1 - 4 * u - tx);
                texto(c, s.cancionArtista, tx, y1 - pie / 2 + 6.5f * u, 5 * u, GRIS, false, Paint.Align.LEFT, x1 - 4 * u - tx);
            }
            c.restore();
        }

        // La tarjeta del giro sobre el mapa: la flecha, los metros y la indicación. (x0,y0) es la esquina del mapa.
        private void tarjetaGiro(Canvas c, CubiService s, float x0, float y0, float w, float u, float k) {
            boolean llego = s.navDir.equals("llegamos");
            String dist = llego ? "Llegaste" : metros(s.metrosGiro()), calle = llego ? "" : s.navCalle;
            float fx = x0 + 15 * u * k, fy = y0 + 3 * u + 14 * u * k;
            p.setStyle(Paint.Style.FILL); p.setColor(fundido ? 0x8005070c : 0xd905070c); gr.set(x0 + 3 * u, y0 + 3 * u, x0 + Math.min(w - 3 * u, 78 * u * k), y0 + 3 * u + 28 * u * k); c.drawRoundRect(gr, 4 * u, 4 * u, p);
            giroDer = gr.right; giroCy = gr.centerY(); giroAbajo = gr.bottom; giroIzq = gr.left;   // la pila se acomoda al lado; la carita de perfil, debajo
            if (!llego) flecha(c, fx, fy, 9 * u * k, s.navDir, s.navForma, s.navAng, s.navNum);
            float tx = llego ? x0 + 8 * u * k : fx + 15 * u * k, tw = x0 + 76 * u * k - tx;
            if (dist.isEmpty()) { tp.setTypeface(Typeface.DEFAULT_BOLD); tp.setTextSize(6.5f * u * k); float an = tp.measureText(calle); texto(c, calle, tx, fy + 2.5f * u * k, Math.max(4 * u * k, 6.5f * u * k * Math.min(1, tw / Math.max(1, an))), TINTA, true, Paint.Align.LEFT, tw); }   // indicación sin metros
            else {
                texto(c, dist, tx, fy - (calle.isEmpty() ? -4 * u * k : 1 * u * k), 12 * u * k, TINTA, true, Paint.Align.LEFT, tw);
                if (!calle.isEmpty()) texto(c, calle, tx, fy + 8 * u * k, 5.5f * u * k, fundido ? 0xffdbe4f7 : GRIS, false, Paint.Align.LEFT, tw);
            }
        }
        private Runnable detras;                                      // lo que se pinta por detrás de Zelda (el mapa y el giro), si hay
        private float giroDer = -1, giroCy;                           // dónde quedó el cuadrito del giro en este cuadro (-1 = no salió)
        private boolean sinHora;                                      // el giro va donde la hora: esa vez la hora no se pinta
        private float mapaExt;                                        // cuánto se estira el mapa a la izquierda de su zona, por detrás de Zelda
        private final RectF centR = new RectF();                      // el botón de centrar el mapa
        boolean tocaCentrar(float x, float y) { if (!centR.contains(x, y)) return false; panX = panY = 0; zoom = 1; return true; }

        // ---- Zelda, la gata: el mismo dibujo del robot. Su cuadro de color con la hora atrás (si conHora) y ella asomada por delante.
        static final int[] FONDO_Z = {0xff35c3e8, 0xfff0457e, 0xff27c48f, 0xff8b6cf0, 0xff262262}, LETRA_Z = {0xffffd23f, 0xffffffff, 0xff0f3d33, 0xfffff3b0, 0xff9a95ff};
        private final Path gp = new Path();
        private final RectF gr = new RectF();
        // Los clips de Zelda en 3D: cuadros sueltos en assets/zelda/<clip>/NN.jpg (76 por clip, 24 por segundo).
        android.content.res.AssetManager assets;
        private final android.graphics.Matrix mz = new android.graphics.Matrix(), mm = new android.graphics.Matrix();
        static final String[] QUIETA = {"quieta"}, BAILES = {"cabeceo", "pata", "audifonos", "baile", "balanceo", "canta", "palmas", "hombros", "tambor"}, RAP = {"rapcabeza", "rapmano", "rapcabeza"};
        // los clips de música nuevos (Flow, dic 2026) son bucles de 150 cuadros que empiezan y terminan en la pose de reposo:
        // van hacia adelante (cantar o aplaudir al revés se ve raro), no de ida y vuelta como los de 76
        static final java.util.Set<String> ADELANTE = new java.util.HashSet<>(java.util.Arrays.asList("balanceo", "canta", "palmas", "hombros", "tambor", "llamada"));
        float zLibre;                                                 // hasta dónde llega Zelda en su clip: de ahí a la derecha queda fondo libre
        boolean fundido;                                              // el mapa y los datos van translúcidos sobre el fondo de Zelda
        String falla;                                               // el último error al dibujar, si hubo
        private android.graphics.Bitmap cuadroZ, mascZ;                // el cuadro de ahora (la gata, sin fondo) y su silueta
        private Paint bordeV, bordeH;                              // el desvanecido de los bordes del clip del bache
        private final Paint pm = new Paint(Paint.FILTER_BITMAP_FLAG);   // pinta la silueta como recorte: deja de la capa solo donde la silueta es blanca
        { pm.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)); pm.setColorFilter(new android.graphics.ColorMatrixColorFilter(new float[]{0,0,0,0,0, 0,0,0,0,0, 0,0,0,0,0, 1,0,0,0,0})); }
        private String cuadroDe = "", clipDe = "";
        String gata = "zelda";                                        // la carpeta de clips: zelda o charlotte
        private android.graphics.Bitmap cuadro(String clip0, int i) {
            String clip = gata + "/" + clip0, clave = clip + i;
            if (clave.equals(cuadroDe) && cuadroZ != null) return cuadroZ;
            // se decodifica siempre sobre el mismo bitmap: sin esto cada cuadro pedía 3,7 MB nuevos, 12 veces por segundo
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inMutable = true; o.inBitmap = clip.equals(clipDe) ? cuadroZ : null;   // otro clip puede ser de otro tamaño: bitmap nuevo
            try (java.io.InputStream in = assets.open(String.format(Locale.US, "%s/%02d.jpg", clip, i + 1))) {
                android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeStream(in, null, o);
                if (b != null) { cuadroZ = b; cuadroDe = clave; falla = null; } else falla = "no se pudo leer " + clip + " " + (i + 1);   // antes fallaba callado
                // su silueta (blanco donde está ella), para poder dejar texto por detrás
                o.inBitmap = clip.equals(clipDe) ? mascZ : null; clipDe = clip;
                try (java.io.InputStream im = assets.open(String.format(Locale.US, "%s/m%02d.jpg", clip, i + 1))) { mascZ = android.graphics.BitmapFactory.decodeStream(im, null, o); } catch (Throwable e) { mascZ = null; falla = "silueta: " + e; }
            } catch (Throwable e) {
                cuadroZ = null; cuadroDe = ""; falla = String.valueOf(e);   // el siguiente intento pide un bitmap nuevo
                return null;
            }
            return cuadroZ;
        }
        // De dónde a dónde va la gata en el cuadro de ahora, en puntos del clip desde el piso: el primer y el último renglón de su
        // silueta con un trazo seguido de 40 puntos (así no cuentan las grietas del vidrio ni las estrellitas).
        private float altoZ, bajoZ, achicaZ = 1; private int[] fila = new int[0]; private String medidoDe = "";
        private void medir() {
            if (cuadroDe.equals(medidoDe)) return;
            medidoDe = cuadroDe; int w = mascZ.getWidth(), h = mascZ.getHeight(), a = 0, z = h - 1;
            if (fila.length < w) fila = new int[w];
            boolean grietas = clipDe.endsWith("/frenon");                // las grietas son delgadas: ahí se piden tres renglones
            while (a < h - 9 && !(llena(a, w) && (!grietas || llena(a + 4, w) && llena(a + 8, w)))) a += 2;
            while (z > a && !llena(z, w)) z -= 3;
            float k = cuadroZ.getHeight() / (float) h; altoZ = (h - a) * k; bajoZ = (h - 1 - z) * k;
        }
        private boolean llena(int y, int w) {
            mascZ.getPixels(fila, 0, w, 0, y, w, 1);
            for (int x = 0, r = 0; x < w; x++) { r = (fila[x] & 255) > 128 ? r + 1 : 0; if (r >= 20) return true; }
            return false;
        }
        // Los fondos: arriba, abajo y la repisa donde apoya las patas. En el orden de las opciones: cielo, chicle, menta, lila y noche.
        static final int[][] TEMA = {{0xff8fc6d6, 0xff6fb0c6, 0xffa5d6de}, {0xfff7b6cb, 0xffee8fb0, 0xfffbd0dc}, {0xffa2dec6, 0xff74c7a8, 0xffbdead9},
                {0xff6a5ea0, 0xff4f447f, 0xff8073b6}, {0xff16244a, 0xff0a1226, 0xff22335f}};
        static final int CREMA = 0xfffff0d9, NARANJA = 0xfff28c28, CAFE = 0xff3a2212;   // los colores de Zelda, para la barra
        private android.graphics.Shader fondoSh; private int fondoT, fondoB; private float fondoY, fondoH;
        // El fondo automático: de noche (6 pm a 6 am) el oscuro de siempre; de día cielo con sol, gris si está nublado y
        // el de la lluvia si llueve. El mapa de Google toma el mismo color (CubiGoogle.tonoAuto), en oscuro.
        static final int[] NUBLADO = {0xff7d8ea6, 0xff5e6f88, 0xff95a5bb};
        static boolean deNoche() { int h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY); return h < 6 || h >= 18; }
        static int[] temaClima(String est, String cc) {
            boolean noche = deNoche(), lluvia = "lluvia".equals(cc), nub = est.contains("nub") || est.contains("nieb");
            CubiGoogle.tonoAuto = noche ? CubiGoogle.TONO : lluvia ? 0xff1a222c : nub ? 0xff1e2633 : 0xff0e2a36;
            return noche ? TEMA[4] : lluvia ? LLUVIA : nub ? NUBLADO : TEMA[0];
        }
        static final int[] CALOR = {0xff8a1a24, 0xff4a0a12, 0xffa62a34}, FRIO = {0xff1f5a86, 0xff0f3352, 0xff2c74a8}, LLUVIA = {0xff2a3644, 0xff161e28, 0xff3a4a5c};   // el fondo durante cada reacción
        private String climaDe = ""; private long climaCiclo = -9;
        // ¿el celular está en una llamada? Android lo dice con el modo del audio (sirve para llamadas normales y de WhatsApp,
        // Meet, etc.) sin pedir permisos. Se mira una vez por segundo.
        private long llamadaVista; private boolean llamada;
        private final java.util.Map<String, Boolean> hayClip = new java.util.HashMap<>();
        private boolean tieneClip(String n) {                          // el de la llamada aún no está en todas las mascotas
            String k = gata + "/" + n; Boolean v = hayClip.get(k);
            if (v == null) { try { String[] l = assets == null ? null : assets.list(k); v = l != null && l.length > 0; } catch (Throwable t) { v = false; } hayClip.put(k, v); }
            return v;
        }
        private boolean enLlamada(long ahora) {
            if (ahora - llamadaVista < 1000) return llamada;
            llamadaVista = ahora;
            try {
                android.media.AudioManager am = CubiService.yo == null ? null : (android.media.AudioManager) CubiService.yo.getSystemService(android.content.Context.AUDIO_SERVICE);
                int m = am == null ? android.media.AudioManager.MODE_NORMAL : am.getMode();
                llamada = m == android.media.AudioManager.MODE_IN_CALL || m == android.media.AudioManager.MODE_IN_COMMUNICATION || m == android.media.AudioManager.MODE_RINGTONE;
            } catch (Throwable t) { llamada = false; }
            return llamada;
        }
        // Señalar el giro (clips de herramientas/convertir_clips.py): cuántos cuadros tiene, y entre cuáles está señalando. Sube la
        // pata, se queda señalando (va y vuelve entre esos dos) mientras dure el giro y al pasarlo la baja. Señala a la derecha; en
        // espejo, a la izquierda.
        static final int[] POLO_GIRO = {108, 36, 95};                   // Polo: 108 cuadros; señala entre el 36 y el 95
        static final int[][] GIRO = {{120, 34, 96}, {100, 27, 61}, POLO_GIRO};   // Zelda, Charlotte, Polo
        static final int[] CENTRO = {471, 542, 471}; static final int CENTRO_GIRO = 520;   // x del centro de la gata en sus clips y en el de señalar
        private int giroF = -1, giroIda = 1; private boolean giroALaIzq; private long giroTic;
        // un cuadro más del giro; sigue: todavía hay que señalar a ese lado. -1 cuando terminó.
        static int pasoGiro(int f, int ida, boolean sigue, int[] t) {
            if (sigue && f <= t[2]) return f + ida;
            if (f < t[1]) return f - 1;                               // no alcanzó a señalar: baja la pata por donde iba
            f += f < t[2] ? 2 : 1;
            return f >= t[0] ? -1 : f;
        }
        private static int mezcla(int a, int b, float f) {
            int r = (int) (((a >> 16) & 255) + ((((b >> 16) & 255)) - ((a >> 16) & 255)) * f), g = (int) (((a >> 8) & 255) + (((b >> 8) & 255) - ((a >> 8) & 255)) * f), z = (int) ((a & 255) + ((b & 255) - (a & 255)) * f);
            return 0xff000000 | r << 16 | g << 8 | z;
        }
        // Zelda. Los clips traen solo a la gata (su silueta va aparte), así que el fondo lo pinta la app: automático es cielo de
        // día, noche de noche y lila con rap; o el que se escoja en Opciones. Ella va a la izquierda, en espejo.
        // estilo 0: en un cuadro redondeado; 1: pantalla entera con texto y barra; 2: entera con barra (el mapa y la letra los
        // pone quien llama, a la derecha de zLibre); 3: entera, solo ella.
        // Los bucles se encadenan: todos terminan en la misma postura (patas apoyadas), cada uno se pasa del final hacia atrás
        // y de vuelta (6 s) y al volver se cambia por otro sin que se note el corte.
        // ponytail: el bucle se escoge al azar por canción, no por la parte de la canción; y si la música arranca o para a
        // mitad de un bucle, ese cambio sí salta. Seguir el ritmo de verdad pide el tempo de la canción.
        // hasta dónde llega la gata hacia el borde de la pantalla, desde su centro, en puntos del clip (medido en sus siluetas)
        static final int BRAZO = 362;                                 // casi todos los clips
        static int brazo(String gata, String clip, boolean alReves) {
            if (clip.equals("senala")) return gata.equals("polo") ? alReves ? 470 : 280 : gata.equals("charlotte") ? alReves ? 420 : 232 : alReves ? 498 : 310;   // desde el centro de la gata
            return gata.equals("polo") ? BRAZO : clip.equals("baile") ? gata.equals("charlotte") ? 380 : 402 : gata.equals("charlotte") ? BRAZO
                    : clip.equals("pata") ? 390 : clip.equals("cabeceo") ? 386 : clip.startsWith("rap") ? 378 : BRAZO;
        }
        private void zelda(Canvas c, float x0, float y0, float x1, float y1, float radio, long ahora, int modo, int fondo, CubiService sv, int estilo) {
            boolean lleno = estilo > 0, conBarra = estilo == 1 || estilo == 2, conTexto = estilo == 1;
            java.util.Calendar cal = java.util.Calendar.getInstance();
            int h = cal.get(java.util.Calendar.HOUR_OF_DAY);
            String hora = (h % 12 == 0 ? 12 : h % 12) + ":" + String.format(Locale.US, "%02d", cal.get(java.util.Calendar.MINUTE));
            float w = x1 - x0, alto = y1 - y0, caja = conBarra ? Math.max(alto * (estilo == 2 && reprAncho ? 0.2f : 0.16f), 30) : 0, vh = alto - caja;
            boolean musicaZ = modo == 2;
            String[] lista = !musicaZ ? QUIETA : sv != null && "urbano".equals(sv.ritmoCancion) ? RAP : BAILES;
            final int n = 76, vuelta = 2 * n - 2;                     // 76 cuadros a 24 por segundo
            long cuadros = ahora * 24 / 1000;
            int j = (int) (cuadros % vuelta), semilla = (int) (cuadros / vuelta) * 7919 + (sv == null ? 0 : sv.cancionTitulo.hashCode());
            String clip = lista[(semilla & 0x7fffffff) % lista.length];
            if (sv != null && ahora - sv.resumenCuando < 20000) clip = "baile";   // llegamos: festeja
            long ciclo = cuadros / vuelta;
            int[] tinte = null; boolean alReves = false;
            // El clima: lluvia, calor o frío. Reacciona en los dos bucles siguientes a que cambie, y luego uno de cada seis.
            String est = sv == null || sv.climaGrados == Integer.MIN_VALUE ? "" : sv.climaEstado.toLowerCase(Locale.ROOT);
            String cc = est.isEmpty() && (sv == null || sv.climaGrados == Integer.MIN_VALUE) ? null : est.contains("lluv") || est.contains("llov") || est.contains("torment") ? "lluvia" : sv.climaGrados >= 28 ? "calor" : sv.climaGrados <= 18 ? "frio" : null;
            if (cc == null) climaDe = "";
            else if (!cc.equals(climaDe)) { climaDe = cc; climaCiclo = ciclo + 1; }
            if (cc != null && (ciclo == climaCiclo || ciclo == climaCiclo + 1 || ciclo % 6 == 5)) { clip = cc; tinte = cc.equals("calor") ? CALOR : cc.equals("frio") ? FRIO : LLUVIA; }
            if (enLlamada(ahora) && tieneClip("llamada")) { clip = "llamada"; tinte = null; }   // en una llamada (normal, WhatsApp, Meet...): habla por su teléfono rojo, en bucle
            // Cerca de un giro (a menos de 120 m o a unos 8 s) lo señala, pero SOLO si el carro anda (más de 5 km/h): quieto
            // (semáforo, trancón) no señala. El clip señala a un lado y para el otro se pinta sin espejo. Arranca de una
            // (no espera a que acabe el bucle) y lleva su propio reloj.
            double mg = sv == null ? -1 : sv.metrosGiro();
            boolean giro = sv != null && sv.kmh > 5 && mg > 0 && (mg <= 120 || mg / (sv.kmh / 3.6) <= 8) && ahora - sv.navCuando < 60000 && (sv.navDir.equals("maps_izq") || sv.navDir.equals("maps_der"));
            boolean giroA = giro && sv.navDir.equals("maps_izq");
            if (ahora < CubiService.giroPrueba) { giro = true; giroA = CubiService.giroPruebaIzq; }   // los botones de prueba
            final int gi = Math.max(0, java.util.Arrays.asList(GATAS).indexOf(gata)); final int[] gt = GIRO[gi];
            if (giro && giroF < 0) { giroF = 0; giroIda = 1; giroALaIzq = giroA; giroTic = cuadros; }
            for (long q = Math.min(24, cuadros - giroTic); q > 0 && giroF >= 0; q--) {
                if (giroF >= gt[2]) giroIda = -1; else if (giroF <= gt[1]) giroIda = 1;
                giroF = pasoGiro(giroF, giroIda, giro && giroA == giroALaIzq, gt);
            }
            giroTic = cuadros; if (giroF >= gt[0]) giroF = -1;          // (cambió de gata a mitad)
            if (giroF >= 0) { clip = "senala"; tinte = null; alReves = giroALaIzq; }
            int idx = n - 1 - (j < n ? j : vuelta - j);
            // el baile de Charlotte se corta en la pata antes del cuadro 50: va y vuelve solo entre el 50 y el 75 (tres veces por vuelta)
            if (clip.equals("baile") && gata.equals("charlotte")) idx = n - 1 - (j % 50 < 25 ? j % 50 : 50 - j % 50);
            if (ADELANTE.contains(clip) || gi == 2) idx = j;               // Polo: todos sus clips son bucles de 150 hacia adelante                       // 0..149: el bucle entero hacia adelante
            if (giroF >= 0) idx = giroF;
            long enBache = ahora - CubiService.bacheDesde;              // un bache (o el botón de prueba): sale volando y vuelve
            boolean salta = enBache >= 0 && enBache < BACHE_N * 1000L / 24;
            if (salta) { clip = CubiService.bacheClip; idx = (int) (enBache * 24 / 1000); tinte = null; alReves = false; }
            android.graphics.Bitmap b = assets == null ? null : cuadro(clip, idx);
            int[] base = fondo >= 0 && fondo < TEMA.length ? TEMA[fondo] : temaClima(est, cc);   // automático: según el clima y la hora
            // el color del fondo: el del tema o, durante una reacción al clima, teñido (entra y sale suave con el bucle)
            float ft = tinte == null ? 0 : Math.max(0, Math.min(1, Math.min(j, vuelta - j) / 14f));
            int c0 = tinte == null ? base[0] : mezcla(base[0], tinte[0], ft), c1 = tinte == null ? base[1] : mezcla(base[1], tinte[1], ft), c2 = tinte == null ? base[2] : mezcla(base[2], tinte[2], ft);
            // Con música el fondo se tiñe con el color de la carátula (cambia suave de una canción a otra) y late despacio.
            // ponytail: late a un pulso fijo (unos 100 por minuto), no al de la canción; usar el pulso real cuando el robot lo mande.
            android.graphics.Bitmap car0 = sv == null || !musicaZ ? null : sv.cancionCaratula;
            if (car0 != null && !car0.isRecycled() && tinte == null) {
                if (car0 != colDe) {
                    colDe = car0;
                    try {
                        android.graphics.Bitmap uno = android.graphics.Bitmap.createScaledBitmap(car0.getConfig() == android.graphics.Bitmap.Config.HARDWARE ? car0.copy(android.graphics.Bitmap.Config.ARGB_8888, false) : car0, 1, 1, true);
                        float[] hsv = new float[3]; android.graphics.Color.colorToHSV(uno.getPixel(0, 0), hsv);
                        hsv[1] = Math.min(1, hsv[1] * 1.5f + 0.15f); hsv[2] = 0.5f;          // más vivo y a media luz: que se lean las letras
                        colCar = android.graphics.Color.HSVToColor(hsv);
                    } catch (Throwable t) { colCar = 0; }
                }
                if (colCar != 0) {
                    float tr = (colCar >> 16) & 255, tg = (colCar >> 8) & 255, tb = colCar & 255;
                    if (colR < 0) { colR = tr; colG = tg; colB = tb; } else { colR += (tr - colR) * 0.04f; colG += (tg - colG) * 0.04f; colB += (tb - colB) * 0.04f; }
                    float late = (float) Math.pow(Math.max(0, Math.sin(ahora / 600.0 * Math.PI)), 6) * 0.12f;   // un golpecito de luz
                    int ccar = 0xff000000 | (int) colR << 16 | (int) colG << 8 | (int) colB;
                    c0 = mezcla(mezcla(c0, ccar, 0.62f), 0xffffffff, late); c1 = mezcla(c1, ccar, 0.28f); c2 = mezcla(mezcla(c2, ccar, 0.5f), 0xffffffff, late * 0.6f);
                }
            } else if (car0 == null) colR = -1;
            if (google && estilo == 2) { c0 = c1 = CubiGoogle.tono; c2 = mezcla(CubiGoogle.tono, 0xffffffff, 0.07f); }   // con el mapa de Google: fondo liso del mismo tono que su mapa, para que se funda
            c.save(); gp.rewind(); gr.set(x0, y0, x1, y1); gp.addRoundRect(gr, radio, radio, Path.Direction.CW); if (!lleno) c.clipPath(gp);
            // el fondo y la repisa. El clip es de 1280x720; aquí se ajusta al alto: "sc" pasa de sus puntos a la pantalla.
            float sc = vh / 720f, repisa = y0 + 688 * sc;
            float ze = estilo == 2 ? zEsc : 1, scz = sc * ze, libre = x0 + 1280 * scz * 0.62f;   // ze: más chica junto al mapa. libre: donde termina ella y empieza el fondo vacío
            zLibre = libre;
            if (fondoSh == null || fondoT != c0 || fondoB != c1 || fondoY != y0 || fondoH != vh) {
                fondoT = c0; fondoB = c1; fondoY = y0; fondoH = vh;
                fondoSh = new android.graphics.LinearGradient(0, y0, 0, y0 + vh, c0, c1, android.graphics.Shader.TileMode.CLAMP);
            }
            p.setStyle(Paint.Style.FILL); p.setColor(0xffffffff); p.setShader(fondoSh);
            if (lleno) c.drawPaint(p); else c.drawRect(x0, y0, x1, y1, p);
            p.setShader(null); p.setColor(c2);
            if (lleno) c.drawRect(-1e5f, repisa, 1e5f, 1e5f, p); else c.drawRect(x0, repisa, x1, y1, p);
            // el clima al fondo, por detrás de ella: suave siempre que llueva o haga sol, y más fuerte durante su reacción
            if (lleno) {
                float fx0 = 0, fx1 = Math.max(x1, c.getWidth()), fy0 = 0;
                boolean llueve = "lluvia".equals(cc), sol = "calor".equals(cc) || est.contains("sol") || est.contains("despej");
                if (sol && deNoche()) sol = false;                    // de noche no hay sol
                if (sol) {                                             // el sol donde va en el cielo: sale a la izquierda a las 6 am, arriba a mediodía, se pone a la derecha a las 6 pm
                    java.util.Calendar hoy = java.util.Calendar.getInstance();
                    float dia = Math.max(0, Math.min(1, (hoy.get(java.util.Calendar.HOUR_OF_DAY) * 60 + hoy.get(java.util.Calendar.MINUTE) - 360) / 720f));
                    float sx = fx0 + (fx1 - fx0) * (0.08f + 0.84f * dia), sy = fy0 + vh * (0.1f + 0.4f * (1 - (float) Math.sin(Math.PI * dia))), sr = vh * 0.2f; int a = (int) (70 + 130 * ft);
                    p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeWidth(vh * 0.022f); p.setColor(0xffffc94d); p.setAlpha(a);
                    double g0 = (ahora % 40000) / 40000.0 * Math.PI * 2;
                    for (int i = 0; i < 12; i++) { double g = g0 + i * Math.PI / 6; c.drawLine(sx + (float) Math.cos(g) * sr * 1.25f, sy + (float) Math.sin(g) * sr * 1.25f, sx + (float) Math.cos(g) * sr * 1.6f, sy + (float) Math.sin(g) * sr * 1.6f, p); }
                    p.setStyle(Paint.Style.FILL); p.setColor(0xffffc94d); p.setAlpha(a); c.drawCircle(sx, sy, sr, p); p.setAlpha(255);
                }
                if (llueve) {                                          // rayitas que caen inclinadas, cada una a su paso
                    p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeWidth(Math.max(2, vh * 0.006f)); p.setColor(0xffbfe0ff); p.setAlpha((int) (70 + 120 * ft));
                    float largo = vh * 0.07f, ancho = fx1 - fx0 + vh * 0.3f;
                    for (int i = 0; i < 70; i++) {
                        float u1 = (i * 0.6180339f) % 1f, u2 = (i * 0.7548777f) % 1f, vel = 0.9f + u2 * 0.7f;
                        float yy = ((ahora % 100000) / 1000f * vel + u2 * 3f) % 1.25f * (repisa - fy0 + largo) + fy0 - largo, xx = fx0 + u1 * ancho - (yy - fy0) * 0.18f;
                        if (yy + largo < repisa) c.drawLine(xx, yy, xx - largo * 0.18f, yy + largo, p);
                    }
                    p.setAlpha(255); p.setStyle(Paint.Style.FILL);
                }
            }
            if (b == null || mascZ == null) {                         // sin clips: la Zelda dibujada de antes
                float t = Math.min(w, alto) * 0.26f;
                gato(c, (x0 + x1) / 2, y1 - t * 1.1f, t, ahora, modo, y1, 0xffffffff);
                c.restore(); return;
            }
            // Como los fondos de iPhone: la hora queda por DETRÁS de Zelda y la letra por delante.
            // Sin nada más en pantalla va enorme, a la derecha, medio metida detrás de ella; con letra o mapa a la derecha
            // sube detrás de las orejas, que la tapan a medias. En pantalla angosta y con música no cabe: va en la barra.
            boolean anchoZ = x1 - libre > w * 0.3f, ocupado = musicaZ || estilo == 2, horaGrande = conBarra && (anchoZ || !musicaZ);
            zDx = google && estilo == 2 && climaX1 > climaX0 ? Math.max((climaX0 + climaX1) / 2, x0 + (BRAZO + 6) * scz) - (x0 + 496 * scz) : 0;   // con el mapa de Google: centrada sobre la pastilla del clima
            if (estilo == 2 && detras != null) detras.run();           // el mapa y el giro: encima del fondo y por detrás de ella
            if (horaGrande && !(estilo == 2 && sinHora)) {
                tp.setTypeface(Typeface.DEFAULT_BOLD); tp.clearShadowLayer(); tp.setColor(0xffffffff);
                if (anchoZ && !ocupado) {
                    float tam = vh * 0.5f; tp.setTextSize(tam);
                    float th = tp.measureText(hora), cabe = (x1 - libre) * 1.1f;
                    if (th > cabe) { tam *= cabe / th; tp.setTextSize(tam); th = cabe; }
                    tp.setTextAlign(Paint.Align.LEFT); c.drawText(hora, libre - th * 0.2f, y0 + vh * 0.5f + tam * 0.36f, tp);
                    pilaReloj(c, libre - th * 0.2f, y0 + vh * 0.5f, tam, sv);
                } else {
                    tp.setTextSize(100); tp.setTextSize(Math.min(vh * 0.24f * ze, 100 * (anchoZ ? libre - x0 : w) * 0.92f / tp.measureText(hora)));
                    float hx = anchoZ ? x0 + 1280 * scz * 0.36f + zDx : (x0 + x1) / 2, hb = y0 + vh * 0.225f * (ze < 1 ? 0.9f : 1), ht = tp.getTextSize();
                    tp.setTextAlign(Paint.Align.CENTER); c.drawText(hora, hx, hb, tp);
                    pilaReloj(c, hx - tp.measureText(hora) / 2, hb - ht * 0.36f, ht, sv);
                }
            }
            // ella: su cuadro, dejando solo donde su silueta es blanca. Va en espejo; al señalar a la izquierda va sin espejo, en el
            // mismo sitio: su centro (cxg en el clip) siempre cae en el mismo punto de la pantalla (ejeZ).
            boolean senala = clip.equals("senala");
            float bw = b.getWidth(), bh = b.getHeight(), cxg = senala ? CENTRO_GIRO : CENTRO[gi], ejeZ = x0 + (920 - CENTRO[gi]) * scz + zDx;
            // con el mapa de Google no hay repisa: va exactamente encima de la pastilla del clima (su borde de arriba)
            burbujaAlta = google && estilo == 2;
            float cjZ = reprAncho ? caja * 0.8f : caja, pisoZ = google && estilo == 2 ? y1 - caja / 2 - cjZ * 0.37f - cjZ * 0.74f * ALTA + cjZ * BAJA_PATAS[gi] * ze : repisa;   // + : las patas montadas sobre la pastilla (cada gata a su altura)   // Zelda se para encima de la burbuja (la alta)
            if (conBarra) barra(c, x0, y1 - caja, x1, y1, sv, horaGrande && !(estilo == 2 && sinHora) ? "" : hora, musicaZ && !(conTexto && sv != null && sv.letraAhora.isEmpty()));   // la pastilla primero y ella encima: sus patas tapan el bordecito blanco
            // En el salto y en el frenón crece o sube más de lo que cabe hasta el borde de arriba: se achica y se baja lo justo.
            float ez = scz, yb = pisoZ;                               // escala, y dónde queda el borde de abajo de su cuadro
            if (salta && lleno) {
                medir();
                boolean vidrio = gi == 1 && clip.equals("frenon") && google && estilo == 2;
                float tarjeta = vidrio ? cjZ * BAJA_PATAS[1] / scz : 0, cabe = (pisoZ - y0) / scz - (clip.equals("frenon") ? 38 : 24) - tarjeta, f = Math.min(1, cabe / Math.max(1, altoZ - bajoZ));
                achicaZ = idx == 0 ? f : f < achicaZ ? f : Math.min(f, achicaZ + 0.015f);   // se achica de una y vuelve de a poquito
                float pie = Math.min(bajoZ * achicaZ, cabe - (altoZ - bajoZ) * achicaZ);
                if (vidrio) {                                          // contra el vidrio no le cuelgan las patas: el torso va justo al borde de la tarjeta
                    float torso = Math.max(0, Math.min(1, Math.min(idx - 20, 118 - idx) / 4f));
                    pie += (tarjeta - pie) * torso;
                }
                ez = scz * achicaZ; yb = pisoZ + (bajoZ * achicaZ - pie) * scz;
            }
            float izq = alReves ? ejeZ - cxg * ez : ejeZ - (bw - cxg) * ez;
            if (google && estilo == 2) {                              // los clips que abren más los brazos: se corre lo justo, suave, para que la mano no se salga de la pantalla
                float falta = x0 + (brazo(gata, clip, alReves) + 6) * scz - (senala ? ejeZ : izq + (bw - 424) * scz), sube = Math.max(0, Math.min(1, (senala ? Math.min(idx, gt[0] - 1 - idx) : Math.min(j, vuelta - j)) / 14f));
                if (falta > 0 && !salta) izq += falta * sube * sube * (3 - 2 * sube);
            }
            c.saveLayer(izq - 1, yb - bh * ez - 1, izq + bw * ez + 1, yb, null);
            mz.setScale(alReves ? ez : -ez, ez); mz.postTranslate(alReves ? izq : izq + bw * ez, yb - bh * ez); c.concat(mz);
            p.setFilterBitmap(true); p.setColor(0xffffffff); c.drawBitmap(b, 0, 0, p);
            android.graphics.BitmapShader sil = new android.graphics.BitmapShader(mascZ, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP);
            mm.setScale(b.getWidth() / (float) mascZ.getWidth(), b.getHeight() / (float) mascZ.getHeight()); sil.setLocalMatrix(mm);
            pm.setShader(sil); c.drawPaint(pm); pm.setShader(null);   // llena toda la capa: fuera de la silueta todo queda transparente
            if (clip.equals("bache")) {                               // sale volando por arriba y vuelve por un lado: se desvanece en el borde
                if (bordeV == null) {                                  // del cuadro en vez de cortarse en seco (un tercio arriba, un octavo a los lados)
                    bordeV = new Paint(); bordeV.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN));
                    bordeV.setShader(new android.graphics.LinearGradient(0, 0, 0, 648 * 0.33f, 0, 0xff000000, android.graphics.Shader.TileMode.CLAMP));
                    bordeH = new Paint(bordeV);
                    bordeH.setShader(new android.graphics.LinearGradient(0, 0, bw, 0, new int[]{0, 0xff000000, 0xff000000, 0}, new float[]{0, 0.12f, 0.88f, 1}, android.graphics.Shader.TileMode.CLAMP));
                }
                if (idx >= 24 && idx < 80) c.drawRect(0, 0, bw, 648, bordeV);   // arriba solo mientras vuela: quieta, a Charlotte las orejas le llegan al borde
                c.drawRect(0, 0, bw, 648, bordeH);
            }
            c.restore();
            if (conTexto && musicaZ && sv != null) {                  // la letra (o el nombre de la canción) y el artista, por delante
                if (anchoZ) letra(c, sv, libre + (x1 - libre) * 0.06f, y0 + vh * 0.2f, (x1 - libre) * 0.88f, vh * 0.62f);
                else letra(c, sv, x0 + w * 0.04f, y0, w * 0.92f, vh * 0.26f);
            }
            c.restore();
        }
        // La letra, dentro de una caja (x, y, w, h): arriba el artista, chiquito y en mayúsculas espaciadas; el renglón que se
        // está cantando (o el nombre de la canción si no hay letra), grande y grueso, en uno o dos pisos; y debajo, apagado,
        // el renglón que sigue. Todo alineado a la izquierda.
        private static final Typeface GRUESA = Typeface.create("sans-serif-black", Typeface.NORMAL), MEDIA = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        private void letra(Canvas c, CubiService sv, float x, float y, float w, float h) {
            String t = sv.letraAhora.isEmpty() ? sv.cancionTitulo : sv.letraAhora, l1 = t, l2 = "";
            tp.setTextAlign(Paint.Align.LEFT); tp.setColor(0xffffffff); tp.setShadowLayer(h * 0.04f, 0, h * 0.012f, 0x99000000);
            tp.setTypeface(MEDIA); tp.setTextSize(h * 0.1f); tp.setLetterSpacing(0.12f); tp.setAlpha(190);
            c.drawText(TextUtils.ellipsize(sv.cancionArtista.toUpperCase(Locale.ROOT), tp, w, TextUtils.TruncateAt.END).toString(), x, y + h * 0.2f, tp);
            tp.setLetterSpacing(-0.01f); tp.setAlpha(255); tp.setTypeface(GRUESA);
            float tam = h * 0.25f; tp.setTextSize(tam);
            if (tp.measureText(t) > w) {                              // largo: en dos pisos, partido en el espacio más cercano a la mitad
                int corte = -1;
                for (int i = t.indexOf(' '); i >= 0; i = t.indexOf(' ', i + 1)) if (corte < 0 || Math.abs(i - t.length() / 2) < Math.abs(corte - t.length() / 2)) corte = i;
                if (corte > 0) { l1 = t.substring(0, corte); l2 = t.substring(corte + 1); }
                tam = Math.min(tam, tam * w / Math.max(1, Math.max(tp.measureText(l1), tp.measureText(l2)))); tp.setTextSize(tam);
            }
            float by = y + h * 0.5f;
            c.drawText(l1, x, by, tp);
            if (!l2.isEmpty()) { by += tam * 1.08f; c.drawText(l2, x, by, tp); }
            by += h * 0.2f;
            if (!sv.letraSigue.isEmpty() && !sv.letraAhora.isEmpty() && by < y + h * 0.97f) {
                tp.setTypeface(MEDIA); tp.setTextSize(h * 0.13f); tp.setAlpha(120);
                c.drawText(TextUtils.ellipsize(sv.letraSigue, tp, w, TextUtils.TruncateAt.END).toString(), x, by, tp);
            }
            tp.setAlpha(255); tp.setLetterSpacing(0); tp.setTypeface(Typeface.DEFAULT_BOLD); tp.clearShadowLayer();
        }
        // Los botones de música de la barra: dónde quedaron (para saber cuál se tocó). botones: el carro avisa los toques.
        boolean botones;
        boolean google;                                               // el recuadro del mapa lo pinta Google (CubiGoogle)
        int googleVoz;                                                // la voz de Google (0 todo, 1 alertas, 2 callada)
        private final RectF vozR = new RectF();                       // el botón del parlante
        boolean tocaVoz(float x, float y) { return vozR.contains(x, y); }
        // Arriba a la izquierda, como la foto de perfil de una app: la carita redonda de la gata que sale. Tocarla abre un
        // menucito con las dos (se cierra solo a los 6 s); tocar una la escoge.
        static final String[] GATAS = {"zelda", "charlotte", "polo"}, NOMBRES = {"Zelda", "Charlotte", "Polo"};
        static final int BACHE_N = 144;                               // cuadros del clip del bache (6 s a 24 por segundo)
        static final float[] BAJA_PATAS = {0f, 0.3f, 0.25f};                  // cuánto baja cada gata sobre la pastilla del clima (en altos de la pastilla): Zelda ya trae las patas hasta abajo
        // ---- El muñequito del asistente (Claude): sentado abajo a la derecha. Respira, parpadea y cambia de cara según la charla;
        // al tocarlo te escucha. Dibujos de fieltro en assets/muneco/<forma>_<estado>.png.
        float barraArriba = -1;                                       // dónde empieza la barra de abajo (-1 si no se pintó)
        int munecoForma;                                              // 0 cuadradito, 1 bolita, 2 ninguno
        final RectF munecoR = new RectF();
        private final java.util.Map<String, android.graphics.Bitmap> munecos = new java.util.HashMap<>();
        private long redVista; private boolean conRed = true;
        private void muneco(Canvas c, Rect a, CubiService s, long ahora) {
            if (assets == null) return;
            String e = s == null ? "" : s.muneco;
            if (e.isEmpty()) {
                if (s != null && ahora - redVista > 5000) { redVista = ahora; conRed = s.hayInternet(); }
                e = !conRed ? "duerme" : ahora % 4300 < 150 ? "parpadea" : "quieto";
            }
            String clave = (munecoForma == 1 ? "bolita_" : "cuadro_") + e;
            android.graphics.Bitmap b = munecos.get(clave);
            if (b == null && !munecos.containsKey(clave)) {
                try (java.io.InputStream in = assets.open("muneco/" + clave + ".png")) { b = android.graphics.BitmapFactory.decodeStream(in); } catch (Throwable t) { b = null; }
                munecos.put(clave, b);
            }
            if (b == null) return;
            float t = ahora / 1000f, sz = Math.min(a.height() * 0.26f, a.width() * 0.17f), m = sz * 0.06f;
            float x0 = a.right - sz - m, y1 = barraArriba > a.top + sz ? Math.min(a.bottom, barraArriba) - m : a.bottom - m;   // encima de la barra, para no tapar la música
            float estira = 1 + 0.025f * (float) Math.sin(t * 2.1f);                           // respira
            float salta = e.equals("habla") ? sz * 0.06f * Math.abs((float) Math.sin(t * 9)) : 0;   // rebota mientras habla
            c.save();
            if (e.equals("piensa") || e.equals("duro")) c.rotate(3 * (float) Math.sin(t * 3), x0 + sz / 2, y1);   // se mece pensando
            munecoR.set(x0, y1 - sz * estira - salta, x0 + sz, y1 - salta);
            p.setFilterBitmap(true); p.setAlpha(255); c.drawBitmap(b, null, munecoR, p);
            c.restore();
        }
        boolean tocaMuneco(float x, float y) { float d = 20; return !munecoR.isEmpty() && x > munecoR.left - d && x < munecoR.right + d && y > munecoR.top - d && y < munecoR.bottom + d; }

        private final RectF gataR = new RectF(), menuR = new RectF(), caraR = new RectF();
        private final RectF[] opR = {new RectF(), new RectF(), new RectF()};
        private final android.graphics.Bitmap[] caras = new android.graphics.Bitmap[3];
        private final Path chulo = new Path();
        long menuGata;
        private float giroAbajo = -1, giroIzq;                        // dónde quedó la tarjeta del giro en este cuadro (-1: no salió)                                                // cuándo se abrió el menú (0: cerrado)
        private void dibCara(Canvas c, int k, float cx, float cy, float r) {
            if (caras[k] == null && assets != null) try (java.io.InputStream in = assets.open("caras/" + GATAS[k] + ".png")) { caras[k] = android.graphics.BitmapFactory.decodeStream(in); } catch (Throwable e) { }
            p.setStyle(Paint.Style.FILL);
            if (caras[k] == null) { p.setColor(k == 0 ? NARANJA : k == 2 ? 0xfff2f0ec : 0xff8a8a9a); c.drawCircle(cx, cy, r, p); return; }
            caraR.set(cx - r, cy - r, cx + r, cy + r); p.setColor(0xffffffff); p.setFilterBitmap(true); c.drawBitmap(caras[k], null, caraR, p);
        }
        private void botonGata(Canvas c, Rect a, long ahora) {
            float r = Math.max(18, a.height() * 0.04f), cx = a.left + r * 1.7f, cy = a.top + r * 1.7f;
            if (giroAbajo > 0) { cx = giroIzq + r * 1.2f; cy = giroAbajo + r * 1.6f; }
            int sel = Math.max(0, java.util.Arrays.asList(GATAS).indexOf(gata));
            gataR.set(cx - r, cy - r, cx + r, cy + r);
            p.setStyle(Paint.Style.FILL); p.setColor(0x99ffffff); c.drawCircle(cx, cy, r + Math.max(2, r * 0.1f), p);   // su aro blanco
            dibCara(c, sel, cx, cy, r);
            menuR.setEmpty(); for (RectF o : opR) o.setEmpty();
            if (ahora - menuGata > 6000) return;
            float fh = r * 2.2f, mw = r * 8.5f, mx0 = cx - r, my0 = cy + r * 1.5f, rr = r * 0.6f;
            menuR.set(mx0, my0, mx0 + mw, my0 + fh * GATAS.length + r * 0.5f);
            p.setColor(0xd80a0e1e); c.drawRoundRect(menuR, rr, rr, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Math.max(1.5f, r * 0.06f)); p.setColor(0x5affffff); c.drawRoundRect(menuR, rr, rr, p);
            tp.setTypeface(Typeface.DEFAULT_BOLD); tp.clearShadowLayer(); tp.setTextSize(r * 0.75f); tp.setTextAlign(Paint.Align.LEFT); tp.setColor(0xf0ffffff);
            for (int k = 0; k < GATAS.length; k++) {
                float y = my0 + r * 0.25f + k * fh;
                opR[k].set(mx0 + r * 0.25f, y, mx0 + mw - r * 0.25f, y + fh);
                if (k == sel) { p.setStyle(Paint.Style.FILL); p.setColor(0x28ffffff); c.drawRoundRect(opR[k], r * 0.5f, r * 0.5f, p); }
                float ccx = opR[k].left + r * 1.1f, ccy = opR[k].centerY();
                dibCara(c, k, ccx, ccy, r * 0.8f);
                c.drawText(NOMBRES[k], ccx + r * 1.3f, ccy + r * 0.27f, tp);
                if (k == sel) {                                       // el chulito verde de la escogida
                    float qx = opR[k].right - r * 0.9f, q = r * 0.3f;
                    chulo.rewind(); chulo.moveTo(qx - q, ccy); chulo.lineTo(qx - q * 0.2f, ccy + q * 0.8f); chulo.lineTo(qx + q * 1.1f, ccy - q * 0.8f);
                    p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND); p.setStrokeWidth(r * 0.16f); p.setColor(0xff78dca0); c.drawPath(chulo, p);
                }
            }
            p.setStyle(Paint.Style.FILL);
        }
        // -1: el toque no fue aquí; -2: abrió o cerró el menú; 0 o 1: la gata escogida. Con el menú abierto, un toque fuera lo cierra.
        int tocaGata(float x, float y, long ahora) {
            float d = 20;                                             // un poco más grande que lo que se ve: es un dedo en un carro
            boolean abierto = ahora - menuGata <= 6000 && !menuR.isEmpty();
            if (abierto) for (int k = 0; k < GATAS.length; k++) if (opR[k].contains(x, y)) { menuGata = 0; return k; }
            if (!gataR.isEmpty() && x > gataR.left - d && x < gataR.right + d && y > gataR.top - d && y < gataR.bottom + d) { menuGata = abierto ? 0 : ahora; return -2; }
            if (abierto) { menuGata = 0; return -2; }
            return -1;
        }
        private float climaX0, climaX1, zDx;
        private boolean burbujaAlta;                                  // con el mapa de Google la burbuja del clima es más alta (dos renglones)
        static final float ALTA = 0.9f;                               // cuánto más alta (en altos de la burbuja normal)                          // de dónde a dónde quedó la pastilla del clima, y lo que se corre Zelda para quedar centrada en ella
        final RectF googleM = new RectF();                            // lo que le tapan a ese recuadro Zelda (izquierda), la barra (abajo) y los bordes
        private final Paint borra = new Paint();                      // abre el hueco transparente por donde se ve el mapa de Google, que va debajo
        { borra.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)); }
        final RectF googleR = new RectF();                            // dónde quedó ese recuadro en este cuadro (vacío = no hay)
        private final RectF listaR = new RectF();                     // la pastilla naranja de la canción: al tocarla, las listas
        boolean tocaListas(float x, float y) { return listaR.contains(x, y); }
        private String avisoVia = "";                                 // "Peaje en 400 m", "Cámara en 300 m"
        private android.graphics.Bitmap colDe; private int colCar; private float colR = -1, colG, colB;   // el color de la carátula, para el fondo
        private final RectF radR = new RectF();                      // la pastilla del radar que viene
        long quitarPide;                                              // cuándo se tocó la X la primera vez (pide un segundo toque)
        // la tarjeta "Buscar" con los últimos destinos (como la de Google Maps): dónde quedó cada uno y lo que se tarda
        private final RectF[] recR = {new RectF(), new RectF(), new RectF()}; private final String[][] recO = new String[3][];   // hasta 2 favoritos + 1 reciente (ver rec.size() < 3)
        private final java.util.Map<String, double[]> recT = new java.util.concurrent.ConcurrentHashMap<>();   // "lat,lon" -> {seg, metros, seg sin tráfico}
        private double recLa = Double.NaN, recLo; private long recCuando; private volatile boolean recPidiendo;
        private final RectF[] camR = {new RectF(), new RectF(), new RectF()};   // los caminos de "¿Por dónde vamos?"
        int tocaCamino(float x, float y) { for (int i = 0; i < camR.length; i++) if (camR[i].contains(x, y)) return i; return -1; }
        // los destinos de la tarjeta: se vuelven a calcular cada 20 s o si cambian los favoritos o los últimos usados
        private java.util.List<String[]> sug = new java.util.ArrayList<>(); private long sugCuando; private String sugDe = "";
        private java.util.List<String[]> sugeridos(CubiService s, long ahora) {
            String de = s.getSharedPreferences("cubi", 0).getString("destinosFav", "") + "|" + s.getSharedPreferences("cubi", 0).getString("destinosUsados", "") + "|" + Double.isNaN(s.posLat);
            if (ahora - sugCuando < 20000 && de.equals(sugDe)) return sug;
            sugCuando = ahora; sugDe = de;
            java.util.List<String[]> favs = Buscar.favoritosConPunto(s);
            if (Double.isNaN(s.posLat)) return sug = favs.size() > 3 ? new java.util.ArrayList<>(favs.subList(0, 3)) : favs;   // sin saber dónde está, solo los favoritos
            return sug = CubiSugeridos.escoger(favs, Buscar.recientes(s), CubiHistorialDisco.tramos(s), !CubiHistorialDisco.cargas(s).isEmpty(), s.posLat, s.posLon, System.currentTimeMillis(), java.util.TimeZone.getDefault());
        }
        String[] tocaReciente(float x, float y) { for (int i = 0; i < recR.length; i++) if (recO[i] != null && recR[i].contains(x, y)) return recO[i]; return null; }
        // lo que se tarda a cada reciente, con Google y el tráfico de ahora: otra vez al moverse 500 m o a los 10 min
        private void tiempos(final CubiService s, final java.util.List<String[]> rec) {
            if (recPidiendo || !CubiGoogleApis.hay(s) || Double.isNaN(s.posLat)) return;
            long ahora = System.currentTimeMillis(); boolean faltan = false;
            for (String[] o : rec) if (Buscar.esPunto(o[2]) && !recT.containsKey(o[2])) faltan = true;
            if (!faltan && !Double.isNaN(recLa) && CubiRadares.metros(recLa, recLo, s.posLat, s.posLon) < 500 && ahora - recCuando < 600000) return;
            if (faltan && ahora - recCuando < 30000) return;                 // si Google no contestó, no se insiste cada cuadro
            recPidiendo = true; recLa = s.posLat; recLo = s.posLon; recCuando = ahora;
            final double la0 = s.posLat, lo0 = s.posLon;
            new Thread(() -> {
                try { for (String[] o : rec) { if (!Buscar.esPunto(o[2])) continue; String[] pt = o[2].split(","); double[] t = CubiGoogleApis.tiempo(s, la0, lo0, Double.parseDouble(pt[0].trim()), Double.parseDouble(pt[1].trim())); if (t != null) recT.put(o[2], t); } }
                catch (Throwable ignored) { }
                finally { recPidiendo = false; }
            }).start();
        }
        private final RectF cancR = new RectF();                      // dónde quedó la X de cancelar el destino
        boolean tocaCancelar(float x, float y) { return cancR.contains(x, y); }
        private float corte;                                          // hasta dónde queda el mapa a la vista
        final android.graphics.PointF carroP = new android.graphics.PointF(Float.NaN, Float.NaN);   // el carrito del mapa de Google en la pantalla (NaN: no se sabe)
        float karY; boolean karAdentro; private long karTapa;         // dónde empieza la letra, si va dentro del reproductor, y la última vez que el carrito estuvo en su puesto
        private float karAlto, colPie, colAntes;                        // el alto de la letra sobre el mapa; hasta dónde baja la columna de botones de la derecha (este cuadro y el anterior)
        private boolean sinCaja, noche;                               // sinCaja: el mapa va sin recuadro, fundido con el fondo
        private final Paint pdL = new Paint(), pdB = new Paint(); private float degrX = -1, degrB = -1;
        private final RectF destR = new RectF();                      // dónde quedó el botón Destino (vacío si no se pintó)
        boolean tocaDestino(float x, float y) { return destR.contains(x, y); }
        private float panX, panY, zoom = 1; private long panCuando;   // el mapa corrido con el dedo (en puntos del suelo) y qué tan cerca
        void mover(float dx, float dy) { panX = Math.max(-1500, Math.min(1500, panX + dx)); panY = Math.max(-1500, Math.min(1500, panY + dy)); panCuando = System.currentTimeMillis(); }
        void acercar(float f) { if (f > 0) zoom = Math.max(0.45f, Math.min(3f, zoom * f)); panCuando = System.currentTimeMillis(); }
        private float navT;                                           // 0 a 1: qué tan achicada va la gata grande por el giro
        float zEsc = 1;                                               // tamaño de Zelda junto al mapa (opción del carro)
        private final float[] botX = new float[3]; private float botY, botR;
        int boton(float x, float y) {                                 // -1 atrás, 0 pausa o seguir, 1 siguiente; 2 si no tocó ninguno
            for (int i = 0; i < 3; i++) if (botR > 0 && Math.hypot(x - botX[i], y - botY) < botR * 1.5f) return i - 1;
            return 2;
        }
        // La barra de abajo, con los colores de Zelda: a la izquierda (crema) el clima con su dibujo, y la hora si no va en
        // grande; en el centro los botones de música, chiquitos; a la derecha (naranja) la carátula y el nombre de la canción.
        private void barra(Canvas c, float x0, float y0, float x1, float y1, CubiService sv, String hora, boolean conTitulo) {
            float alto = y1 - y0, cj = reprAncho ? alto * 0.8f : alto, mg = cj * 0.13f, t = (y0 + y1) / 2 - cj * 0.37f, bm = (y0 + y1) / 2 + cj * 0.37f, ph = bm - t, base = t + ph * 0.68f, tam = ph * 0.52f, cx = (x0 + x1) / 2;
            boolean hayMusica = sv != null && !sv.cancionTitulo.isEmpty(), conBot = botones && hayMusica && !reprAncho && x1 - x0 > ph * 13;
            float r = ph * 0.36f, medio = reprAncho ? (x1 - x0) * 0.05f : conBot ? r * 4.6f : mg;      // lo que ocupan los botones a cada lado del centro (con el reproductor ancho, el clima puede llegar hasta el 45 %)
            float finIzq = x0 + mg;
            botR = 0; barraArriba = y0;
            String estado = sv == null || sv.climaGrados == Integer.MIN_VALUE ? "" : sv.climaEstado, grados = sv == null || sv.climaGrados == Integer.MIN_VALUE ? "" : sv.climaGrados + "°";
            String izq = (hora.isEmpty() ? "" : hora + (grados.isEmpty() ? "" : "   ")) + grados;
            p.setStyle(Paint.Style.FILL);
            climaX0 = climaX1 = 0;
            if (burbujaAlta) {                                        // siempre, aunque todavía no haya clima: la gata se para ahí
                // Con el mapa de Google: la burbuja más alta, en dos renglones. Arriba el clima y la ciudad; abajo, con su
                // montañita la altura y con su carreterita los km que quedan (WLTP). Zelda se para encima (pisoZ).
                int msnm = sv == null ? Integer.MIN_VALUE : sv.altura != Integer.MIN_VALUE ? sv.altura : sv.climaAltura;
                String lugar = sv == null ? "" : sv.climaLugar, alt = msnm == Integer.MIN_VALUE ? "" : String.format(Locale.GERMANY, "%,d m", msnm), km = kmWltp(CubiCarroDatos.cuentas);
                float t2 = t - ph * ALTA, fila1 = t2 + ph * 0.72f, fila2 = base;
                tp.setTypeface(Typeface.DEFAULT_BOLD); tp.setTextSize(tam); float wi = tp.measureText(izq);
                tp.setTypeface(Typeface.DEFAULT); tp.setTextSize(tam * 0.8f); float wl = lugar.isEmpty() ? 0 : ph * 0.4f + tp.measureText(lugar);
                tp.setTypeface(Typeface.DEFAULT_BOLD); tp.setTextSize(tam * 0.78f);
                float wa = alt.isEmpty() ? 0 : ph * 0.62f + tp.measureText(alt), wk = km.isEmpty() ? 0 : ph * 0.75f + tp.measureText(km);
                float dib = grados.isEmpty() ? 0 : ph * 0.95f, x = x0 + mg * 2;
                float w1 = ph * 0.45f + dib + wi + wl + ph * 0.45f, w2 = ph * 0.45f + wa + (wa > 0 && wk > 0 ? ph * 0.7f : 0) + wk + ph * 0.45f;
                float fin = Math.min(x + Math.max(ph * 3.5f, Math.max(w1, w2)), cx - medio);
                vidrio(c, -2 * ph, t2, fin, bm); finIzq = fin; climaX0 = x0; climaX1 = fin;   // sale desde el borde de verdad de la pantalla: x0 es el del área segura del carro, más adentro
                p.setStyle(Paint.Style.FILL); p.setColor(0x40ffffff); c.drawRect(x + ph * 0.4f, t + ph * 0.02f, fin - ph * 0.4f, t + ph * 0.02f + Math.max(1, ph * 0.03f), p);   // la rayita entre los dos renglones
                float q = x + ph * 0.45f;
                noche = sv != null && sv.climaNoche;
                if (dib > 0) { clima(c, q + ph * 0.36f, t2 + ph * 0.5f, ph * 0.3f, estado.toLowerCase(Locale.ROOT)); q += dib; }
                texto(c, izq, q, fila1, tam, 0xffffffff, true, Paint.Align.LEFT, fin - q);
                if (wl > 0) texto(c, lugar, q + wi + ph * 0.4f, fila1, tam * 0.8f, 0xf2ffffff, false, Paint.Align.LEFT, fin - q - wi - ph * 0.4f);
                q = x + ph * 0.45f;
                if (wa > 0) {                                                     // la montañita y los metros
                    float mw = ph * 0.48f, mh = tam * 0.55f;
                    gp.rewind(); gp.moveTo(q, fila2); gp.lineTo(q + mw * 0.36f, fila2 - mh); gp.lineTo(q + mw * 0.56f, fila2 - mh * 0.55f);
                    gp.lineTo(q + mw * 0.7f, fila2 - mh * 0.75f); gp.lineTo(q + mw, fila2); gp.close();
                    p.setColor(0xf2ffffff); c.drawPath(gp, p);
                    texto(c, alt, q + ph * 0.62f, fila2, tam * 0.78f, 0xffffffff, true, Paint.Align.LEFT, wa);
                    q += wa + ph * 0.7f;
                }
                if (wk > 0) {                                                     // la carreterita (la autonomía) y los km
                    float rw = ph * 0.5f, rh = tam * 0.62f, rb = fila2, rt = fila2 - rh;
                    gp.rewind(); gp.moveTo(q, rb); gp.lineTo(q + rw * 0.36f, rt); gp.lineTo(q + rw * 0.64f, rt); gp.lineTo(q + rw, rb); gp.close();
                    p.setColor(0xf2ffffff); c.drawPath(gp, p);
                    p.setColor(0xff2a4aa8); float lc = q + rw / 2, lw = Math.max(1, rw * 0.06f);
                    for (int k = 0; k < 3; k++) { float y1r = rb - rh * (0.08f + k * 0.34f), y0r = y1r - rh * 0.18f; c.drawRect(lc - lw * (1.4f - k * 0.3f), y0r, lc + lw * (1.4f - k * 0.3f), y1r, p); }
                    texto(c, km, q + ph * 0.75f, fila2, tam * 0.78f, 0xffffffff, true, Paint.Align.LEFT, wk);
                }
            } else if (!izq.isEmpty()) {
                tp.setTypeface(Typeface.DEFAULT_BOLD); tp.setTextSize(tam);
                float wi = tp.measureText(izq); tp.setTypeface(Typeface.DEFAULT); tp.setTextSize(tam * 0.72f);
                float we = estado.isEmpty() ? 0 : tp.measureText(estado) + ph * 0.25f, dib = grados.isEmpty() ? 0 : ph * 0.95f;
                if (reprAncho) we = 0;                                    // junto al reproductor: sin la palabra del clima, para que quepan la ciudad y la altura
                // después del clima, si caben: el lugar por donde va y, con una montañita, los metros sobre el mar
                int msnm = sv == null ? Integer.MIN_VALUE : sv.altura != Integer.MIN_VALUE ? sv.altura : sv.climaAltura;
                String lugar = sv == null ? "" : sv.climaLugar, alt = msnm == Integer.MIN_VALUE ? "" : msnm + " m";
                float x = x0 + mg * 2, libre = cx - medio - (x + ph * 0.45f + dib + wi + we + ph * 0.45f);
                float wa = alt.isEmpty() ? 0 : ph * 0.85f + tp.measureText(alt), wl = lugar.isEmpty() ? 0 : ph * 0.35f + tp.measureText(lugar);
                if (wl > 0 && wl + wa > libre && we > 0) { libre += we; we = 0; }   // no cabe todo: primero se va la palabra del clima (el dibujo ya lo dice)
                if (wl > libre) wl = 0;
                if (wl + wa > libre) wa = 0;                              // y antes que la ciudad se va la altura
                float fin = Math.min(x + ph * 0.45f + dib + wi + we + wl + wa + ph * 0.45f, cx - medio);
                vidrio(c, -2 * ph, t, fin, bm); finIzq = fin; climaX0 = x0; climaX1 = fin;
                x += ph * 0.45f;
                noche = sv != null && sv.climaNoche;
                if (dib > 0) { clima(c, x + ph * 0.36f, t + ph / 2, ph * 0.3f, estado.toLowerCase(Locale.ROOT)); x += dib; }
                texto(c, izq, x, base, tam, 0xffffffff, true, Paint.Align.LEFT, fin - x);
                if (we > 0) texto(c, estado, x + wi + ph * 0.25f, base, tam * 0.72f, 0xd9ffffff, false, Paint.Align.LEFT, fin - ph * 0.3f - x - wi);
                float q = x + wi + we;
                if (wl > 0) { texto(c, lugar, q + ph * 0.35f, base, tam * 0.72f, 0xf2ffffff, false, Paint.Align.LEFT, wl); q += wl; }
                if (wa > 0) {
                    float mx = q + ph * 0.35f, mw = ph * 0.42f, mh = tam * 0.5f;
                    gp.rewind(); gp.moveTo(mx, base); gp.lineTo(mx + mw * 0.36f, base - mh); gp.lineTo(mx + mw * 0.56f, base - mh * 0.55f);
                    gp.lineTo(mx + mw * 0.7f, base - mh * 0.75f); gp.lineTo(mx + mw, base); gp.close();
                    p.setStyle(Paint.Style.FILL); p.setColor(0xd9ffffff); c.drawPath(gp, p);
                    texto(c, alt, mx + mw + ph * 0.08f, base, tam * 0.72f, 0xf2ffffff, false, Paint.Align.LEFT, wa);
                }
            }
            if (!hayMusica) return;
            if (reprAncho) { reproductor(c, finIzq + mg * 2.5f, y0, x1 - mg * 2, y1, sv); return; }
            if (conBot) botonesMusica(c, cx, t + ph / 2, r, sv);   // atrás, pausa o seguir, siguiente
            android.graphics.Bitmap car = sv.cancionCaratula;
            boolean hayCar = car != null && !car.isRecycled();
            if (!hayCar && !conTitulo) return;
            String tit = conTitulo ? sv.cancionTitulo : "";
            tp.setTypeface(Typeface.DEFAULT_BOLD); tp.setTextSize(tam * 0.86f);
            // el disco: la carátula redonda, más grande que su cápsula (se sale por arriba y por abajo), girando mientras suena
            float dr = ph * 0.64f, lado = ph * 1.05f, fin = x1 - mg * 2, cabe = fin - ph * 0.4f - ph * 0.75f - (cx + medio);
            float wt = tit.isEmpty() || cabe < ph ? 0 : Math.min(tp.measureText(tit), cabe);
            float ini = fin - ph * 0.4f - (wt > 0 ? wt + ph * 0.75f : mg * 0.5f);
            vidrio(c, ini, t, fin, bm);
            if (botones) listaR.set(ini, t - mg, fin, bm + mg);
            if (hayCar) {                                             // la carátula de fondo, oscurecida, como el reproductor de Samsung
                float rr = ph / 2, tira = Math.min(car.getHeight(), car.getWidth() * ph / (fin - ini));
                gp.rewind(); gp.addRoundRect(ini, t, fin, bm, rr, rr, Path.Direction.CW);
                c.save(); c.clipPath(gp);
                carR.set(0, (int) ((car.getHeight() - tira) / 2), car.getWidth(), (int) ((car.getHeight() + tira) / 2)); gr.set(ini, t, fin, bm);
                p.setFilterBitmap(true); p.setColor(0xffffffff); p.setAlpha(0xb3); c.drawBitmap(car, carR, gr, p); p.setAlpha(255);
                p.setColor(0x73000000); c.drawRect(ini, t, fin, bm, p);
                c.restore();
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Math.max(1.5f, rr * 0.07f)); p.setColor(0xb3ffffff); c.drawRoundRect(ini, t, fin, bm, rr, rr, p);
                p.setStyle(Paint.Style.FILL);
            }
            long dura = sv.musicaDura;
            boolean avance = wt > ph && dura > 0;                     // la línea de por dónde va la canción, con su ola mientras suena
            if (wt > 0) texto(c, tit, ini + ph * 0.45f, base - tam * 0.03f - (avance ? ph * 0.1f : 0), tam * (avance ? 0.78f : 0.86f), 0xffffffff, true, Paint.Align.LEFT, wt + 2);
            if (avance) {
                long pos = sv.musicaPos + (sv.musicaPlay ? android.os.SystemClock.elapsedRealtime() - sv.musicaPosEn : 0);
                float f = Math.max(0, Math.min(1, pos / (float) dura)), xa = ini + ph * 0.45f, xb = xa + wt, yl = bm - ph * 0.17f, xk = xa + (xb - xa) * f, gl = Math.max(1.5f, ph * 0.035f);
                p.setStyle(Paint.Style.FILL);
                if (sv.musicaPlay && xk - xa > ph * 0.3f) for (int k = 0; k < 2; k++) {   // dos olas que se mueven sobre lo que ya sonó
                    double fase = System.currentTimeMillis() % 100000 / (k == 0 ? 260.0 : 410.0);
                    gp.rewind(); gp.moveTo(xa, yl);
                    for (int i = 0; i <= 20; i++) {
                        float u = i / 20f;
                        gp.lineTo(xa + (xk - xa) * u, yl - ph * 0.2f * (float) (Math.sin(Math.PI * u) * (0.55 + 0.45 * Math.sin(u * (k == 0 ? 9 : 6) + fase))));
                    }
                    gp.lineTo(xk, yl); gp.close();
                    p.setColor(k == 0 ? 0x99ff9a3d : 0x99ffe14d); c.drawPath(gp, p);
                }
                p.setColor(0x66ffffff); c.drawRoundRect(xk, yl - gl, xb, yl + gl, gl, gl, p);
                p.setColor(0xffe0662a); c.drawRoundRect(xa, yl - gl, xk, yl + gl, gl, gl, p);
                p.setColor(0xffffffff); c.drawCircle(xk, yl, gl * 2.6f, p); p.setColor(0xffe0662a); c.drawCircle(xk, yl, gl * 1.6f, p);
            }
            if (false) {                                              // el disco que giraba: se quitó (estorbaba; la carátula sigue de fondo)
                long ya = System.currentTimeMillis();
                if (sv.musicaPlay && discoCuando != 0) discoAng = (discoAng + (ya - discoCuando) * 0.045f) % 360;   // una vuelta cada 8 segundos
                discoCuando = ya;
                float dx = fin - ph / 2, dy = t + ph / 2;
                p.setStyle(Paint.Style.FILL); p.setColor(0x55000000); c.drawCircle(dx, dy + dr * 0.08f, dr * 1.04f, p);   // la sombra
                gr.set(dx - dr, dy - dr, dx + dr, dy + dr); gp.rewind(); gp.addCircle(dx, dy, dr, Path.Direction.CW);
                c.save(); c.clipPath(gp); c.rotate(discoAng, dx, dy); p.setColor(0xffffffff); p.setFilterBitmap(true); c.drawBitmap(car, null, gr, p); c.restore();
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Math.max(2, dr * 0.07f)); p.setColor(0xd9ffffff); c.drawCircle(dx, dy, dr, p);   // el borde de vidrio
                p.setStyle(Paint.Style.FILL); p.setColor(0xe6ffffff); c.drawCircle(dx, dy, dr * 0.17f, p);               // el centro del disco
                p.setColor(0xff1b2230); c.drawCircle(dx, dy, dr * 0.07f, p);
            }
        }
        private void botonesMusica(Canvas c, float cx, float cy, float r, CubiService sv) {
            botY = cy; botR = r;
            for (int i = 0; i < 3; i++) {
                float bx = cx + (i - 1) * r * 2.9f, g = r * 0.42f; botX[i] = bx;
                p.setStyle(Paint.Style.FILL); p.setColor(i == 1 ? 0xf2ffffff : 0x40ffffff); c.drawCircle(bx, cy, i == 1 ? r * 1.12f : r, p);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Math.max(1.5f, r * 0.07f)); p.setColor(0x99ffffff); c.drawCircle(bx, cy, i == 1 ? r * 1.12f : r, p);
                p.setStyle(Paint.Style.FILL); p.setColor(i == 1 ? 0xff1b2230 : 0xffffffff);
                if (i == 1 && sv.musicaPlay) { c.drawRect(bx - g, cy - g, bx - g * 0.3f, cy + g, p); c.drawRect(bx + g * 0.3f, cy - g, bx + g, cy + g, p); }
                else if (i == 1) tri(c, bx - g * 0.7f, cy - g, bx - g * 0.7f, cy + g, bx + g, cy);
                else {                                            // un triángulo y una barrita, hacia atrás o hacia adelante
                    float d = i - 1;
                    tri(c, bx - d * g * 0.9f, cy - g, bx - d * g * 0.9f, cy + g, bx + d * g * 0.5f, cy);
                    c.drawRect(bx + d * g * 0.55f - g * 0.14f, cy - g, bx + d * g * 0.55f + g * 0.14f + d * g * 0.2f, cy + g, p);
                }
            }
        }
        // La letra como en karaoke: el renglón que se canta, completo y grande, y apagado el que sigue. Va encima del mapa de
        // Google, arriba del reproductor, SOLO si el carrito (medido en el mapa) no está ahí; si está, va dentro del reproductor
        // en vez del título. Con el mapa propio va siempre adentro. En las partes sin voz se quita.
        static final float LETRA = 0.6f, CAJA = 0.65f;               // la letra de la canción al 60 % y su cuadro más bajito
        private String karT = ""; private float karW, karH, karTam; private String[] karL = {};
        private String[] partir(String t, float w, int max) {         // hasta max renglones que quepan en w, con el tamaño que tenga tp; lo que sobre, con puntos
            java.util.ArrayList<String> l = new java.util.ArrayList<>(); String r = ""; String[] q = t.trim().split("\\s+");
            for (int i = 0; i < q.length; i++) {
                String n = r.isEmpty() ? q[i] : r + " " + q[i];
                if (r.isEmpty() || l.size() + 1 >= max || tp.measureText(n) <= w) r = n; else { l.add(r); r = q[i]; }
            }
            l.add(TextUtils.ellipsize(r, tp, w, TextUtils.TruncateAt.END).toString());
            for (int i = 0; i < l.size() - 1; i++) l.set(i, TextUtils.ellipsize(l.get(i), tp, w, TextUtils.TruncateAt.END).toString());
            return l.toArray(new String[0]);
        }
        // t en la caja (x, y, w, h), centrada de alto: el tamaño más grande entre max y min con el que cabe completa
        private void letraGrande(Canvas c, String t, float x, float y, float w, float h, float max, float min) {
            tp.clearShadowLayer(); tp.setLetterSpacing(0); tp.setTextAlign(Paint.Align.LEFT); tp.setTypeface(GRUESA);
            if (!t.equals(karT) || Math.abs(w - karW) > 1 || Math.abs(h - karH) > 1) {
                karT = t; karW = w; karH = h;
                for (karTam = max; ; karTam = Math.max(min, karTam - max * 0.03f)) {
                    tp.setTextSize(karTam); int n = Math.max(1, (int) (h / (karTam * 1.12f)));
                    karL = partir(t, w, n);
                    if (karTam <= min || String.join(" ", karL).equals(t.trim().replaceAll("\\s+", " "))) break;
                }
            }
            tp.setTextSize(karTam); tp.setColor(0xffffffff);
            float by = y + (h - karL.length * karTam * 1.12f) / 2 + karTam * 0.9f;
            for (String l : karL) { c.drawText(l, x, by, tp); by += karTam * 1.12f; }
            tp.setTypeface(Typeface.DEFAULT_BOLD);
        }
        private boolean cantan(CubiService sv) { return sv.hayLetra() && !sv.letraAhora.isEmpty() && android.os.SystemClock.elapsedRealtime() - sv.letraCuando <= 4000; }
        private void karaoke(Canvas c, float x0, float y1, float x1, float u, CubiService sv) {
            float y0 = y1 - 24 * CAJA * u, mg = 4.5f * u;
            karY = y0;
            if (colAntes > y0 - u) x1 -= (pila == 2 ? 21 : 15) * u;   // la columna de botones baja hasta aquí: la letra le deja su puesto
            float w = x1 - x0 - 2 * mg;
            // el carrito en ese puesto (o casi): la letra se va para el reproductor, y solo vuelve cuando lleva 2 s despejado
            long ya = android.os.SystemClock.elapsedRealtime();
            if (karAlto > 0 && carroP.y > y0 - 6 * u && carroP.y < y1 + 6 * u && carroP.x > x0 - 6 * u && carroP.x < x1 + 6 * u) karTapa = ya;
            karAdentro = karAlto <= 0 || w < 40 * u || karTapa != 0 && ya - karTapa < 2000;
            if (karAdentro || !cantan(sv)) return;
            boolean sigue = !sv.letraSigue.isEmpty();
            p.setStyle(Paint.Style.FILL); p.setColor(0xc9070c18); c.drawRoundRect(x0, y0, x1, y1, 4.5f * u, 4.5f * u, p);
            letraGrande(c, sv.letraAhora, x0 + mg, y0 + 1.5f * u, w, (sigue ? 15f : 20f) * CAJA * u, 7.5f * LETRA * u, 4.4f * LETRA * u);
            if (sigue) texto(c, sv.letraSigue, x0 + mg, y1 - 2f * u, 4.3f * LETRA * u, 0xa6ffffff, false, Paint.Align.LEFT, w);
        }
        // El reproductor ancho (estilo del de Samsung): una tarjeta con la carátula de fondo, oscurecida; la canción, debajo el
        // artista y la línea de avance con su ola; a la derecha los botones y el disco. La letra la pone karaoke().
        private boolean reprAncho;
        private void reproductor(Canvas c, float xi, float y0, float xf, float y1, CubiService sv) {
            float alto = y1 - y0, pt = y0 + alto * 0.09f, pb = y1 - alto * 0.09f, PH = pb - pt, rr = PH * 0.34f;
            android.graphics.Bitmap car = sv.cancionCaratula;
            boolean hayCar = car != null && !car.isRecycled();
            karaoke(c, Math.max(xi, zLibre), pt - alto * 0.05f, xf, alto / 20, sv);   // la barra mide 20 u; a la derecha de la gata
            p.setStyle(Paint.Style.FILL); p.setColor(0x3d05070c); c.drawRoundRect(xi, pt + rr * 0.12f, xf, pb + rr * 0.12f, rr, rr, p);   // la sombra
            p.setColor(hayCar ? 0x40ffffff : 0x59ffffff); c.drawRoundRect(xi, pt, xf, pb, rr, rr, p);
            if (hayCar) {
                float tira = Math.min(car.getHeight(), car.getWidth() * PH / (xf - xi));
                gp.rewind(); gp.addRoundRect(xi, pt, xf, pb, rr, rr, Path.Direction.CW);
                c.save(); c.clipPath(gp);
                carR.set(0, (int) ((car.getHeight() - tira) / 2), car.getWidth(), (int) ((car.getHeight() + tira) / 2)); gr.set(xi, pt, xf, pb);
                p.setFilterBitmap(true); p.setColor(0xffffffff); p.setAlpha(0xb3); c.drawBitmap(car, carR, gr, p); p.setAlpha(255);
                p.setColor(0x80000000); c.drawRect(xi, pt, xf, pb, p);
                c.restore();
            }
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Math.max(1.5f, PH * 0.025f)); p.setColor(0xb3ffffff); c.drawRoundRect(xi, pt, xf, pb, rr, rr, p);
            p.setStyle(Paint.Style.FILL);
            boolean adentro = karAdentro && cantan(sv);
            float dr = PH * 0.56f, dx = xf - PH * 0.5f, dy = pt + PH / 2;
            boolean disco = false;   // sin puesto para todo, el disco es lo que sobra (la carátula igual está de fondo)
            float der = disco ? dx - dr - PH * 0.2f : xf - PH * 0.3f;   // der: hasta dónde llega lo que no es el disco
            float xa = xi + PH * 0.32f, xb = der - PH * 0.1f;
            if (botones && der - xa > PH * 4) {                       // los botones, antes del disco
                float r = PH * (!adentro && der - xa > PH * 5.5f ? 0.27f : 0.2f);
                botonesMusica(c, der - r * 4.1f, dy, r, sv);
                xb = der - r * 8.2f - PH * 0.25f;
            }
            if (botones) listaR.set(xi, pt, xb, pb);                  // tocar el texto abre las listas
            float cabe = xb - xa;
            if (cabe > PH) {
                if (adentro) letraGrande(c, sv.letraAhora, xa, pt + PH * 0.05f, cabe, PH * 0.73f, PH * 0.34f * LETRA, PH * 0.2f * LETRA);
                else {
                tp.setTypeface(Typeface.DEFAULT_BOLD); tp.setTextSize(PH * 0.3f);
                float tt = PH * 0.3f * Math.max(0.75f, Math.min(1, cabe / Math.max(1, tp.measureText(sv.cancionTitulo))));   // un título largo se achica un poco antes de cortarse
                texto(c, sv.cancionTitulo, xa, pt + PH * 0.37f, tt, 0xffffffff, true, Paint.Align.LEFT, cabe);
                texto(c, sv.cancionArtista, xa, pt + PH * 0.65f, PH * 0.23f, 0xd9ffffff, false, Paint.Align.LEFT, cabe);
                }
                long dura = sv.musicaDura;
                if (dura > 0) {
                    long pos = sv.musicaPos + (sv.musicaPlay ? android.os.SystemClock.elapsedRealtime() - sv.musicaPosEn : 0);
                    float f = Math.max(0, Math.min(1, pos / (float) dura)), yl = pb - PH * 0.15f, xk = xa + cabe * f, gl = Math.max(1.5f, PH * 0.028f);
                    if (botones) { progR.set(xa - PH * 0.1f, yl - PH * 0.2f, xb + PH * 0.1f, pb); progX0 = xa; progX1 = xb; }   // tocar la barrita: ir a esa parte
                    if (sv.musicaPlay && !adentro && xk - xa > PH * 0.3f) for (int k = 0; k < 2; k++) {   // dos olas que se mueven sobre lo que ya sonó
                        double fase = System.currentTimeMillis() % 100000 / (k == 0 ? 260.0 : 410.0);
                        gp.rewind(); gp.moveTo(xa, yl);
                        for (int i = 0; i <= 40; i++) {
                            float u = i / 40f;
                            gp.lineTo(xa + (xk - xa) * u, yl - PH * 0.13f * (float) (Math.sin(Math.PI * u) * (0.55 + 0.45 * Math.sin(u * (k == 0 ? 14 : 9) + fase))));
                        }
                        gp.lineTo(xk, yl); gp.close();
                        p.setColor(k == 0 ? 0x99ff9a3d : 0x99ffe14d); c.drawPath(gp, p);
                    }
                    p.setColor(0x66ffffff); c.drawRoundRect(xk, yl - gl, xb, yl + gl, gl, gl, p);
                    p.setColor(0xffe0662a); c.drawRoundRect(xa, yl - gl, xk, yl + gl, gl, gl, p);
                    p.setColor(0xffffffff); c.drawCircle(xk, yl, gl * 2.6f, p); p.setColor(0xffe0662a); c.drawCircle(xk, yl, gl * 1.6f, p);
                }
            }
            if (disco) {                                              // el disco, girando mientras suena
                long ya = System.currentTimeMillis();
                if (sv.musicaPlay && discoCuando != 0) discoAng = (discoAng + (ya - discoCuando) * 0.045f) % 360;
                discoCuando = ya;
                p.setStyle(Paint.Style.FILL); p.setColor(0x55000000); c.drawCircle(dx, dy + dr * 0.08f, dr * 1.04f, p);
                gr.set(dx - dr, dy - dr, dx + dr, dy + dr); gp.rewind(); gp.addCircle(dx, dy, dr, Path.Direction.CW);
                c.save(); c.clipPath(gp); c.rotate(discoAng, dx, dy); p.setColor(0xffffffff); p.setFilterBitmap(true); c.drawBitmap(car, null, gr, p); c.restore();
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Math.max(2, dr * 0.07f)); p.setColor(0xd9ffffff); c.drawCircle(dx, dy, dr, p);
                p.setStyle(Paint.Style.FILL); p.setColor(0xe6ffffff); c.drawCircle(dx, dy, dr * 0.17f, p);
                p.setColor(0xff1b2230); c.drawCircle(dx, dy, dr * 0.07f, p);
            }
        }
        private final RectF progR = new RectF(); private float progX0, progX1;
        float tocaProgreso(float x, float y) { return progR.contains(x, y) && progX1 > progX0 ? Math.max(0, Math.min(1, (x - progX0) / (progX1 - progX0))) : -1; }
        private float discoAng; private long discoCuando; private final android.graphics.Rect carR = new android.graphics.Rect();
        // Cargando (y quieto): electricidad líquida verde que sube hasta el % por encima de todo, translúcida para que se vea
        // la gata durmiendo detrás; el número grande y unas "z" que suben.
        private final Path cargaP = new Path();
        private void carga(Canvas c, Rect a, long ahora, int pc) {
            float w = a.width(), h = a.height(), nivel = a.bottom - h * (0.08f + 0.84f * pc / 100f), t = (ahora % 100000) / 1000f, amp = h * 0.018f;
            cargaP.rewind(); cargaP.moveTo(a.left, a.bottom);
            for (float x = 0; x <= w + 8; x += 8) cargaP.lineTo(a.left + x, nivel + (float) (Math.sin(x / w * 9 + t * 2.4) * amp + Math.sin(x / w * 4 - t * 1.3) * amp * 0.6));
            cargaP.lineTo(a.right, a.bottom); cargaP.close();
            pq.setStyle(Paint.Style.FILL); pq.setShader(new android.graphics.LinearGradient(0, nivel, 0, a.bottom, 0x6639ff9a, 0x8812a45a, android.graphics.Shader.TileMode.CLAMP));
            c.drawPath(cargaP, pq); pq.setShader(null);
            pq.setStyle(Paint.Style.STROKE); pq.setStrokeWidth(Math.max(2, h * 0.006f)); pq.setColor(0xccb8ffd8); c.drawPath(cargaP, pq);   // el borde brillante de la superficie
            pq.setStyle(Paint.Style.FILL);
            for (int i = 0; i < 18; i++) {                            // burbujitas de electricidad que suben dentro del líquido
                float u1 = (i * 0.618034f) % 1, sube = ((t * (0.25f + u1 * 0.3f) + i * 0.37f) % 1), by = a.bottom - (a.bottom - nivel) * sube;
                pq.setColor(0xb0d6ffe8); pq.setAlpha((int) (180 * (1 - sube))); c.drawCircle(a.left + w * ((i * 0.7548777f) % 1), by, h * (0.004f + u1 * 0.006f), pq);
            }
            pq.setAlpha(255);
            ptq.setTypeface(Typeface.DEFAULT_BOLD); ptq.setTextAlign(Paint.Align.RIGHT); ptq.setColor(0xffffffff); ptq.setShadowLayer(h * 0.02f, 0, 0, 0xaa0a6b3a);
            ptq.setTextSize(h * 0.22f); c.drawText(pc + "%", a.right - w * 0.05f, a.top + h * 0.3f, ptq);
            ptq.setTextSize(h * 0.05f); ptq.setTypeface(Typeface.DEFAULT); c.drawText("cargando", a.right - w * 0.05f, a.top + h * 0.38f, ptq); ptq.clearShadowLayer();
            ptq.setTextAlign(Paint.Align.LEFT);
            for (int i = 0; i < 3; i++) {                              // Gigi duerme: z que suben y se apagan
                float f = ((t * 0.35f) + i / 3f) % 1; ptq.setTextSize(h * (0.04f + 0.025f * i)); ptq.setColor(0xffffffff); ptq.setAlpha((int) (220 * (1 - f)));
                c.drawText("z", a.left + w * (0.3f + 0.04f * i + 0.03f * f), a.top + h * (0.32f - 0.08f * i - 0.1f * f), ptq);
            }
            ptq.setAlpha(255);
        }
        // ---------- la pila con forma de gato ----------
        // Tres estilos (se escogen en la app): 0 cabeza de vidrio con la carga como líquido, 1 oscura con el borde que se
        // enciende hasta el nivel, 2 pastilla de vidrio con orejas que se llena de lado; 3 = no mostrar.
        int pila; private float destIzq;
        static final float WLTP_DE_NEDC = 435f / 520f;                // el Ora 5: 520 km NEDC son unos 435 km WLTP
        static final String CABEZA = "M16.5 6.2Q12.6 3.6 12 8.4L8.2 43C4.6 70 24 92.5 50 92.5S95.4 70 91.8 43L88 8.4Q87.4 3.6 83.5 6.2L64.5 20.6Q50 15.4 35.5 20.6Z";
        // 4 huella, 5 corazón, 6 carrito (de lado, las ruedas se dibujan encima); 3 sigue siendo "no mostrar"
        static final String HUELLA = "M22 68A28 24 0 1 0 78 68A28 24 0 1 0 22 68ZM9 40A9 12 0 1 0 27 40A9 12 0 1 0 9 40ZM26 20A10 13 0 1 0 46 20A10 13 0 1 0 26 20ZM54 20A10 13 0 1 0 74 20A10 13 0 1 0 54 20ZM73 40A9 12 0 1 0 91 40A9 12 0 1 0 73 40Z";
        static final String CORAZON = "M50 90C20 68 4 52 4 32C4 16 16 6 29 6C39 6 46 12 50 20C54 12 61 6 71 6C84 6 96 16 96 32C96 52 80 68 50 90Z";
        static final String CARRITO = "M10 72Q5 72 5 64V56Q5 48 14 47L24 45L33 30Q37 24 45 24H64Q72 24 77 31L85 44Q95 47 95 56V64Q95 72 90 72Z";
        static final String PASTI = "M31 92A27 27 0 0 1 25.4 38.6L28.2 12.4Q29 6.6 33.6 10.4L56 34.6L60 34.6L78.4 10.4Q83 6.6 83.8 12.4L86.6 38H129A27 27 0 0 1 129 92Z";
        private final Path pilaF = new Path(), pilaO = new Path(), pilaR = new Path(); private int pilaForma = -1, pilaSh = -1;
        private final Paint pq = new Paint(Paint.ANTI_ALIAS_FLAG); private final TextPaint ptq = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private android.graphics.Shader shVid, shLiq, shBri, shBor;
        private float olaAmp = 1.2f, olaIncl, olaVel; private double kmhAntes = -1; private long olaT;
        // x, y: la esquina del gato; h: su alto (el ancho sale de la forma). Se dibuja en vivo, en medidas de 100 x 96
        // (160 x 96 la pastilla), para que el líquido se mueva:
        //  - andando, la superficie hace olas y se inclina con cada acelerón o frenada (y se calma sola);
        //  - cargando, las olas van más rápido, suben burbujas, el borde late y sale el rayito.
        private void pilaIcono(Canvas c, float x, float y, float h, int pc, boolean carg, CubiService sv) {
            final android.graphics.Shader.TileMode CL = android.graphics.Shader.TileMode.CLAMP;
            boolean pas = pila == 2, osc = pila == 1, bajo = pc < 15; int W = pas ? 160 : 100, nivelC = bajo ? 0 : pc < 35 ? 1 : 2;
            int c0 = bajo ? 0xffff9a8a : pc < 35 ? 0xffffe08a : 0xffa8ffcb, c1 = bajo ? 0xfff0443a : pc < 35 ? 0xfff5a524 : 0xff2fc47a;
            int c2 = bajo ? 0xffff6b5e : pc < 35 ? 0xffffc94d : 0xff63e39b, borde = bajo ? 0xffff8072 : 0xffffffff;
            if (pilaForma != pila) { pilaForma = pila; pilaF.set(androidx.core.graphics.PathParser.createPathFromPathData(pas ? PASTI : pila == 4 ? HUELLA : pila == 5 ? CORAZON : pila == 6 ? CARRITO : CABEZA)); }
            final boolean nuevo = pila >= 4;                            // huella, corazón o carrito: el % va al lado del número
            final float yA = pila == 4 ? 7 : pila == 5 ? 6 : pila == 6 ? 24 : 9, yB = pila == 4 ? 92 : pila == 5 ? 90 : pila == 6 ? 72 : 92.5f;   // de dónde a dónde se llena
            float ey = pas ? 44 : 22, ry = pas ? 9 : 16;
            if (pilaSh != pila * 4 + nivelC) {                        // los degradados van en medidas del dibujo: sirven para cualquier tamaño
                pilaSh = pila * 4 + nivelC;
                shVid = new android.graphics.LinearGradient(0, 0, 0, 96, osc ? 0xc70a1230 : 0x57ffffff, osc ? 0xe0050a1e : 0x1affffff, CL);
                shLiq = new android.graphics.LinearGradient(0, 20, 0, 96, c0, c1, CL);
                shBri = new android.graphics.LinearGradient(0, ey - ry, 0, ey + ry, osc ? 0x24ffffff : 0x46ffffff, 0x00ffffff, CL);
                shBor = new android.graphics.LinearGradient(0, 0, 0, 96, new int[]{borde, borde & 0x8cffffff, borde & 0xe6ffffff}, new float[]{0, 0.55f, 1}, CL);
            }
            // el movimiento del líquido
            long ahora = System.currentTimeMillis(); float dt = olaT == 0 ? 0 : Math.min(0.1f, (ahora - olaT) / 1000f); olaT = ahora;
            double kmh = sv == null || sv.kmh < 0 ? 0 : sv.kmh;
            float empuje = kmhAntes < 0 ? 0 : (float) Math.max(-12, Math.min(12, kmh - kmhAntes)); kmhAntes = kmh;
            boolean acel = ahora - CubiCarroDatos.movido < 2000;      // el acelerómetro del carro, si lo está dando: en las curvas el líquido se va de lado
            float meta = acel ? Math.max(-10, Math.min(10, -CubiCarroDatos.lado * 7)) : 0;
            olaVel += (acel ? 0 : -empuje * 9) + ((meta - olaIncl) * 60 - olaVel * 5) * dt; olaIncl = Math.max(-11, Math.min(11, olaIncl + olaVel * dt));   // un resorte: se va de lado y vuelve
            olaAmp += ((carg ? 2.2f : kmh > 3 ? 2.6f : 1.1f) + Math.min(5, Math.abs(empuje) * 1.5f) + (acel ? Math.min(4, Math.abs(CubiCarroDatos.frente) * 2.5f) : 0) - olaAmp) * Math.min(1, dt * (Math.abs(empuje) > 0.5f ? 30 : 1.2f));
            double fase = ahora % 1000000 * (carg ? 0.0062 : 0.0034);
            float late = carg ? 0.5f + 0.5f * (float) Math.sin(ahora % 100000 / 420.0) : 0;
            float e = h / 96f;
            c.save(); c.translate(x, y); c.scale(e, e);
            pq.setShader(null); pq.setStrokeJoin(Paint.Join.ROUND);
            if (carg) { pq.setStyle(Paint.Style.STROKE); pq.setColor(c2); pq.setStrokeWidth(9); pq.setAlpha((int) (30 + 50 * late)); c.drawPath(pilaF, pq); pq.setStrokeWidth(6); pq.setAlpha((int) (60 + 90 * late)); c.drawPath(pilaF, pq); }
            pq.setStyle(Paint.Style.FILL); pq.setColor(0x50030a2c); c.save(); c.translate(0, 3); c.drawPath(pilaF, pq); c.restore();     // la sombra
            if (!osc) { pq.setColor(0x8c143099); c.drawPath(pilaF, pq); }
            pq.setColor(0xffffffff); pq.setShader(shVid); c.drawPath(pilaF, pq); pq.setShader(null);
            c.save(); c.clipPath(pilaF);
            float ny = yB - (yB - yA) * pc / 100f, nx = 4 + 152 * pc / 100f;
            pilaO.rewind();
            if (pas) {                                                // de lado: la orilla del líquido es la que ondea
                pilaO.moveTo(0, 30);
                for (int i = 0; i <= 11; i++) { float yy = 30 + i * 6; pilaO.lineTo(nx + olaIncl * 0.5f * (yy - 65) / 30f + olaAmp * (float) Math.sin(yy * 0.2 + fase), yy); }
                pilaO.lineTo(0, 96); pilaO.close();
            } else {
                pilaO.moveTo(-5, 100);
                for (int i = 0; i <= 22; i++) { float xx = -5 + i * 5; pilaO.lineTo(xx, ny + olaIncl * (xx - 50) / 50f + olaAmp * (float) Math.sin(xx * 0.13 + fase) + olaAmp * 0.4f * (float) Math.sin(xx * 0.29 - fase * 1.3)); }
                pilaO.lineTo(105, 100); pilaO.close();
            }
            if (osc) {                                                // el borde ancho: apagado entero y encendido hasta el líquido
                pq.setStyle(Paint.Style.STROKE); pq.setStrokeWidth(15); pq.setColor(0x29ffffff); c.drawPath(pilaF, pq);
                c.save(); c.clipPath(pilaO); pq.setColor(0xffffffff); pq.setShader(shLiq); if (carg) pq.setAlpha((int) (190 + 65 * late)); c.drawPath(pilaF, pq); pq.setShader(null); c.restore();
                pq.setStyle(Paint.Style.FILL);
            } else {
                pq.setColor(0xffffffff); pq.setShader(shLiq); c.drawPath(pilaO, pq); pq.setShader(null);
                pq.setStyle(Paint.Style.STROKE); pq.setStrokeWidth(1.6f); pq.setColor(0x8cffffff); c.drawPath(pilaO, pq); pq.setStyle(Paint.Style.FILL);
                if (carg) for (int i = 0; i < 5; i++) {              // burbujas que suben
                    float rec = pas ? 50 : Math.max(8, 92 - ny), sube = (float) ((ahora % 1000000 * 0.022 + i * 37) % rec);
                    float bx = pas ? 12 + (nx - 16) * ((i * 0.23f + 0.1f) % 1f) : 22 + i * 14 + 3 * (float) Math.sin(fase + i);
                    pq.setColor(0xffffffff); pq.setAlpha((int) (150 * (1 - sube / rec))); c.drawCircle(bx, 90 - sube, 1.4f + (i % 3) * 0.6f, pq);
                }
            }
            pq.setStyle(Paint.Style.FILL); pq.setColor(0xffffffff); pq.setShader(shBri); c.drawOval(W * 0.04f, ey - ry, W * 0.96f, ey + ry, pq); pq.setShader(null);   // el brillo de arriba
            c.restore();
            pq.setStyle(Paint.Style.STROKE); pq.setStrokeWidth(osc ? 2 : 3.4f); pq.setColor(0xffffffff); pq.setShader(shBor); c.drawPath(pilaF, pq); pq.setShader(null);   // el borde de luz
            if (pila == 6) for (int i = 0; i < 2; i++) {                // las ruedas del carrito
                float rx = i == 0 ? 28 : 73;
                pq.setShader(null); pq.setStyle(Paint.Style.FILL); pq.setColor(0xff121628); c.drawCircle(rx, 72, 11, pq);
                pq.setColor(0xffbec8dc); c.drawCircle(rx, 72, 4, pq);
                pq.setStyle(Paint.Style.STROKE); pq.setStrokeWidth(2.6f); pq.setColor(0xffffffff); c.drawCircle(rx, 72, 11, pq); pq.setStyle(Paint.Style.FILL);
            }
            chispas(c, dt, ahora, ny, carg, pas, nx, c0, c2);           // si se sacude: gotitas que rebosan y chispitas
            String t = String.valueOf(pc);                             // el número, adentro (más arriba) y debajo el %
            float tam = pas ? 34 : pila == 6 ? (pc == 100 ? 20 : 24) : nuevo ? (pc == 100 ? 24 : 29) : pc == 100 ? 27 : 32, cx = (pas ? 82 : 50) - (carg || nuevo ? 7 : 0), cy = pas ? 76 : pila == 4 ? 78 : pila == 5 ? 52 : pila == 6 ? 58 : 63;
            ptq.setTypeface(Typeface.DEFAULT_BOLD); ptq.setTextSize(tam); ptq.setTextAlign(Paint.Align.CENTER); ptq.setLetterSpacing(-0.03f);
            ptq.setStyle(Paint.Style.STROKE); ptq.setStrokeWidth(3.2f); ptq.setStrokeJoin(Paint.Join.ROUND); ptq.setColor(0x8007123d); c.drawText(t, cx, cy, ptq);
            ptq.setStyle(Paint.Style.FILL); ptq.setColor(0xffffffff); c.drawText(t, cx, cy, ptq);
            {   // el porcentaje: en el gato debajo del número; en la pastilla al lado
                boolean lado = pas || nuevo; float pt = pas ? 18 : nuevo ? 13 : 15, px = lado ? cx + ptq.measureText(t) / 2 + 2 : cx, py = lado ? cy : cy + 17;
                ptq.setTextSize(pt); ptq.setTextAlign(lado ? Paint.Align.LEFT : Paint.Align.CENTER);
                ptq.setStyle(Paint.Style.STROKE); ptq.setStrokeWidth(2.4f); ptq.setColor(0x8007123d); c.drawText("%", px, py, ptq);
                ptq.setStyle(Paint.Style.FILL); ptq.setColor(0xe6ffffff); c.drawText("%", px, py, ptq);
                ptq.setTextSize(tam); ptq.setTextAlign(Paint.Align.CENTER);
            }
            if (carg) {                                               // el rayito, que late
                float z = tam / 32f * (0.92f + 0.14f * late), rx = cx + ptq.measureText(t) / 2 + 8 * tam / 32f + (pas ? 16 : 0), ry2 = cy - tam * 0.34f;
                pilaR.rewind(); pilaR.moveTo(rx + 2.5f * z, ry2 - 11 * z); pilaR.lineTo(rx - 6.5f * z, ry2 + 2 * z); pilaR.lineTo(rx - z, ry2 + 2 * z); pilaR.lineTo(rx - 3.5f * z, ry2 + 11 * z); pilaR.lineTo(rx + 6.5f * z, ry2 - 3 * z); pilaR.lineTo(rx + z, ry2 - 3 * z); pilaR.close();
                pq.setStyle(Paint.Style.STROKE); pq.setStrokeWidth(1.6f); pq.setColor(0x8007123d); c.drawPath(pilaR, pq);
                pq.setStyle(Paint.Style.FILL); pq.setColor(0xfffff7c2); c.drawPath(pilaR, pq);
            }
            c.restore();
        }
        // La pila junto al reloj, siempre que el carro dé la batería: el gatito a la izquierda de la hora y debajo los km
        // que quedan (WLTP). x: donde empieza la hora; cy: su centro; tam: su tamaño.
        // los km que quedan, los WLTP (lo que da el carro, pasado de NEDC); sin escribir "WLTP"
        static String kmWltp(CubiEnergia en) { return Double.isNaN(en.rangoCarro) ? "" : Math.round(en.rangoCarro * WLTP_DE_NEDC) + " km"; }
        private void pilaReloj(Canvas c, float x, float cy, float tam, CubiService sv) {
            final CubiEnergia en = CubiCarroDatos.cuentas;
            if (pila == 3 || Double.isNaN(en.energia)) return;
            int pc = (int) Math.max(0, Math.min(100, Math.round(en.bateria)));
            float ih = tam * 0.86f, iw = ih * (pila == 2 ? 160 / 96f : 100 / 96f), ix = x - tam * 0.12f - iw;   // la pila junto a la hora, casi tan alta como los números
            if (ix < 0) return;
            pilaIcono(c, ix, cy - ih * 0.58f, ih, pc, en.cargando, sv);
            float kv = CubiCarroDatos.kmhCarro(); if (kv < 0 && sv != null) kv = sv.kmh;   // la velocidad del carro (o la del GPS): chiquita, debajo de la pila
            String km = kv >= 3 ? Math.round(kv) + " km/h" : "";
            if (!km.isEmpty()) texto(c, km, ix + iw / 2, cy + ih * 0.38f + tam * 0.16f, tam * 0.13f, 0xf0ffffff, true, Paint.Align.CENTER, iw * 2.2f);
        }
        // Cuando el carro sacude el líquido (curva, frenada, acelerón) rebosa un poquito: saltan gotitas del lado que sube y
        // chispitas de electricidad que se apagan solas. Sutil: pocas a la vez y solo con sacudidas de verdad (o cargando).
        // En las medidas del dibujo (100 x 96); salen por fuera del gato, sin recorte.
        private final float[] chX = new float[14], chY = new float[14], chVx = new float[14], chVy = new float[14], chV = new float[14];
        private final boolean[] chRayo = new boolean[14];
        private final java.util.Random azar = new java.util.Random();
        private final Path chP = new Path();
        private void chispas(Canvas c, float dt, long ahora, float ny, boolean carg, boolean pas, float nx, int cLiq, int cBorde) {
            float sacude = Math.abs(olaVel) / 45f + Math.max(0, olaAmp - 3.2f) / 3f;   // 0 quieto; ~1 una curva o frenada fuerte
            float tasa = (sacude > 0.35f ? Math.min(14, (sacude - 0.35f) * 18) : 0) + (carg ? 0.8f : 0);   // cuántas por segundo
            if (dt > 0 && azar.nextFloat() < tasa * dt) for (int i = 0; i < chV.length; i++) if (chV[i] <= 0) {
                boolean izq = olaIncl > 0 ? azar.nextFloat() < 0.8f : azar.nextFloat() < 0.2f;   // sale del lado que sube
                float x0 = pas ? nx : izq ? 18 + azar.nextFloat() * 14 : 68 + azar.nextFloat() * 14;
                chX[i] = x0; chY[i] = pas ? 40 + azar.nextFloat() * 40 : ny + olaIncl * (x0 - 50) / 50f - 2;
                chVx[i] = pas ? 12 + azar.nextFloat() * 18 : (izq ? -1 : 1) * (6 + azar.nextFloat() * 16);
                chVy[i] = -(28 + azar.nextFloat() * 30) * (0.7f + Math.min(1.2f, sacude) * 0.5f);
                chRayo[i] = carg || azar.nextFloat() < 0.45f; chV[i] = chRayo[i] ? 0.45f : 0.8f;
                break;
            }
            for (int i = 0; i < chV.length; i++) {
                if (chV[i] <= 0) continue;
                chV[i] -= dt; chVy[i] += 120 * dt; chX[i] += chVx[i] * dt; chY[i] += chVy[i] * dt;
                if (chV[i] <= 0) continue;
                float a = Math.min(1, chV[i] * 3);
                if (chRayo[i]) {                                          // una chispita: un zigzag corto que titila
                    float l = (float) Math.hypot(chVx[i], chVy[i]) + 1e-3f, ux = chVx[i] / l, uy = chVy[i] / l, k = 7, s = (ahora / 40 + i) % 2 == 0 ? 1 : -1;
                    chP.rewind(); chP.moveTo(chX[i], chY[i]);
                    chP.lineTo(chX[i] - ux * k * 0.4f - uy * 2.6f * s, chY[i] - uy * k * 0.4f + ux * 2.6f * s);
                    chP.lineTo(chX[i] - ux * k * 0.6f + uy * 2.6f * s, chY[i] - uy * k * 0.6f - ux * 2.6f * s);
                    chP.lineTo(chX[i] - ux * k, chY[i] - uy * k);
                    pq.setShader(null); pq.setStyle(Paint.Style.STROKE); pq.setStrokeCap(Paint.Cap.ROUND);
                    pq.setColor(cBorde); pq.setAlpha((int) (110 * a)); pq.setStrokeWidth(5.5f); c.drawPath(chP, pq);
                    pq.setColor(0xfffff7c2); pq.setAlpha((int) (255 * a)); pq.setStrokeWidth(2.4f); c.drawPath(chP, pq);
                    pq.setStyle(Paint.Style.FILL); pq.setStrokeCap(Paint.Cap.BUTT);
                } else {                                                 // una gotita del líquido, con su brillo
                    pq.setShader(null); pq.setStyle(Paint.Style.FILL);
                    pq.setColor(cLiq); pq.setAlpha((int) (235 * a)); c.drawCircle(chX[i], chY[i], 2.6f, pq);
                    pq.setColor(0xffffffff); pq.setAlpha((int) (200 * a)); c.drawCircle(chX[i] - 0.8f, chY[i] - 0.8f, 0.9f, pq);
                }
            }
            pq.setAlpha(255);
        }
        // Una cápsula de vidrio: translúcida (deja ver el fondo), más clara arriba, con borde de luz y su sombra.
        // ponytail: no desenfoca lo que tiene detrás (el vidrio de verdad lo hace); en este lienzo eso cuesta un cuadro aparte.
        private android.graphics.Shader vidSh; private float vidT = -1, vidB = -1;
        private final Path vp = new Path();
        private void vidrio(Canvas c, float xa, float ya, float xb, float yb) {
            float rr = (yb - ya) / 2;
            float ri = xa < 0 ? 0 : rr;
            float[] rad = {ri, ri, rr, rr, rr, rr, ri, ri};               // pegada al borde: esquinas izquierdas rectas; suelta (la música): redonda
            if (vidSh == null || vidT != ya || vidB != yb) {
                vidT = ya; vidB = yb;
                vidSh = new android.graphics.LinearGradient(0, ya, 0, yb, new int[]{0x70ffffff, 0x30ffffff, 0x48ffffff}, new float[]{0, 0.55f, 1}, android.graphics.Shader.TileMode.CLAMP);
            }
            p.setStyle(Paint.Style.FILL); p.setColor(0x3d05070c); vp.rewind(); vp.addRoundRect(xa, ya + rr * 0.12f, xb, yb + rr * 0.12f, rad, Path.Direction.CW); c.drawPath(vp, p);   // la sombra, que además oscurece el fondo para que se lea la letra
            p.setColor(0xffffffff); vp.rewind(); vp.addRoundRect(xa, ya, xb, yb, rad, Path.Direction.CW); p.setShader(vidSh); c.drawPath(vp, p); p.setShader(null);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Math.max(1.5f, rr * 0.07f)); p.setColor(0xb3ffffff); c.drawPath(vp, p);
            p.setStyle(Paint.Style.FILL);
        }
        // el dibujito del clima: sol, nube, o nube con gotas
        private void clima(Canvas c, float cx, float cy, float r, String e) {
            boolean sol = e.contains("sol") || e.contains("despej"), agua = e.contains("lluv") || e.contains("llov") || e.contains("torment");
            p.setStyle(Paint.Style.FILL);
            if (noche) {                                                  // de noche: una luna (sola si está despejado; asomada tras la nube si no)
                float lx = cx + (sol ? 0 : r * 0.55f), ly = cy - (sol ? 0 : r * 0.5f), lr = r * (sol ? 0.9f : 0.6f);
                gp.rewind(); gp.addCircle(lx, ly, lr, Path.Direction.CW); recorte.rewind(); recorte.addCircle(lx + lr * 0.45f, ly - lr * 0.3f, lr * 0.85f, Path.Direction.CW);
                gp.op(recorte, Path.Op.DIFFERENCE); p.setColor(0xffdfe5ff); c.drawPath(gp, p);
            } else
            if (sol || e.contains("parcial")) { p.setColor(NARANJA); c.drawCircle(cx + (sol ? 0 : r * 0.5f), cy - (sol ? 0 : r * 0.45f), r * (sol ? 0.95f : 0.6f), p); }
            if (!sol) {
                p.setColor(0xffeef2fa);
                c.drawCircle(cx - r * 0.5f, cy + r * 0.1f, r * 0.55f, p); c.drawCircle(cx + r * 0.15f, cy - r * 0.25f, r * 0.7f, p); c.drawCircle(cx + r * 0.75f, cy + r * 0.15f, r * 0.5f, p);
                c.drawRect(cx - r * 0.5f, cy + r * 0.1f, cx + r * 0.75f, cy + r * 0.65f, p);
            }
            if (agua) {
                p.setColor(0xff8fd0ff); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(r * 0.2f); p.setStrokeCap(Paint.Cap.ROUND);
                for (int i = -1; i <= 1; i++) c.drawLine(cx + i * r * 0.55f, cy + r * 0.9f, cx + i * r * 0.55f - r * 0.15f, cy + r * 1.3f, p);
                p.setStyle(Paint.Style.FILL);
            }
        }
        // el cuadro pequeño con los datos del viaje: a cuánto está el destino, a qué hora se llega y en cuántos segundos toca girar
        private void viaje(Canvas c, float x0, float y0, float x1, float y1, CubiService sv, float u) {
            p.setStyle(Paint.Style.FILL); p.setColor(fundido ? VELO : PANEL); gr.set(x0, y0, x1, y1); c.drawRoundRect(gr, 5 * u, 5 * u, p);
            float cx = (x0 + x1) / 2, alto = y1 - y0, w = x1 - x0 - 4 * u;
            final int GRIS = fundido ? 0xe6ffffff : Lienzo.GRIS, AZUL = fundido ? 0xffffffff : Lienzo.AZUL;
            if (sv == null) return;
            int dm = sv.navDestM >= 0 ? sv.navDestM : sv.rutaFaltaM; String dl = sv.navDestM >= 0 ? sv.navLlega : sv.rutaLlega;
            boolean hayDest = dm >= 0, haySeg = sv.metrosGiro() >= 0 && sv.kmh >= 8 && sv.metrosGiro() * 3.6 / sv.kmh < 100;
            if (hayDest) {
                texto(c, metros(dm), cx, y0 + alto * 0.3f, alto * 0.24f, TINTA, true, Paint.Align.CENTER, w);
                texto(c, dl.isEmpty() ? "al destino" : "llegamos " + dl, cx, y0 + alto * 0.5f, alto * 0.12f, GRIS, false, Paint.Align.CENTER, w);
            }
            if (haySeg) texto(c, "giro en " + Math.round(sv.metrosGiro() * 3.6 / sv.kmh) + " s", cx, y0 + alto * (hayDest ? 0.8f : 0.55f), alto * 0.15f, AZUL, true, Paint.Align.CENTER, w);
            if (!hayDest && !haySeg && !sv.navDir.isEmpty() && System.currentTimeMillis() - sv.navCuando < 120000) texto(c, "En ruta", cx, y0 + alto * 0.55f, alto * 0.16f, GRIS, true, Paint.Align.CENTER, w);
        }
        private void ovalo(Canvas c, float cx, float cy, float rx, float ry) { gr.set(cx - rx, cy - ry, cx + rx, cy + ry); c.drawOval(gr, p); }
        private void tri(Canvas c, float ax, float ay, float bx, float by, float cx, float cy) { gp.rewind(); gp.moveTo(ax, ay); gp.lineTo(bx, by); gp.lineTo(cx, cy); gp.close(); c.drawPath(gp, p); }
        // modo: 0 duerme, 1 despierta, 2 canta. borde: la y del borde donde apoya las manos. Las medidas del gato van en "s".
        // ponytail: en el carro la boca y el baile van a un pulso fijo; usar la letra y el pulso de la canción cuando el servicio los exponga
        private void gato(Canvas c, float cx, float cy, float s, long ms, int modo, float borde, int tinta) {
            final int N = 0xfff28c28, O = 0xffd96f14, C = 0xffffe3bd, T = 0xff3a2212, ROSA = 0xffec7f86;
            float t = (ms % 3600000L) / 1000f;
            boolean duerme = modo == 0, canta = modo == 2;
            float golpe = canta ? (float) Math.abs(Math.sin(t * Math.PI * 104 / 60)) : 0, k = canta && t % 4 > 1.2f && t % 4 < 2.2f ? 1 : 0;
            float cola = (duerme ? 0.08f : canta ? 0.4f : 0.25f) * (float) Math.sin(t * (canta ? 5.4f : duerme ? 0.6f : 1.3f));
            float qy = cy + s * (canta ? -0.1f * golpe : 0.04f * (float) Math.sin(t * 1.6f));
            c.save(); c.translate(cx, qy); c.rotate((float) Math.toDegrees(canta ? 0.07 * Math.sin(t * 3.4) : 0.025 * Math.sin(t * 0.9))); c.scale(s, s);
            p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
            for (int pasada = 0; pasada < 2; pasada++) {                 // la silueta: primero de sombra (una capa, para que no se oscurezca donde se cruza) y luego de color
                if (pasada == 0) { c.saveLayerAlpha(-2.4f, -1.4f, 2.6f, 2.8f, 51); c.translate(0.06f, 0.08f); } else c.save();
                p.setColor(pasada == 0 ? 0xff000000 : N);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(0.42f); gp.rewind(); gp.moveTo(0.7f, 1.5f); gp.cubicTo(1.5f, 1.4f, 1.55f + cola, 0.5f, 1.2f + cola, 0.05f); c.drawPath(gp, p);
                p.setStyle(Paint.Style.FILL); ovalo(c, 0, 1.25f, 1.08f, 1f); ovalo(c, 0, 0, 0.86f, 0.7f);
                for (int l = -1; l <= 1; l += 2) {
                    tri(c, l * 0.78f, -0.28f, l * 0.66f, -1f, l * 0.18f, -0.58f);
                    gp.rewind(); gp.moveTo(l * 0.72f, -0.05f); gp.lineTo(l * 1.08f, 0.12f); gp.lineTo(l * 0.8f, 0.2f); gp.lineTo(l * 1.04f, 0.42f); gp.lineTo(l * 0.66f, 0.45f); gp.close(); c.drawPath(gp, p);
                }
                c.restore();
            }
            p.setColor(C); ovalo(c, 1.2f + cola, 0.08f, 0.2f, 0.2f); ovalo(c, 0, 1.2f, 0.6f, 0.7f);
            p.setColor(0xfff7b8a0); for (int l = -1; l <= 1; l += 2) tri(c, l * 0.66f, -0.34f, l * 0.62f, -0.8f, l * 0.34f, -0.54f);
            p.setStyle(Paint.Style.STROKE); p.setColor(O); p.setStrokeWidth(0.09f);
            for (float x = -0.2f; x <= 0.21f; x += 0.2f) c.drawLine(x, -0.62f, x * 0.8f, -(0.36f - Math.abs(x) * 0.3f), p);
            p.setStyle(Paint.Style.FILL); p.setColor(C); ovalo(c, 0, 0.26f, 0.4f, 0.28f);
            p.setColor(ROSA); tri(c, -0.09f, 0.12f, 0.09f, 0.12f, 0, 0.23f);
            if (canta) { p.setColor(0xff5a1e22); ovalo(c, 0, 0.37f, 0.13f, 0.04f + 0.13f * golpe); p.setColor(ROSA); ovalo(c, 0, 0.4f + 0.08f * golpe, 0.08f, 0.05f * golpe); }
            else { p.setStyle(Paint.Style.STROKE); p.setColor(T); p.setStrokeWidth(0.04f); gp.rewind(); gp.moveTo(0, 0.23f); gp.lineTo(0, 0.3f); gp.moveTo(-0.14f, 0.3f); gp.quadTo(-0.07f, 0.4f, 0, 0.3f); gp.quadTo(0.07f, 0.4f, 0.14f, 0.3f); c.drawPath(gp, p); }
            p.setStyle(Paint.Style.STROKE); p.setColor(0xd9ffffff); p.setStrokeWidth(0.025f);
            for (int l = -1; l <= 1; l += 2) { c.drawLine(l * 0.34f, 0.236f, l * 0.98f, 0.08f, p); c.drawLine(l * 0.34f, 0.292f, l * 0.98f, 0.36f, p); }
            float abre = (t % 6.7f > 6.56f ? 0.12f : 1) * (!canta && t % 23 > 20.5f ? 0.45f : 1), mx = canta ? 0 : 0.05f * Math.max(-1, Math.min(1, (float) Math.sin(t * 0.45f) * 3));
            boolean feliz = canta && (golpe > 0.75f || k > 0);
            for (int l = -1; l <= 1; l += 2) {                           // los ojos verdes; dormida o cantando duro, cerrados
                float ex = l * 0.34f + mx;
                if (duerme || feliz) {
                    float ey = duerme ? -0.16f : -0.02f;
                    p.setStyle(Paint.Style.STROKE); p.setColor(T); p.setStrokeWidth(0.06f); gr.set(ex - 0.13f, ey - 0.13f, ex + 0.13f, ey + 0.13f); c.drawArc(gr, duerme ? 27 : 207, 126, false, p);
                    continue;
                }
                p.setStyle(Paint.Style.FILL); p.setColor(0xff35b85f); gr.set(ex - 0.12f, -0.1f - 0.2f * abre, ex + 0.12f, -0.1f + 0.2f * abre); c.drawRoundRect(gr, 0.12f, 0.12f, p);
                p.setColor(0xff12301c); gr.set(ex - 0.04f, -0.1f - 0.15f * abre, ex + 0.04f, -0.1f + 0.15f * abre); c.drawRoundRect(gr, 0.04f, 0.04f, p);
                if (abre > 0.5f) { p.setColor(0xffffffff); ovalo(c, ex + 0.05f, -0.2f, 0.04f, 0.04f); }
            }
            c.restore();
            // las manos (no se ladean): en el borde, o en el micrófono; en la nota larga, las dos
            p.setStrokeCap(Paint.Cap.ROUND);
            float hx = 0.38f * (1 - k), hy = 0.63f + 0.05f * k, bx = 0.82f * (1 - k), by = 1.32f;
            if (canta) {
                p.setStyle(Paint.Style.STROKE); p.setColor(0xff2c303e); p.setStrokeWidth(s * 0.14f); c.drawLine(cx + bx * s, qy + by * s, cx + (hx + (bx - hx) * 0.18f) * s, qy + (hy + (by - hy) * 0.18f) * s, p);
                p.setStyle(Paint.Style.FILL); p.setColor(0xffced4e2); c.drawCircle(cx + hx * s, qy + hy * s, s * 0.17f, p);
            }
            for (int l = -1; l <= 1; l += 2) {
                float x, y;
                if (!canta) { x = cx + l * s * 0.74f; y = borde - s * 0.13f; }
                else if (l > 0) { x = cx + (0.72f - 0.57f * k) * s; y = qy + (1.14f - 0.08f * k) * s; }
                else { float ay = 0.5f - 0.32f * golpe; x = cx + (-1.02f + 0.87f * k) * s; y = qy + (ay + (1 - ay) * k) * s; }
                p.setStyle(Paint.Style.FILL); p.setColor(O); ovalo(c, x, y, s * 0.31f, s * 0.26f); p.setColor(C); ovalo(c, x, y, s * 0.27f, s * 0.22f);
                p.setStyle(Paint.Style.STROKE); p.setColor(O); p.setStrokeWidth(s * 0.035f); c.drawLine(x - 0.09f * s, y - 0.02f * s, x - 0.09f * s, y + 0.14f * s, p); c.drawLine(x + 0.09f * s, y - 0.02f * s, x + 0.09f * s, y + 0.14f * s, p);
            }
            p.setStyle(Paint.Style.FILL);
            if (duerme) for (int i = 0; i < 3; i++) {                    // las zetas
                float q = (t * 0.28f + i / 3f) % 1;
                tp.setTypeface(Typeface.DEFAULT_BOLD); tp.setTextAlign(Paint.Align.CENTER); tp.setColor(tinta); tp.setAlpha((int) (255 * Math.sin(q * Math.PI))); tp.setTextSize(s * (0.3f + 0.3f * q));
                c.drawText("z", cx + s * (0.75f + 0.5f * q), cy - s * (0.7f + q), tp); tp.setAlpha(255);
            }
        }

        // dos ojos cápsula como los de Cubi: parpadean cada 5 s y con música se mecen
        private void cara(Canvas c, float cx, float cy, float em, int color, boolean musica, long t) {
            float fase = (t % 5000) / 5000f, cierre = fase > 0.93f ? 1 - Math.abs(fase - 0.96f) / 0.03f : 0;   // 0 abierto, 1 cerrado
            float w = 0.37f * em, hh = 0.67f * em * (1 - 0.88f * Math.max(0, cierre)), sep = 0.34f * em;
            float sube = musica ? (float) Math.sin(t / 1000.0 * Math.PI * 4) * 0.035f * em : 0;
            p.setStyle(Paint.Style.FILL);
            for (int lado = -1; lado <= 1; lado += 2) {
                float x = cx + lado * (sep + w) / 2, y = cy + sube * (musica ? lado * 0.4f + 1 : 1);
                p.setColor(0x30000000 | color);   // el resplandor
                r.set(x - w * 0.62f, y - hh / 2 - w * 0.12f, x + w * 0.62f, y + hh / 2 + w * 0.12f); c.drawRoundRect(r, 0.26f * em, 0.26f * em, p);
                p.setColor(0xff000000 | color);
                r.set(x - w / 2, y - hh / 2, x + w / 2, y + hh / 2); c.drawRoundRect(r, Math.min(0.2f * em, hh / 2), Math.min(0.2f * em, hh / 2), p);
            }
        }

        // La flecha del giro, como las de Waze (igual que en Mapi): trazo blanco grueso con la punta rellena y la vía que
        // no se toma en tenue. Las medidas van en S (el radio de la flecha). Los dibujos de un lado se hacen hacia la
        // derecha y para la izquierda se voltean. forma: 0-2 giro por ángulo, 3 U, 4 glorieta (num: la salida),
        // 5 salida, 6 bifurcación, 7 incorporarse, 8 mantenerse, 9 entrar a la vía rápida, 10 salir de la glorieta,
        // 11 arrancar, 12 destino, 13 ferry.
        private final Path tenue = new Path(), relleno = new Path(), lleno = new Path();
        private void flecha(Canvas c, float x, float y, float S, String dir, int forma, int ang, int num) {
            flecha.rewind(); tenue.rewind(); relleno.rewind(); lleno.rewind(); lleno.setFillType(Path.FillType.EVEN_ODD);
            int sg = dir.equals("maps_izq") ? -1 : 1; boolean recto = dir.equals("maps_recto");
            if (recto && forma != 4 && forma < 10) forma = 0;
            if (forma <= 2 && !recto && ang == 0) ang = sg * 90;            // sin ángulo (un giro viejo): 90 al lado que diga
            boolean espejo = sg < 0 && (forma == 3 || (forma >= 5 && forma <= 9) || (forma == 12 && !recto));
            String nro = null;
            switch (forma) {
                case 3:   // en U: sube, da la vuelta por arriba y baja
                    flecha.moveTo(-.5f * S, S); flecha.lineTo(-.5f * S, -.3f * S);
                    r.set(-.5f * S, -.85f * S, .6f * S, .25f * S); flecha.arcTo(r, 180, 180); flecha.lineTo(.6f * S, .15f * S); cabeza(.6f * S, .15f * S, 0, 1, S); break;
                case 4: {   // glorieta: se entra por abajo y se da la vuelta contra el reloj hasta la salida; el número va adentro
                    float R = .42f * S, oy = -.05f * S; int a = ang >= 180 ? -150 : ang;
                    tenue.addCircle(0, oy, R, Path.Direction.CW);
                    flecha.moveTo(0, S); flecha.lineTo(0, oy + R); r.set(-R, oy - R, R, oy + R); flecha.arcTo(r, 90, -(180 - a));
                    float dx = (float) Math.sin(Math.toRadians(a)), dy = (float) -Math.cos(Math.toRadians(a)), bx = dx * (R + .15f * S), by = oy + dy * (R + .15f * S);
                    flecha.lineTo(bx, by); cabeza(bx, by, dx, dy, S);
                    if (num > 0) nro = String.valueOf(num);
                    break;
                }
                case 5: giroW(40, S, true); break;
                case 6: {
                    float dx = .574f, dy = -.819f;   // 35°
                    tenue.moveTo(0, .3f * S); tenue.lineTo(-dx * .85f * S, .3f * S + dy * .85f * S);
                    flecha.moveTo(0, S); flecha.lineTo(0, .3f * S); flecha.lineTo(dx * .6f * S, .3f * S + dy * .6f * S); cabeza(dx * .6f * S, .3f * S + dy * .6f * S, dx, dy, S); break;
                }
                case 7:
                    tenue.moveTo(0, S); tenue.lineTo(0, -.9f * S);
                    flecha.moveTo(-.7f * S, S); flecha.quadTo(-.7f * S, .2f * S, 0, .05f * S); flecha.lineTo(0, -.35f * S); cabeza(0, -.35f * S, 0, -1, S); break;
                case 8:
                    tenue.moveTo(-.15f * S, .35f * S); tenue.lineTo(-.15f * S, -.95f * S);
                    flecha.moveTo(-.15f * S, S); flecha.lineTo(-.15f * S, .4f * S); flecha.cubicTo(-.15f * S, .1f * S, .3f * S, .15f * S, .3f * S, -.15f * S); flecha.lineTo(.3f * S, -.3f * S);
                    cabeza(.3f * S, -.3f * S, 0, -1, S); break;
                case 9:
                    tenue.moveTo(.4f * S, S); tenue.lineTo(.4f * S, -.95f * S);
                    flecha.moveTo(-.4f * S, S); flecha.lineTo(-.4f * S, .45f * S); flecha.cubicTo(-.4f * S, .05f * S, .4f * S, .15f * S, .4f * S, -.2f * S); flecha.lineTo(.4f * S, -.3f * S);
                    cabeza(.4f * S, -.3f * S, 0, -1, S); break;
                case 10: {
                    float R = .42f * S, oy = .15f * S; r.set(-R, oy - R, R, oy + R);
                    tenue.arcTo(r, -90, -180, true);
                    flecha.arcTo(r, 10, -90, true); flecha.lineTo(0, -.4f * S); cabeza(0, -.4f * S, 0, -1, S); break;
                }
                case 11:
                    lleno.addCircle(0, .72f * S, .17f * S, Path.Direction.CW);
                    flecha.moveTo(0, .5f * S); flecha.lineTo(0, -.35f * S); cabeza(0, -.35f * S, 0, -1, S); break;
                case 12:
                    if (recto) pin(0, -.35f * S, .36f * S);
                    else { flecha.moveTo(-.3f * S, S); flecha.lineTo(-.3f * S, -.35f * S); cabeza(-.3f * S, -.35f * S, 0, -1, S); pin(.45f * S, -.1f * S, .24f * S); }
                    break;
                case 13:
                    lleno.moveTo(-.62f * S, .05f * S); lleno.lineTo(.62f * S, .05f * S); lleno.lineTo(.42f * S, .42f * S); lleno.lineTo(-.42f * S, .42f * S); lleno.close();
                    lleno.addRect(-.28f * S, -.38f * S, .2f * S, -.02f * S, Path.Direction.CW);
                    for (int i = 0; i < 4; i++) { float wx = (-.62f + i * .42f) * S; tenue.moveTo(wx, .68f * S); tenue.quadTo(wx + .1f * S, .58f * S, wx + .21f * S, .68f * S); tenue.quadTo(wx + .31f * S, .78f * S, wx + .42f * S, .68f * S); }
                    break;
                default:
                    if (ang == 0) { flecha.moveTo(0, S); flecha.lineTo(0, -.35f * S); cabeza(0, -.35f * S, 0, -1, S); }
                    else giroW(ang, S, false);
            }
            c.save(); c.translate(x, y); if (espejo) c.scale(-1, 1);
            p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.BUTT); p.setStrokeJoin(Paint.Join.ROUND);
            if (!tenue.isEmpty()) { p.setStrokeWidth(S * .22f); p.setColor(0x47ffffff); c.drawPath(tenue, p); }
            p.setColor(0xffffffff); p.setStrokeWidth(S * .26f); c.drawPath(flecha, p);
            p.setStrokeWidth(S * .08f); c.drawPath(relleno, p);                     // la punta con las esquinas redondas
            p.setStyle(Paint.Style.FILL); c.drawPath(relleno, p); c.drawPath(lleno, p);
            c.restore();
            if (nro != null) texto(c, nro, x, y - .05f * S + .17f * S, .46f * S, 0xffffffff, true, Paint.Align.CENTER, S);
        }
        private void cabeza(float bx, float by, float dx, float dy, float S) {   // la punta rellena: un triángulo desde la base del trazo
            float h = .5f * S, w = .4f * S;
            relleno.moveTo(bx + dx * h, by + dy * h); relleno.lineTo(bx - dy * w, by + dx * w); relleno.lineTo(bx + dy * w, by - dx * w); relleno.close();
        }
        private void giroW(float a, float S, boolean salida) {   // giro por ángulo (0 derecho, 90 derecha, 135 cerrado); salida: la vía sigue derecho en tenue
            float dx = (float) Math.sin(Math.toRadians(a)), dy = (float) -Math.cos(Math.toRadians(a));
            boolean cerr = Math.abs(a) > 100;   // cerrado: el tallo más a un lado y más alto, para que la vuelta no lo cruce
            float ox = -dx * (cerr ? .75f : .45f) * S, py = (cerr ? -.65f : -.2f) * S, L = (cerr ? .95f : .72f) * S, bx = ox + dx * L, by = py + dy * L;
            flecha.moveTo(ox, S); flecha.lineTo(ox, py); flecha.lineTo(bx, by); cabeza(bx, by, dx, dy, S);
            if (salida) { tenue.moveTo(ox, py + .2f * S); tenue.lineTo(ox, -S); }
        }
        private void pin(float px, float py, float pr) {   // el destino: un pin con su hueco
            r.set(px - pr, py - pr, px + pr, py + pr); lleno.arcTo(r, 150, 240, true); lleno.lineTo(px, py + 2.1f * pr); lleno.close();
            lleno.addCircle(px, py, pr * .42f, Path.Direction.CW);
        }

        // las calles que bajó el celular (en metros desde el centro, de a 3 m), giradas para que el rumbo quede hacia arriba
        private final Path[] zonasP = {new Path(), new Path(), new Path()};   // agua, parques y ríos
        private CubiService.MapaCarro datosDe;
        private final android.graphics.Matrix inclina = new android.graphics.Matrix();
        private final Paint pd = new Paint();
        private float rumboS = Float.NaN, degrY, degrH;
        // El mapa, inclinado como en un navegador: lo de adelante se aleja y se angosta. El carro es la flecha de abajo y
        // el mapa gira con él. Entre una posición del GPS y la siguiente (llega una por segundo) se estima el avance con
        // la velocidad, y el giro se suaviza, para que se mueva parejo. Con Zelda (fundido) va translúcido y se desvanece
        // hacia arriba sobre el fondo.
        // En cada cuadro los trazos se pasan a puntos de pantalla (girados y centrados en el carro) y se recorta lo que
        // queda detrás del carro ANTES de inclinar: la inclinación no sabe qué hacer con lo de atrás y lo pintaba como cuñas.
        private float mcos, msin, mk, mpx, mpy, mlim;
        private float[] rutaM; private double[] rutaDe; private CubiService.MapaCarro rutaDatos;
        private void trazo(float[] v, Path q, boolean cerrado) {
            int n = v.length / 2;
            if (n < 2) return;
            boolean hay = false;                                         // ya hay un punto puesto en este pedazo
            float ax = 0, ay = 0; boolean ad = false;
            for (int i = 0, fin = cerrado ? n + 1 : n; i < fin; i++) {
                int j = (i % n) * 2;
                float sx = mk * (v[j] - mpx), sy = -mk * (v[j + 1] - mpy), x = sx * mcos - sy * msin + panX, y = sx * msin + sy * mcos + panY;
                boolean d = y <= mlim;
                if (i > 0 && d != ad) {                                  // cruza la línea de corte: el punto justo en la línea
                    float t = (mlim - ay) / (y - ay), ix = ax + (x - ax) * t;
                    if (hay) q.lineTo(ix, mlim); else { q.moveTo(ix, mlim); hay = true; }
                    if (!d && !cerrado) hay = false;                     // una línea que sale se corta ahí; una figura sigue por el borde
                }
                if (d && !(cerrado && i == n)) { if (hay) q.lineTo(x, y); else { q.moveTo(x, y); hay = true; } }
                ax = x; ay = y; ad = d;
            }
            if (cerrado && hay) q.close();
        }
        // El camino hasta el próximo giro cuando no hay destino escrito en la app. Google no entrega su ruta, pero sí dice a
        // cuántos metros se gira y hacia qué lado: se busca la calle por la que va el carro (la más cercana que vaya en su
        // rumbo), se sigue esa distancia y se dobla por la calle que sale hacia ese lado. lado: -1 izquierda, 1 derecha, 0 no gira.
        // Todo en metros (x al este, y al norte), como las líneas del mapa.
        // ponytail: empate ingenuo por cercanía y rumbo; en glorietas o calles paralelas pegadas puede elegir mal. Si molesta,
        // pedir la ruta entera a OSRM con el destino (ya existe: pestaña Mapa).
        private float[] giroM; private long giroDe, giroBueno; private CubiService.MapaCarro giroDatos;
        static float[] hastaGiro(float[][] ls, byte[] cl, float px, float py, double ra, float metros, int lado) {
            // sin distancia (metros < 0): el primer cruce hacia ese lado en 400 m; si no hay, lo andado
            boolean sabe = metros >= 0; float ven = sabe ? 60 : 400;
            if (!sabe) metros = 0;
            float dx = (float) Math.sin(ra), dy = (float) Math.cos(ra), mejor = 35, qx = 0, qy = 0;
            int l = -1, i = 0, sg = 1;
            for (int m = 0; m < ls.length; m++) {                        // la calle por la que va
                if (cl[m] > 1) continue;
                float[] v = ls[m];
                for (int j = 2; j < v.length; j += 2) {
                    float ax = v[j - 2], ay = v[j - 1], vx = v[j] - ax, vy = v[j + 1] - ay, l2 = vx * vx + vy * vy;
                    if (l2 == 0) continue;
                    float co = (vx * dx + vy * dy) / (float) Math.sqrt(l2);
                    if (Math.abs(co) < 0.7f) continue;
                    float t = Math.max(0, Math.min(1, ((px - ax) * vx + (py - ay) * vy) / l2)), ex = ax + t * vx, ey = ay + t * vy;
                    float lejos = (float) Math.hypot(px - ex, py - ey);
                    if (lejos < mejor) { mejor = lejos; l = m; sg = co > 0 ? 1 : -1; i = co > 0 ? j / 2 : j / 2 - 1; qx = ex; qy = ey; }
                }
            }
            if (l < 0) return null;
            float[] pts = new float[800];
            pts[0] = qx; pts[1] = qy;
            int n = 1, nMet = -1, corta = -1, rl = 0, rj = 0, rg = 0;
            float rec = 0, nota = 1e9f;
            for (int pasos = 0; pasos < 250 && rec < metros + ven && n < 300; pasos++) {
                float[] v = ls[l];
                float ex = pts[2 * n - 2], ey = pts[2 * n - 1];
                if (i < 0 || i * 2 >= v.length) {                        // se acabó este tramo: sigue por el que va más derecho
                    int nl = -1, ni = 0, ns = 1; float mc = 0.3f;
                    for (int m = 0; m < ls.length; m++) {
                        if (m == l || cl[m] > 1) continue;
                        float[] o = ls[m];
                        for (int j = 0; j < o.length; j += 2) if (Math.abs(o[j] - ex) < 1.5f && Math.abs(o[j + 1] - ey) < 1.5f)
                            for (int g = -1; g <= 1; g += 2) {
                                int q = j + 2 * g;
                                if (q < 0 || q >= o.length) continue;
                                float wx = o[q] - o[j], wy = o[q + 1] - o[j + 1], wl = (float) Math.hypot(wx, wy);
                                if (wl > 0 && (wx * dx + wy * dy) / wl > mc) { mc = (wx * dx + wy * dy) / wl; nl = m; ni = q / 2; ns = g; }
                            }
                    }
                    if (nl < 0) break;
                    l = nl; i = ni; sg = ns; continue;
                }
                float nx = v[2 * i], ny = v[2 * i + 1], sl = (float) Math.hypot(nx - ex, ny - ey);
                if (sl > 0) { dx = (nx - ex) / sl; dy = (ny - ey) / sl; }
                rec += sl; pts[2 * n] = nx; pts[2 * n + 1] = ny; n++;
                if (nMet < 0 && rec >= metros) nMet = n;
                if (lado != 0 && Math.abs(rec - metros) <= ven)          // ¿sale de aquí una calle hacia el lado del giro?
                    for (int m = 0; m < ls.length; m++) {
                        if (m == l || cl[m] > 1) continue;
                        float[] o = ls[m];
                        for (int j = 0; j < o.length; j += 2) if (Math.abs(o[j] - nx) < 1.5f && Math.abs(o[j + 1] - ny) < 1.5f)
                            for (int g = -1; g <= 1; g += 2) {
                                int q = j + 2 * g;
                                if (q < 0 || q >= o.length) continue;
                                float wx = o[q] - o[j], wy = o[q + 1] - o[j + 1], wl = (float) Math.hypot(wx, wy);
                                if (wl == 0) continue;
                                float cruz = (dx * wy - dy * wx) / wl * -lado;   // > 0: sale hacia el lado pedido
                                float p = Math.abs(rec - metros) + (1 - cruz) * 40;
                                if (cruz > 0.5f && p < nota) { nota = p; corta = n; rl = m; rj = j; rg = g; }
                            }
                    }
                i += sg;
            }
            if (corta > 0) {                                             // dobla: 150 m por la calle del giro
                n = corta;
                float[] o = ls[rl]; float van = 0;
                for (int q = rj + 2 * rg; q >= 0 && q < o.length && van < 150 && n < 400; q += 2 * rg) {
                    van += (float) Math.hypot(o[q] - pts[2 * n - 2], o[q + 1] - pts[2 * n - 1]);
                    pts[2 * n] = o[q]; pts[2 * n + 1] = o[q + 1]; n++;
                }
            } else if (nMet > 0 && sabe) n = nMet;
            return n < 2 ? null : java.util.Arrays.copyOf(pts, n * 2);
        }
        // Los nombres de las calles: una vez por posición del GPS se eligen los 10 más cercanos de adelante (uno por nombre,
        // primero las avenidas) y se anota la calle por la que va (calleAhora). rotPos: los dos puntos del tramo, en metros.
        private String[] rotNom = new String[0]; private float[] rotPos = new float[0];
        private String[] sitNom = new String[0]; private float[] sitPos = new float[0]; private byte[] sitCl = new byte[0];
        private long rotDe; private CubiService.MapaCarro rotDatos; private String calleAhora = "";
        private void rotulos(CubiService.MapaCarro d, float px, float py, double ra) {
            java.util.HashMap<String, float[]> mejor = new java.util.HashMap<>();   // nombre -> {nota, ax, ay, bx, by}
            float dx = (float) Math.sin(ra), dy = (float) Math.cos(ra), cerca = 30;
            calleAhora = "";
            for (int m = 0; d.nombre != null && m < d.lineas.length && m < d.nombre.length; m++) {
                String nm = d.nombre[m];
                if (nm == null || nm.isEmpty() || d.clase[m] > 1) continue;
                float[] v = d.lineas[m];
                for (int j = 2; j < v.length; j += 2) {
                    float ax = v[j - 2], ay = v[j - 1], bx = v[j], by = v[j + 1], vx = bx - ax, vy = by - ay, l2 = vx * vx + vy * vy;
                    if (l2 < 100) continue;                           // pedacitos de menos de 10 m no
                    float largo = (float) Math.sqrt(l2), t = Math.max(0, Math.min(1, ((px - ax) * vx + (py - ay) * vy) / l2));
                    float lejos = (float) Math.hypot(px - ax - t * vx, py - ay - t * vy);
                    if (lejos < cerca && Math.abs(vx * dx + vy * dy) > 0.7f * largo) { cerca = lejos; calleAhora = nm; }
                    float mx = (ax + bx) / 2 - px, my = (ay + by) / 2 - py, ade = mx * dx + my * dy, lado = mx * dy - my * dx;
                    if (ade < -40 || ade > 450 || Math.abs(lado) > 280) continue;
                    float nota = (float) Math.hypot(mx, my) - (d.clase[m] == 1 ? 80 : 0) - Math.min(60, largo * 0.5f);
                    float[] o = mejor.get(nm);
                    if (o == null || nota < o[0]) mejor.put(nm, new float[]{nota, ax, ay, bx, by});
                }
            }
            mejor.remove(calleAhora);                                 // la suya va escrita abajo, no encima del carro
            java.util.ArrayList<java.util.Map.Entry<String, float[]>> l = new java.util.ArrayList<>(mejor.entrySet());
            java.util.Collections.sort(l, (a, b) -> Float.compare(a.getValue()[0], b.getValue()[0]));
            int n = Math.min(10, l.size());
            String[] nom = new String[n]; float[] pos = new float[n * 4];
            for (int i = 0; i < n; i++) { nom[i] = l.get(i).getKey(); System.arraycopy(l.get(i).getValue(), 1, pos, 4 * i, 4); }
            rotNom = nom; rotPos = pos;
            // Los sitios de adelante, hasta 8: primero ciudades y pueblos, luego sitios de interés y por último barrios;
            // y de cada grupo los más cercanos.
            java.util.ArrayList<float[]> cand = new java.util.ArrayList<>();      // {nota, cuál}
            float viaM = 1e9f; String via = "";
            for (int i = 0; d.sitios != null && 2 * i + 1 < d.sitios.length; i++) {
                float mx = d.sitios[2 * i] - px, my = d.sitios[2 * i + 1] - py, ade = mx * dx + my * dy, lado = mx * dy - my * dx;
                if (ade < -40 || ade > 650 || Math.abs(lado) > 380) continue;
                int sc0 = d.sitioCl[i];
                if (sc0 >= 9 && ade > 20 && ade < 700 && Math.abs(lado) < 45 && ade < viaM) { viaM = ade; via = (sc0 == 9 ? "Peaje" : "Cámara de velocidad") + " en " + metros(ade); }
                cand.add(new float[]{(sc0 >= 9 ? -2000 : sc0 == 6 ? 0 : sc0 == 8 ? 500 : 1100) + (float) Math.hypot(mx, my), i});
            }
            java.util.Collections.sort(cand, (x, y) -> Float.compare(x[0], y[0]));
            int ns = Math.min(8, cand.size());
            String[] sn = new String[ns]; float[] sp = new float[ns * 2]; byte[] sc = new byte[ns];
            for (int i = 0; i < ns; i++) { int j = (int) cand.get(i)[1]; sn[i] = d.sitioNom[j]; sp[2 * i] = d.sitios[2 * j]; sp[2 * i + 1] = d.sitios[2 * j + 1]; sc[i] = d.sitioCl[j]; }
            sitNom = sn; sitPos = sp; sitCl = sc; avisoVia = via;
        }
        private void mapa(Canvas c, CubiService s, float x0, float y0, float x1, float y1, float u) {
            CubiService.MapaCarro d = s.carroDatos;
            float w = x1 - x0, h = y1 - y0, cx = x0 + w / 2, cy = y0 + (sinCaja ? corte - y0 : h) * 0.66f, k = w / 400f;
            float rumbo = s.mapaRumbo;
            if (Float.isNaN(rumboS)) rumboS = rumbo;
            rumboS = (rumboS + (((rumbo - rumboS + 540) % 360) - 180) * 0.12f + 360) % 360;
            float dt = Math.max(0, Math.min(1.5f, (System.currentTimeMillis() - s.mapaCuando) / 1000f));
            double ra = Math.toRadians(rumbo), kx = 111320 * Math.cos(Math.toRadians(d.lat0));
            // un rectángulo del suelo (ancho a, b hacia adelante, e hacia atrás) se pinta como trapecio: angosto y alto lo lejano
            float a = w * 0.6f, b = h * 1.7f, e = h * 0.3f;
            if (System.currentTimeMillis() - panCuando > 10000) { panX *= 0.8f; panY *= 0.8f; if (Math.abs(panX) + Math.abs(panY) < 2) panX = panY = 0; zoom += (1 - zoom) * 0.2f; if (Math.abs(zoom - 1) < 0.01f) zoom = 1; }   // vuelve solo al carro y a su tamaño (un pellizco sin querer lo dejaba perdido)
            mk = k * zoom; mlim = e; mcos = (float) Math.cos(Math.toRadians(-rumboS)); msin = (float) Math.sin(Math.toRadians(-rumboS));
            mpx = (float) ((s.posLon - d.lon0) * kx + Math.sin(ra) * s.mapaVel * dt); mpy = (float) ((s.posLat - d.lat0) * 111320 + Math.cos(ra) * s.mapaVel * dt);
            for (Path q : calles) q.rewind();
            for (Path q : zonasP) q.rewind();
            for (int i = 0; i < d.lineas.length; i++) {
                int cl = d.clase[i];
                trazo(d.lineas[i], cl <= 2 ? calles[cl] : zonasP[Math.min(2, cl - 3)], cl == 3 || cl == 4);
            }
            // la ruta propia (la del destino escrito en la app), en metros desde el mismo punto que el mapa
            double[] rla = s.rutaLat, rlo = s.rutaLon;
            if (rla == null || rlo == null) rutaM = null;
            else if (rla != rutaDe || d != rutaDatos || rutaM == null) {
                rutaDe = rla; rutaDatos = d; rutaM = new float[Math.min(rla.length, rlo.length) * 2];
                for (int i = 0; i * 2 < rutaM.length; i++) { rutaM[2 * i] = (float) ((rlo[i] - d.lon0) * kx); rutaM[2 * i + 1] = (float) ((rla[i] - d.lat0) * 111320); }
            }
            if (rotDe != s.mapaCuando || rotDatos != d) { rotDe = s.mapaCuando; rotDatos = d; rotulos(d, (float) ((s.posLon - d.lon0) * kx), (float) ((s.posLat - d.lat0) * 111320), ra); }
            if (rutaM != null) trazo(rutaM, calles[2], false);
            else {                                                       // sin destino propio: el tramo hasta el próximo giro
                // mientras haya flecha hay caminito (los mismos 2 min). Si Maps no dio la distancia: derecho 300 m, o el
                // primer cruce hacia el lado del giro
                boolean nav = s.navDir.startsWith("maps_") && System.currentTimeMillis() - s.navCuando < 120000;
                if (!nav) { giroM = null; s.giroEstado = ""; }
                else if (giroDe != s.mapaCuando || giroDatos != d) {     // una vez por posición del GPS
                    giroDe = s.mapaCuando; giroDatos = d;
                    int lado = s.navDir.equals("maps_izq") ? -1 : s.navDir.equals("maps_der") ? 1 : 0;
                    float[] g = hastaGiro(d.lineas, d.clase, (float) ((s.posLon - d.lon0) * kx), (float) ((s.posLat - d.lat0) * 111320), ra,
                            s.navMetros >= 0 ? (float) s.navMetros : lado == 0 ? 300 : -1, lado);
                    // si en una posición no se logra (el GPS brinca, o va cruzando una esquina), se deja el anterior 10 s
                    if (g != null) { giroM = g; giroBueno = giroDe; } else if (giroDe - giroBueno > 10000) giroM = null;
                    s.giroEstado = g == null ? "Caminito: no encuentro en el mapa la calle por la que vas." : s.navMetros < 0 ? "Caminito: Maps no dio la distancia; marco el primer cruce." : "Caminito: dibujado.";
                }
                if (giroM != null) trazo(giroM, calles[2], false);
            }
            final float lx = x0 - mapaExt;                               // el borde izquierdo de lo que se pinta (por detrás de Zelda)
            if (fundido) { c.saveLayer(lx, y0, x1, y1, null); if (!sinCaja) { p.setStyle(Paint.Style.FILL); p.setColor(VELO); c.drawRect(x0, y0, x1, y1, p); } } else c.save();
            c.save(); c.translate(cx, cy);
            inclina.setPolyToPoly(new float[]{-a, -b, a, -b, a, e, -a, e}, 0, new float[]{-a * 0.42f, -h * 0.74f, a * 0.42f, -h * 0.74f, a * 1.35f, h * 0.24f, -a * 1.35f, h * 0.24f}, 0, 4);
            c.concat(inclina);
            p.setStyle(Paint.Style.FILL);
            p.setColor(fundido ? 0x662a62c8 : 0xff1d3a66); c.drawPath(zonasP[0], p);
            p.setColor(fundido ? 0x6648b46c : 0xff16382c); c.drawPath(zonasP[1], p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
            p.setColor(fundido ? 0x882a62c8 : 0xff1d3a66); p.setStrokeWidth(8 * k); c.drawPath(zonasP[2], p);
            // fundido: calles blancas translúcidas, que se leen sobre cualquier color de fondo
            p.setColor(fundido ? 0x55ffffff : 0xff26344f); p.setStrokeWidth(6 * k); c.drawPath(calles[0], p);
            p.setColor(fundido ? 0x80ffffff : 0xff34466a); p.setStrokeWidth(10 * k); c.drawPath(calles[1], p);
            // la ruta: azul con borde blanco
            p.setColor(0xffffffff); p.setStrokeWidth(11 * k); c.drawPath(calles[2], p);
            p.setColor(0xff2f7bff); p.setStrokeWidth(7 * k); c.drawPath(calles[2], p);
            tp.setTypeface(Typeface.DEFAULT_BOLD); tp.setTextSize(8.5f * k); tp.setTextAlign(Paint.Align.CENTER); tp.setColor(0xf2ffffff);
            tp.setShadowLayer(3 * k, 0, 0, 0xff05070c);
            for (int i = 0; i < rotNom.length; i++) {
                float ax = mk * (rotPos[4 * i] - mpx), ay = -mk * (rotPos[4 * i + 1] - mpy), bx = mk * (rotPos[4 * i + 2] - mpx), by = -mk * (rotPos[4 * i + 3] - mpy);
                float xm = (ax + bx) / 2, ym = (ay + by) / 2, qx = xm * mcos - ym * msin + panX, qy = xm * msin + ym * mcos + panY;   // el centro del tramo, ya girado
                if (qy > mlim || qy < -b * 0.72f || Math.abs(qx) > a) continue;   // muy lejos quedan diminutos
                if (Math.hypot(qx - panX, qy - panY) < 42 * k) continue;          // debajo del carrito
                if (!sinCaja && !s.navDir.isEmpty() && System.currentTimeMillis() - s.navCuando < 120000) {   // detrás de la tarjeta del giro
                    float[] pt = {qx, qy}; inclina.mapPoints(pt);
                    float kk = (sinCaja ? corte - y0 : h) < 62 * u ? 0.72f : 1f;
                    if (pt[0] + cx < x0 + 82 * u * kk && pt[1] + cy < y0 + 34 * u * kk) continue;
                }
                float vx = (bx - ax) * mcos - (by - ay) * msin, vy = (bx - ax) * msin + (by - ay) * mcos, vl = (float) Math.hypot(vx, vy);
                if (vl == 0) continue;
                if (vx < 0) { vx = -vx; vy = -vy; }                   // siempre de izquierda a derecha: nunca queda de cabeza
                float medio = tp.measureText(rotNom[i]) / 2 + 4 * k;
                gp.rewind(); gp.moveTo(qx - vx / vl * medio, qy - vy / vl * medio); gp.lineTo(qx + vx / vl * medio, qy + vy / vl * medio);
                c.drawTextOnPath(rotNom[i], gp, 0, 3 * k, tp);
            }
            for (int i = 0; i < sitNom.length; i++) {                    // los sitios: un punto y su nombre encima
                float sx = mk * (sitPos[2 * i] - mpx), sy = -mk * (sitPos[2 * i + 1] - mpy), qx = sx * mcos - sy * msin + panX, qy = sx * msin + sy * mcos + panY;
                if (qy > mlim || qy < -b * 0.8f || Math.abs(qx) > a || Math.hypot(qx - panX, qy - panY) < 42 * k) continue;
                int col = sitCl[i] == 9 ? 0xffffc93d : sitCl[i] == 10 ? 0xffff6b5e : sitCl[i] == 8 ? 0xffffe2a0 : 0xffffffff;   // peaje amarillo, cámara roja
                p.setStyle(Paint.Style.FILL); p.setColor(col); c.drawCircle(qx, qy, (sitCl[i] >= 9 ? 4.2f : 2.4f) * k, p);
                tp.setColor(col); tp.setTextSize((sitCl[i] == 6 ? 12 : 9.5f) * k);
                c.drawText(sitNom[i], qx, qy - 5 * k, tp);
            }
            tp.clearShadowLayer(); tp.setTextAlign(Paint.Align.LEFT);
            c.restore(); p.setStyle(Paint.Style.FILL);
            // el carro: una flecha (corrida con el mapa, pasada por la misma inclinación)
            if (panX != 0 || panY != 0) { float[] pt = {panX, panY}; inclina.mapPoints(pt); cx += pt[0]; cy += pt[1]; }
            // un carrito visto desde arriba, mirando hacia adelante: sombra, carrocería blanca, vidrios y luces
            float cw = 3.7f * u, ch = 7 * u;
            p.setColor(0x40000000); c.drawCircle(cx, cy, 9.5f * u, p);
            p.setColor(0xff1b2230); gr.set(cx - cw - 0.9f * u, cy - ch * 0.62f, cx + cw + 0.9f * u, cy - ch * 0.3f); c.drawRoundRect(gr, u, u, p);   // las llantas de adelante
            gr.set(cx - cw - 0.9f * u, cy + ch * 0.34f, cx + cw + 0.9f * u, cy + ch * 0.66f); c.drawRoundRect(gr, u, u, p);                         // y las de atrás
            p.setColor(0xffffffff); gr.set(cx - cw, cy - ch, cx + cw, cy + ch); c.drawRoundRect(gr, cw * 0.7f, cw * 0.7f, p);
            p.setColor(0xff1b2230); gr.set(cx - cw * 0.74f, cy - ch * 0.5f, cx + cw * 0.74f, cy - ch * 0.12f); c.drawRoundRect(gr, cw * 0.3f, cw * 0.3f, p);   // el parabrisas
            gr.set(cx - cw * 0.68f, cy + ch * 0.44f, cx + cw * 0.68f, cy + ch * 0.7f); c.drawRoundRect(gr, cw * 0.25f, cw * 0.25f, p);                        // el vidrio de atrás
            p.setColor(fundido ? 0xfff28c28 : 0xff2f6fd0); gr.set(cx - cw * 0.62f, cy - ch * 0.02f, cx + cw * 0.62f, cy + ch * 0.36f); c.drawRoundRect(gr, cw * 0.25f, cw * 0.25f, p);   // el techo
            p.setColor(0xffffe27a); c.drawCircle(cx - cw * 0.6f, cy - ch * 0.88f, 0.8f * u, p); c.drawCircle(cx + cw * 0.6f, cy - ch * 0.88f, 0.8f * u, p);                             // las luces
            if (fundido) {                                               // se desvanece hacia arriba: se funde con el fondo
                if (degrY != y0 || degrH != h) {
                    degrY = y0; degrH = h;
                    pd.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN));
                    pd.setShader(new android.graphics.LinearGradient(0, y0, 0, y0 + h * 0.4f, 0x00000000, 0xff000000, android.graphics.Shader.TileMode.CLAMP));
                }
                c.drawRect(lx, y0, x1, y1, pd);
                if (sinCaja) {                                           // sin recuadro: también se desvanece hacia la izquierda y hacia abajo
                    if (degrX != lx || degrB != y1) {
                        degrX = lx; degrB = y1;
                        pdL.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN));
                        pdL.setShader(new android.graphics.LinearGradient(lx, 0, lx + 22 * u, 0, 0x00000000, 0xff000000, android.graphics.Shader.TileMode.CLAMP));
                        pdB.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN));
                        pdB.setShader(new android.graphics.LinearGradient(0, y1 - 8 * u, 0, y1, 0xff000000, 0x00000000, android.graphics.Shader.TileMode.CLAMP));
                    }
                    c.drawRect(lx, y0, x1, y1, pdL); c.drawRect(lx, y0, x1, y1, pdB);
                }
            }
            c.restore();
        }

        static String falta(CubiService s, boolean nav) {
            boolean deMaps = nav && s.navDestM >= 0;
            int m = deMaps ? s.navDestM : s.rutaFaltaM, min = deMaps ? -1 : s.rutaFaltaMin;
            if (m < 0) return "";
            String ll = deMaps ? s.navLlega : s.rutaLlega;
            return metros(m) + (min < 0 ? "" : "  ·  " + (min < 60 ? min + " min" : min / 60 + " h " + min % 60 + " min")) + (ll.isEmpty() ? " al destino" : "  ·  llegamos " + ll);
        }
        static String metros(double m) {
            if (m < 0) return "";
            if (m >= 1000) return String.format(Locale.US, "%.1f km", m / 1000).replace('.', ',');
            return (m >= 100 ? Math.round(m / 10) * 10 : Math.round(m)) + " m";
        }

        private void texto(Canvas c, String t, float x, float y, float tam, int color, boolean negrita, Paint.Align al, float cabe) {
            tp.setTextSize(tam); tp.setColor(color); tp.setTextAlign(al); tp.setTypeface(negrita ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            c.drawText(TextUtils.ellipsize(t, tp, Math.max(cabe, tam), TextUtils.TruncateAt.END).toString(), x, y, tp);
        }
    }
}
