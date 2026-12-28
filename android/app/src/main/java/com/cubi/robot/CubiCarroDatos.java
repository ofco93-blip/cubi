package com.cubi.robot;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.car.app.CarContext;
import androidx.car.app.CarToast;
import androidx.car.app.Session;
import androidx.car.app.hardware.CarHardwareManager;
import androidx.car.app.hardware.common.CarValue;
import androidx.car.app.hardware.info.CarInfo;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;

import java.util.Arrays;
import java.util.concurrent.Executor;

// ENSAYO (rama prueba-obd): le pregunta al carro, por la vía oficial de Android Auto, la batería y la autonomía, y con
// eso y el GPS saca el consumo, la autonomía dinámica y la carga (las cuentas van en CubiEnergia).
// El puerto OBD del Ora 5 no entrega nada (probado), así que esta es la fuente. Solo LEE; nada toca el carro.
// Es la misma pantalla del carro (CubiCarro) con este agregado encima, para no tocar ese archivo.
// ponytail: muestra el resultado en un aviso y lo deja en las preferencias y en un registro; cuando se apruebe cómo
// se ve, esto se integra en CubiCarro y se dibuja en la pantalla.
public class CubiCarroDatos extends CubiCarro {
    static final String TAG = "CubiDatos";
    static final String P_FUEL = "com.google.android.gms.permission.CAR_FUEL";
    static final String P_SPEED = "com.google.android.gms.permission.CAR_SPEED", P_MILEAGE = "com.google.android.gms.permission.CAR_MILEAGE";

    static final CubiEnergia cuentas = new CubiEnergia();   // el promedio vive mientras viva la app y se guarda en las preferencias
    static boolean cargado, pedido, avisoCarga;
    static String crudo = "";
    static Location antes;
    static LocationListener gps;

    @NonNull @Override public Session onCreateSession() {
        final Session s = super.onCreateSession();
        s.getLifecycle().addObserver(new DefaultLifecycleObserver() {
            // cada conexión con el carro es un viaje nuevo y hay que volver a pedirle los datos
            @Override public void onCreate(@NonNull LifecycleOwner o) {
                try { empezar(s.getCarContext()); } catch (Throwable e) { Log.w(TAG, "no se pudo empezar", e); }
            }
            @Override public void onStart(@NonNull LifecycleOwner o) {
                final CarContext cc = s.getCarContext();
                new Handler(Looper.getMainLooper()).postDelayed(() -> avisar(cc), 6000);   // da tiempo a que el carro conteste
            }
            // ¿la cámara de reversa le quita la pantalla a Android Auto? si esto se dispara al meter R, Gigi puede ponerse en modo reversa
            @Override public void onResume(@NonNull LifecycleOwner o) { registrar(s.getCarContext(), "PANTALLA vuelve"); }
            @Override public void onPause(@NonNull LifecycleOwner o) { registrar(s.getCarContext(), "PANTALLA se va"); }
            @Override public void onStop(@NonNull LifecycleOwner o) { registrar(s.getCarContext(), "PANTALLA oculta"); }
            @Override public void onDestroy(@NonNull LifecycleOwner o) {
                CubiGoogle.fin(s.getCarContext(), "terminó la sesión de Android Auto");
                try { if (gps != null) ((LocationManager) s.getCarContext().getSystemService(Context.LOCATION_SERVICE)).removeUpdates(gps); } catch (Throwable e) { }
                gps = null; antes = null;
            }
        });
        return s;
    }

    static void empezar(CarContext cc) {
        SharedPreferences p = cc.getSharedPreferences("cubi", 0);
        if (!cargado) {
            cargado = true;
            cuentas.promKWh = p.getFloat("energia_prom_kwh", 0); cuentas.promKm = p.getFloat("energia_prom_km", 0);
            cuentas.capacidad = p.getFloat("energia_capacidad", 58.3f); cuentas.semilla = p.getFloat("energia_semilla", 14f);
            registrar(cc, "AUTOPRUEBA " + CubiEnergia.autoprueba());
            registrar(cc, "AUTOPRUEBA HISTORIAL " + CubiHistorial.autoprueba() + " | SUGERIDOS " + CubiSugeridos.autoprueba() + " | PEAJES " + CubiPeajes.autoprueba() + " | GOOGLE " + CubiGoogleApis.autoprueba());
            registrar(cc, "AUTOPRUEBA UBICACION " + IrActivity.autoprueba() + " | SPOTIFY " + SpotifyApi.autoprueba());
        }
        cuentas.viajeKWh = 0; cuentas.viajeKm = 0; cuentas.energia = Double.NaN; cuentas.cargando = false; cuentas.kw = Double.NaN;
        crudo = ""; avisoCarga = false;
        try { CubiHistorialDisco.conectar(cc); } catch (Throwable e) { Log.w(TAG, "historial", e); }   // la primera lectura de esta conexión decide si hubo una carga que no se vio
        CubiHistorialDisco.llenarHuecosAparte(cc);         // lo que el rastreador vio mientras el celular no estaba con el carro
        registrar(cc, "CONEXION nivel=" + cc.getCarAppApiLevel());
        if (cc.getCarAppApiLevel() < 3) { registrar(cc, "Android Auto muy viejo para dar datos del carro"); return; }
        registrar(cc, "PERMISOS bateria=" + dado(cc, P_FUEL) + " velocidad=" + dado(cc, P_SPEED) + " kilometraje=" + dado(cc, P_MILEAGE) + " ubicacion=" + dado(cc, Manifest.permission.ACCESS_FINE_LOCATION));
        final boolean fuel = dado(cc, P_FUEL);
        if (fuel) oir(cc);
        oirTodo(cc);                                       // la caja negra: todo lo demás que el carro quiera decir
        java.util.ArrayList<String> faltan = new java.util.ArrayList<>();
        for (String q : new String[]{P_FUEL, P_SPEED, P_MILEAGE}) if (!dado(cc, q)) faltan.add(q);
        if (faltan.isEmpty() || pedido) return;            // se pide una sola vez por arranque
        pedido = true;
        // los permisos se conceden en el celular (con el carro quieto): salen como "Información del vehículo" y velocidad
        cc.requestPermissions(faltan, (dados, negados) -> {
            if (!fuel && dados.contains(P_FUEL)) oir(cc);
            if (dados.contains(P_SPEED)) oirVelocidad(cc);
            if (dados.contains(P_MILEAGE)) oirKm(cc);
            registrar(cc, "PERMISOS dados: " + dados + " sin aceptar: " + negados);
        });
    }

    static boolean dado(CarContext cc, String permiso) { return ContextCompat.checkSelfPermission(cc, permiso) == PackageManager.PERMISSION_GRANTED; }
    static void falla(CarContext cc, String que, Throwable e) { registrar(cc, que + ": error " + e.getClass().getSimpleName() + " " + e.getMessage()); }

    // Una línea por tema ("clave") como mucho cada "ms", y solo si cambió: los sensores hablan decenas de veces por segundo.
    interface Txt { String t(); }
    static final java.util.HashMap<String, Long> cuando = new java.util.HashMap<>();
    static final java.util.HashMap<String, String> dicho = new java.util.HashMap<>();
    static void cada(Context cc, String clave, long ms, Txt x) { cada(cc, clave, ms, x, true); }
    static void cadaCrudo(Context cc, String clave, long ms, Txt x) { cada(cc, clave, ms, x, false); }   // sin borrar decimales: no son coordenadas
    static synchronized void cada(Context cc, String clave, long ms, Txt x, boolean limpiar) {
        long t = System.currentTimeMillis(); Long a = cuando.get(clave);
        if (a != null && t - a < ms) return;
        String linea = x.t();
        if (linea.equals(dicho.get(clave))) return;
        cuando.put(clave, t); dicho.put(clave, linea); registrar(cc, clave + " " + linea, limpiar);
    }

    // LA CAJA NEGRA: se le pide al carro todo lo que Android Auto sabe entregar y se anota tal cual llegue (o por qué no
    // llegó: "sin dato, estado N"), para revisar después qué sirve. Solo LEE; nada toca el carro.
    // Android Auto no entrega códigos de falla (eso es del puerto OBD, que en este carro está cerrado).
    // La ubicación del carro se anota sin coordenadas (solo si llega y con qué precisión).
    static void oirTodo(CarContext cc) {
        synchronized (CubiCarroDatos.class) { cuando.clear(); dicho.clear(); }
        Executor ex = ContextCompat.getMainExecutor(cc);
        CarHardwareManager hw = cc.getCarService(CarHardwareManager.class);
        CarInfo info = hw.getCarInfo();
        try { registrar(cc, "ANFITRION " + cc.getHostInfo()); } catch (Throwable e) { }
        try { info.fetchModel(ex, m -> registrar(cc, "MODELO marca=" + v(m.getManufacturer()) + " modelo=" + v(m.getName()) + " año=" + v(m.getYear()))); } catch (Throwable e) { falla(cc, "Modelo", e); }
        try { info.fetchEnergyProfile(ex, q -> registrar(cc, "TIPO_ENERGIA conectores=" + v(q.getEvConnectorTypes()) + " combustibles=" + v(q.getFuelTypes()))); } catch (Throwable e) { falla(cc, "Tipo de energía", e); }
        try { info.fetchExteriorDimensions(ex, d -> registrar(cc, "MEDIDAS " + v0(d.getExteriorDimensions()))); } catch (Throwable e) { falla(cc, "Medidas", e); }
        try { info.addTollListener(ex, t -> cada(cc, "PEAJE", 0, () -> "tarjeta=" + v(t.getCardState()))); } catch (Throwable e) { falla(cc, "Peaje", e); }
        if (dado(cc, P_SPEED)) oirVelocidad(cc); else registrar(cc, "VELOCIDAD sin permiso CAR_SPEED (se pide al conectar)");
        if (dado(cc, P_MILEAGE)) oirKm(cc);
        try {
            androidx.car.app.hardware.info.CarSensors sn = hw.getCarSensors(); int r = androidx.car.app.hardware.info.CarSensors.UPDATE_RATE_NORMAL;
            try { sn.addCompassListener(r, ex, b -> cada(cc, "BRUJULA", 30000, () -> v3(b.getOrientations()))); } catch (Throwable e) { falla(cc, "Brújula", e); }
            try { sn.addAccelerometerListener(r, ex, a -> {
                mover(cc, a.getForces()); cadaCrudo(cc, "ACELEROMETRO", 2000, () -> v(a.getForces()));
                // el modo noche lo decide el carro (luces o sensor de luz): se anota cada vez que cambia
                cada(cc, "MODO_NOCHE", 0, () -> String.valueOf(cc.isDarkMode()));
            }); } catch (Throwable e) { falla(cc, "Acelerómetro", e); }
            try { sn.addGyroscopeListener(r, ex, g -> cadaCrudo(cc, "GIROSCOPIO", 2000, () -> v(g.getRotations()))); } catch (Throwable e) { falla(cc, "Giroscopio", e); }
            if (dado(cc, Manifest.permission.ACCESS_FINE_LOCATION))
                try { sn.addCarHardwareLocationListener(r, ex, l -> cada(cc, "UBICACION_CARRO", 60000, () -> {
                    CarValue<Location> c = l.getLocation();
                    return c != null && c.getStatus() == CarValue.STATUS_SUCCESS && c.getValue() != null ? ubic(c.getValue()) : v(c);
                })); } catch (Throwable e) { falla(cc, "Ubicación del carro", e); }
        } catch (Throwable e) { falla(cc, "Sensores", e); }
    }
    // sin coordenadas: precisión, velocidad (m/s), rumbo (grados, reemplaza la brújula) y altura (m, para pendientes)
    static String ubic(Location u) {
        if (u.hasSpeed()) velocidad(u.getSpeed(), "ubicacion_carro");
        return "llega, precision_m=" + Math.round(u.getAccuracy())
                + " velocidad_m_s=" + (u.hasSpeed() ? String.format(java.util.Locale.US, "%.1f", u.getSpeed()) : "no")
                + " rumbo=" + (u.hasBearing() ? Math.round(u.getBearing()) : "no")
                + " altura_m=" + (u.hasAltitude() ? String.format(java.util.Locale.US, "%.1f", u.getAltitude()) : "no");
    }
    // la mejor velocidad que se tenga (carro, ubicación del carro o GPS del celular), para saber si está quieto
    static volatile float velMs = -1; static volatile long velHora;
    static void velocidad(float ms, String de) { velMs = ms; velHora = System.currentTimeMillis(); }
    static float kmhCarro() { return velMs >= 0 && System.currentTimeMillis() - velHora < 5000 ? velMs * 3.6f : -1; }   // -1: no hay dato fresco
    static boolean quieto() { return velMs >= 0 && velMs < 0.5f && System.currentTimeMillis() - velHora < 30000; }
    static String estado(CarValue<?> c) { if (c == null) return "nada"; int s = c.getStatus(); return s == 1 ? "SUCCESS" : s == 2 ? "UNIMPLEMENTED" : s == 3 ? "UNAVAILABLE" : s == 0 ? "UNKNOWN" : String.valueOf(s); }

    // El acelerómetro del carro, para el líquido de la pila: lo de lado y lo de frente, sin la parte fija (la inclinación
    // con que quedó puesto, que se va aprendiendo despacio).
    static volatile float lado, frente; static volatile long movido; private static float baseX = Float.NaN, baseY, baseZ;
    static void mover(Context cc, CarValue<java.util.List<Float>> f) {
        if (f == null || f.getStatus() != CarValue.STATUS_SUCCESS || f.getValue() == null || f.getValue().size() < 2) return;
        float x = f.getValue().get(0), y = f.getValue().get(1), z = f.getValue().size() > 2 ? f.getValue().get(2) : Float.NaN;
        if (Float.isNaN(baseX)) { baseX = x; baseY = y; baseZ = z; }
        baseX += (x - baseX) * 0.003f; baseY += (y - baseY) * 0.003f; if (!Float.isNaN(z)) baseZ += (z - baseZ) * 0.003f;
        lado = x - baseX; frente = y - baseY; movido = System.currentTimeMillis();
        reaccionar(cc, lado, frente, Float.isNaN(z) ? 0 : z - baseZ);
    }
    // Los gatitos reaccionan al manejo con el acelerómetro del CARRO (más fino que el del celular, que va suelto):
    // frenada fuerte -> frenón; curva fuerte -> mareo; bache -> susto. Mismo interruptor que el detector de baches.
    // ponytail: el carro lo manda unas 3 veces por segundo, así que un bache cortito se puede escapar; y los umbrales
    // (y el signo de la frenada) son de mesa: afinar con las líneas REACCION de la caja negra.
    static final float FRENADA = 4f, CURVA = 3.5f, GOLPE = 3.5f;   // m/s² sobre la base
    static void reaccionar(Context cc, float lado, float frente, float arriba) {
        long ya = System.currentTimeMillis();
        if (ya - CubiService.bacheDesde < 20000 || velMs < 3 || ya - velHora > 5000) return;   // una a la vez, y solo andando
        if (!cc.getSharedPreferences("cubi", 0).getBoolean("bacheDetector", false)) return;
        String clip = frente < -FRENADA ? "frenon" : Math.abs(arriba) > GOLPE ? "susto" : Math.abs(lado) > CURVA ? "mareo" : null;
        if (clip == null) return;
        CubiService.bacheClip = clip; CubiService.bacheDesde = ya;
        registrar(cc, String.format(java.util.Locale.US, "REACCION %s lado=%.1f frente=%.1f arriba=%.1f a %.0f km/h", clip, lado, frente, arriba, velMs * 3.6f), false);
    }
    static void oirVelocidad(CarContext cc) {
        try {
            cc.getCarService(CarHardwareManager.class).getCarInfo().addSpeedListener(ContextCompat.getMainExecutor(cc),
                    n -> { Float r = valor(n.getRawSpeedMetersPerSecond()); if (r != null) velocidad(r, "carro");
                        cada(cc, "VELOCIDAD", 5000, () -> "estado=" + estado(n.getRawSpeedMetersPerSecond()) + " real_m_s=" + v3(n.getRawSpeedMetersPerSecond()) + " tablero_m_s=" + v3(n.getDisplaySpeedMetersPerSecond()) + " unidad=" + v(n.getSpeedDisplayUnit())); });
            registrar(cc, "VELOCIDAD escuchando (permiso dado)");
        } catch (Throwable e) { falla(cc, "Velocidad", e); }
    }
    static void oirKm(CarContext cc) {
        try {
            cc.getCarService(CarHardwareManager.class).getCarInfo().addMileageListener(ContextCompat.getMainExecutor(cc),
                    n -> cada(cc, "KILOMETRAJE", 30000, () -> "unidad=" + v(n.getDistanceDisplayUnit())));   // odometro_m no: el Ora 5 manda ahí la autonomía
        } catch (Throwable e) { falla(cc, "Kilometraje", e); }
    }

    // el Ora 5 no manda el estado del cargador: si está quieto y la batería sube dos veces seguidas, está cargando.
    // La autonomía no cuenta (en un semáforo sube sola) y una sola subida tampoco (el frenado regenerativo la sube un punto).
    static Float batAntes, rangoAntes; static volatile boolean cargaInferida; static int subidas;
    static void inferirCarga(Context cc, Float bat, Float rango) {
        boolean sube = bat != null && batAntes != null && bat > batAntes;
        boolean baja = (bat != null && batAntes != null && bat < batAntes) || (rango != null && rangoAntes != null && rango < rangoAntes);
        if (sube && quieto() && ++subidas >= 2) { cargaInferida = true; cada(cc, "CARGA_INFERIDA", 0, () -> "cargando"); }
        else if (baja || !quieto()) { subidas = 0; cargaInferida = false; cada(cc, "CARGA_INFERIDA", 0, () -> "no"); }
        if (bat != null) batAntes = bat; if (rango != null) rangoAntes = rango;
    }

    static void oir(CarContext cc) {
        Executor ex = ContextCompat.getMainExecutor(cc);
        CarInfo info = cc.getCarService(CarHardwareManager.class).getCarInfo();
        try {
            info.addEnergyLevelListener(ex, n -> {
                String t = "ENERGIA bat=" + v(n.getBatteryPercent()) + " rango_m=" + v(n.getRangeRemainingMeters());   // energyIsLow no: en el Ora 5 viene pegado en true
                if (t.equals(crudo)) return;   // el carro repite el dato unas 3 veces por segundo: solo se atiende si cambió
                crudo = t;
                registrar(cc, t);
                Float bat = valor(n.getBatteryPercent()), rango = valor(n.getRangeRemainingMeters());
                inferirCarga(cc, bat, rango);
                if (bat == null) return;
                SharedPreferences p = cc.getSharedPreferences("cubi", 0);
                if (Double.isNaN(cuentas.energia)) {   // primera lectura de esta conexión: ¿cambió mientras Cubi no miraba?
                    float ultima = p.getFloat("energia_bat", -1);
                    if (ultima >= 0 && Math.abs(bat - ultima) >= 2) registrar(cc, "TRAMO SIN REGISTRO de " + ultima + " a " + bat + " %");
                }
                cuentas.lectura(System.currentTimeMillis(), bat, rango == null ? Double.NaN : rango / 1000.0);
                try { CubiHistorialDisco.lectura(cc, System.currentTimeMillis(), cuentas.energia / cuentas.capacidad * 100); } catch (Throwable e) { Log.w(TAG, "historial", e); }
                String linea = cuentas.linea();
                registrar(cc, "CUENTAS " + linea + " | viaje_km=" + cuentas.viajeKm + " viaje_kwh=" + cuentas.viajeKWh);
                // lo último que se supo del carro: lo leerán la app del celular y el robot
                p.edit().putFloat("energia_bat", bat).putLong("energia_hora", System.currentTimeMillis()).putString("energia_linea", linea)
                        .putBoolean("energia_cargando", cuentas.cargando)
                        .putFloat("energia_soc", (float) (cuentas.energia / cuentas.capacidad * 100)).putFloat("energia_rango", (float) cuentas.rangoCarro).putFloat("energia_kw", (float) cuentas.kw)
                        .putFloat("energia_prom_kwh", (float) cuentas.promKWh).putFloat("energia_prom_km", (float) cuentas.promKm).apply();
                if (!cuentas.cargando) avisoCarga = false;
                else if (!avisoCarga && !Double.isNaN(cuentas.kw)) { avisoCarga = true; avisar(cc); }   // ya se sabe a cuánto carga
            });
        } catch (Throwable e) { registrar(cc, "Batería: error " + e.getClass().getSimpleName()); }
        // ¿el carro dice si el cable de carga está puesto? (no todos lo contestan)
        try { info.addEvStatusListener(ex, c -> registrar(cc, "CARGADOR tapa_abierta=" + v(c.getEvChargePortOpen()) + " cable_puesto=" + v(c.getEvChargePortConnected()))); }
        catch (Throwable e) { registrar(cc, "Cargador: error " + e.getClass().getSimpleName()); }
        // los kilómetros salen del GPS: el kilometraje que manda este carro por Android Auto es basura
        if (ContextCompat.checkSelfPermission(cc, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            registrar(cc, "Sin permiso de GPS: no hay consumo, solo batería"); return;
        }
        try {
            LocationManager lm = (LocationManager) cc.getSystemService(Context.LOCATION_SERVICE);
            if (gps != null) lm.removeUpdates(gps);
            antes = null;
            gps = l -> {
                if (l.hasSpeed()) velocidad(l.getSpeed(), "gps");
                if (l.getAccuracy() > 30) return;
                boolean anda = l.hasSpeed() && l.getSpeed() >= 1f;   // parado, el GPS baila y sumaría metros falsos
                if (antes != null && anda) { float m = antes.distanceTo(l); cuentas.metros(m); try { CubiHistorialDisco.metros(cc, System.currentTimeMillis(), m, l.getLatitude(), l.getLongitude()); } catch (Throwable e) { } }
                else try { CubiHistorialDisco.tic(cc); } catch (Throwable e) { }
                if (antes == null || anda) antes = l;
            };
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2000, 0, gps, Looper.getMainLooper());
        } catch (Throwable e) { registrar(cc, "GPS: error " + e.getClass().getSimpleName()); }
    }

    // los números con 3 decimales (o sin decimales): el registro borra los de 4 o más pensando que son coordenadas
    static String v3(CarValue<?> c) { return c != null && c.getStatus() == CarValue.STATUS_SUCCESS && c.getValue() != null ? redondo(c.getValue(), "%.3f") : v(c); }
    static String v0(CarValue<?> c) { return c != null && c.getStatus() == CarValue.STATUS_SUCCESS && c.getValue() != null ? redondo(c.getValue(), "%.0f") : v(c); }
    static String redondo(Object o, String f) {
        if (o instanceof Number) return String.format(java.util.Locale.US, f, ((Number) o).doubleValue());
        if (o instanceof Object[]) o = java.util.Arrays.asList((Object[]) o);
        if (o instanceof java.util.List) { StringBuilder b = new StringBuilder("["); for (Object x : (java.util.List<?>) o) b.append(b.length() > 1 ? ", " : "").append(redondo(x, f)); return b.append("]").toString(); }
        return String.valueOf(o);
    }
    static Float valor(CarValue<Float> c) { return c != null && c.getStatus() == CarValue.STATUS_SUCCESS ? c.getValue() : null; }

    // el valor, o por qué no vino: UNIMPLEMENTED = el carro no lo tiene, UNAVAILABLE = no disponible ahora
    static String v(CarValue<?> c) {
        if (c == null) return "(nada)";
        int s = c.getStatus();
        if (s == CarValue.STATUS_SUCCESS) return String.valueOf(c.getValue());
        return "(sin dato: " + (s == CarValue.STATUS_UNIMPLEMENTED ? "UNIMPLEMENTED" : s == CarValue.STATUS_UNAVAILABLE ? "UNAVAILABLE" : s == CarValue.STATUS_UNKNOWN ? "UNKNOWN" : "estado " + s) + ")";
    }

    // Registro en el celular: Android/data/com.cubi.robot/files/datos_carro.txt (se lee después por cable).
    // Solo escribe cuando la línea cambia. Al llegar a 2 MB guarda ese como datos_carro_anterior.txt y sigue en uno nuevo.
    static String ultima = "";
    static void registrar(Context cc, String linea) { registrar(cc, linea, true); }
    static synchronized void registrar(Context cc, String linea, boolean limpiar) {
        // sin lugares ni coordenadas: lo que va entre “comillas” (nombres de sitios) y los números de latitud/longitud
        linea = linea.replaceAll("“[^”]*”", "el destino");
        if (limpiar) linea = linea.replaceAll("-?\\d{1,3}\\.\\d{4,}", "#");
        Log.i(TAG, linea);
        if (linea.equals(ultima)) return;
        ultima = linea;
        try {
            java.io.File f = new java.io.File(cc.getExternalFilesDir(null), "datos_carro.txt");
            if (f.length() > 2_000_000) {                   // lleno: el anterior queda aparte y se sigue en uno nuevo
                java.io.File viejo = new java.io.File(cc.getExternalFilesDir(null), "datos_carro_anterior.txt");
                viejo.delete(); f.renameTo(viejo);
            }
            String hora = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(new java.util.Date());
            try (java.io.FileWriter w = new java.io.FileWriter(f, true)) { w.write(hora + " " + linea + "\n"); }
        } catch (Throwable e) { Log.w(TAG, "registro", e); }
    }

    // el aviso solo deja dos renglones: va lo que importa; lo demás queda en el registro
    static void avisar(CarContext cc) {
        // La batería ya se dibuja en la pantalla (la pila con forma de gato de CubiCarro): el aviso emergente sobra.
        // Solo sale si el usuario escogió no mostrar la pila.
        if (cc.getSharedPreferences("cubi", 0).getInt("carroPila", 0) != 3) return;
        try { CarToast.makeText(cc, cuentas.linea(), CarToast.LENGTH_LONG).show(); } catch (Throwable e) { Log.w(TAG, "aviso", e); }
    }
}
