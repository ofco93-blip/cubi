package com.cubi.puente;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.os.Bundle;
import android.widget.TextView;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.UUID;

// Puente: el PC se conecta a 127.0.0.1:35000 (por adb forward) y cada conexión se une
// al adaptador ELM327 vinculado (nombre con "Vlink" u "OBD", o el extra "mac") por Bluetooth clásico (SPP).
// No interpreta nada: solo pasa bytes. Lo que se le manda al carro lo decide el script del PC.
public class Puente extends Activity {
    static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    TextView t;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        t = new TextView(this); t.setTextSize(18); t.setPadding(40, 80, 40, 40);
        setContentView(t);
        if (checkSelfPermission("android.permission.BLUETOOTH_CONNECT") != 0)
            requestPermissions(new String[]{"android.permission.BLUETOOTH_CONNECT"}, 1);
        String mac = getIntent().getStringExtra("mac");
        new Thread(() -> servidor(mac)).start();
    }

    void log(String s) { runOnUiThread(() -> t.setText(s + "\n" + t.getText())); }

    BluetoothDevice adaptador(String mac) {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (mac != null) return a.getRemoteDevice(mac);
        for (BluetoothDevice d : a.getBondedDevices()) {
            String n = d.getName() == null ? "" : d.getName().toUpperCase();
            if (n.contains("VLINK") || n.contains("OBD") || n.contains("VGATE")) return d;
        }
        return null;
    }

    void servidor(String mac) {
        try (ServerSocket ss = new ServerSocket(35000, 1, InetAddress.getByName("127.0.0.1"))) {
            log("Esperando al PC en el puerto 35000");
            while (true) {
                try (Socket pc = ss.accept()) {
                    BluetoothDevice d = adaptador(mac);
                    if (d == null) { log("No hay adaptador vinculado (Vlink/OBD)"); continue; }
                    log("PC conectado; abriendo " + d.getName());
                    try { BluetoothAdapter.getDefaultAdapter().cancelDiscovery(); } catch (Exception ignored) {}  // pide BLUETOOTH_SCAN; no hace falta
                    try (BluetoothSocket bt = d.createRfcommSocketToServiceRecord(SPP)) {
                        bt.connect();
                        log("Conectado a " + d.getName());
                        Thread ida = copia(pc.getInputStream(), bt.getOutputStream());
                        copia(bt.getInputStream(), pc.getOutputStream()).join();
                        ida.interrupt();
                    }
                    log("Conexión cerrada");
                } catch (Exception e) { log("Error: " + e.getMessage()); }
            }
        } catch (Exception e) { log("Error del servidor: " + e.getMessage()); }
    }

    Thread copia(InputStream in, OutputStream out) {
        Thread h = new Thread(() -> {
            byte[] buf = new byte[1024]; int n;
            try { while ((n = in.read(buf)) > 0) { out.write(buf, 0, n); out.flush(); } } catch (Exception ignored) {}
            try { in.close(); } catch (Exception ignored) {}
            try { out.close(); } catch (Exception ignored) {}
        });
        h.start(); return h;
    }
}
