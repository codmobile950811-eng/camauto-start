package com.thadinana.cam;

import android.content.Context;
import android.net.wifi.WifiManager;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

/** Answers the dashboard's "where is the camera?" question (UDP 8099), so no IP address has to be typed. */
final class Discovery {
    static final int PORT = 8099;
    private static final String ASK = "THADICAM?";

    private final Context app;
    private final int httpPort;
    private volatile boolean on;
    private volatile DatagramSocket socket;
    private WifiManager.MulticastLock lock;

    Discovery(Context app, int httpPort) {
        this.app = app;
        this.httpPort = httpPort;
    }

    void start() {
        on = true;
        try {                                          // lets broadcasts through with the screen off
            WifiManager wm = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
            lock = wm.createMulticastLock("thadinanacam:find");
            lock.acquire();
        } catch (Exception ignored) {}
        new Thread(this::run, "discovery").start();
    }

    private void run() {
        byte[] answer = ("THADICAM!" + httpPort).getBytes(StandardCharsets.US_ASCII);
        while (on) {
            try (DatagramSocket s = new DatagramSocket(null)) {
                s.setReuseAddress(true);
                s.bind(new InetSocketAddress(PORT));
                socket = s;
                if (!on) return;
                byte[] buf = new byte[64];
                while (on) {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    s.receive(p);
                    if (ASK.equals(new String(p.getData(), 0, p.getLength(), StandardCharsets.US_ASCII)))
                        s.send(new DatagramPacket(answer, answer.length, p.getSocketAddress()));
                }
            } catch (Exception e) {
                if (on) try { Thread.sleep(3000); } catch (InterruptedException ignored) { return; }
            }
        }
    }

    void stop() {
        on = false;
        DatagramSocket s = socket;
        if (s != null) s.close();
        try { if (lock != null && lock.isHeld()) lock.release(); } catch (Exception ignored) {}
    }
}
