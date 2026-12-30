package com.thadinana.cam;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.PowerManager;
import android.provider.Settings;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;

public class MainActivity extends Activity {

    private static final int REQ_PERM = 11;

    private static boolean userStopped = false;      // reset when the process restarts
    private SharedPreferences prefs;
    private TextView tvStatus, tvAddr, tvAuto;
    private Button btn;
    private final Handler h = new Handler(Looper.getMainLooper());

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            refresh();
            h.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences("cam", MODE_PRIVATE);
        Watchdog.installCrashHandler(this);
        if (Build.VERSION.SDK_INT >= 27) {             // come up even if the screen is off or locked
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        buildUi();
        if (!StreamService.running && !userStopped) {
            if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                    && (Build.VERSION.SDK_INT >= 29
                    || checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED)) {
                startStream();
            } else {
                onToggle();                               // asks for the permissions once
            }
        }
    }

    private TextView label(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextColor(Color.parseColor("#9fe7ff"));
        v.setTextSize(14);
        v.setPadding(0, 24, 0, 6);
        return v;
    }

    private void buildUi() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.parseColor("#07111e"));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(40, 60, 40, 60);
        sv.addView(root);

        TextView title = new TextView(this);
        title.setText("ThadiNaNaCam");
        title.setTextColor(Color.WHITE);
        title.setTextSize(26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("Drone camera: stream + REC + photo (controlled from dashboard)");
        sub.setTextColor(Color.parseColor("#7aa9c9"));
        sub.setTextSize(13);
        root.addView(sub);

        root.addView(label("Camera settings are changed from the dashboard."));

        btn = new Button(this);
        btn.setTextSize(18);
        btn.setOnClickListener(v -> onToggle());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 160);
        lp.topMargin = 50;
        root.addView(btn, lp);

        tvStatus = new TextView(this);
        tvStatus.setTextColor(Color.WHITE);
        tvStatus.setTextSize(16);
        tvStatus.setGravity(Gravity.START);
        tvStatus.setPadding(0, 40, 0, 10);
        root.addView(tvStatus);

        tvAddr = new TextView(this);
        tvAddr.setTextColor(Color.parseColor("#4ee88a"));
        tvAddr.setTextSize(15);
        tvAddr.setTextIsSelectable(true);
        root.addView(tvAddr);

        tvAuto = label("");
        root.addView(tvAuto);
        Button overlayBtn = new Button(this);
        overlayBtn.setText("1. Allow display over other apps");
        overlayBtn.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= 23) openSettings(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        });
        root.addView(overlayBtn);
        Button batteryBtn = new Button(this);
        batteryBtn.setText("2. Disable battery optimisation");
        batteryBtn.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= 23) openSettings(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        });
        root.addView(batteryBtn);
        TextView help = new TextView(this);
        help.setText("\nConnect this phone to the dashboard phone's hotspot. The dashboard finds it by itself.\n"
                + "Tip: set Battery -> 'Unrestricted' for this app so Android never stops it.");
        help.setTextColor(Color.parseColor("#7aa9c9"));
        help.setTextSize(12);
        root.addView(help);

        setContentView(sv);
        refresh();
    }

    private void openSettings(Intent i) {
        try { startActivity(i); }
        catch (Exception e) { startActivity(new Intent(Settings.ACTION_SETTINGS)); }
    }

    private String autoStartState() {
        if (Build.VERSION.SDK_INT < 23) return "Auto-start ready";
        boolean overlay = Build.VERSION.SDK_INT < 29 || Settings.canDrawOverlays(this);
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        return "Auto-start / auto-restart:\n"
                + "  Display over other apps: " + (overlay ? "OK" : "NOT ALLOWED (will not auto-open)") + "\n"
                + "  Battery unrestricted: " + (pm.isIgnoringBatteryOptimizations(getPackageName()) ? "OK" : "NO");
    }

    private void onToggle() {
        if (StreamService.running) {
            userStopped = true;
            prefs.edit().putBoolean("want", false).putBoolean("recWant", false).apply();
            Watchdog.cancel(this);
            stopService(new Intent(this, StreamService.class));
            h.postDelayed(this::refresh, 300);
            return;
        }
        boolean needStore = Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED;
        if (needStore || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            if (needStore) {
                requestPermissions(new String[]{Manifest.permission.CAMERA,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_PERM);
            } else if (Build.VERSION.SDK_INT >= 33) {
                requestPermissions(new String[]{Manifest.permission.CAMERA,
                        "android.permission.POST_NOTIFICATIONS"}, REQ_PERM);
            } else {
                requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_PERM);
            }
            return;
        }
        startStream();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == REQ_PERM && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startStream();
        }
    }

    private void startStream() {
        userStopped = false;
        Intent i = new Intent(this, StreamService.class);
        i.putExtra("port", 8080);
        androidx.core.content.ContextCompat.startForegroundService(this, i);
        h.postDelayed(this::refresh, 500);
    }

    private void refresh() {
        boolean on = StreamService.running;
        btn.setText(on ? "STOP STREAMING" : "START STREAMING");
        btn.setBackgroundColor(Color.parseColor(on ? "#b3261e" : "#1565c0"));
        btn.setTextColor(Color.WHITE);
        tvStatus.setText(on
                ? (StreamService.recForUi ? "REC  |  " : "") + "STREAMING   |   viewers: " + StreamService.rtcViewers()
                + "   |   frames: " + StreamService.framesSent
                : "Stopped");
        tvAddr.setText(addresses());
        tvAuto.setText(autoStartState());
    }

    private String addresses() {
        StringBuilder sb = new StringBuilder();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        String ip = a.getHostAddress();
                        sb.append("http://").append(ip).append(":8080/").append("   (").append(ni.getName()).append(")\n");
                    }
                }
            }
        } catch (Exception ignored) {}
        if (sb.length() == 0) sb.append("No network address found (check WiFi)");
        return sb.toString();
    }

    @Override
    protected void onResume() {
        super.onResume();
        h.post(ticker);
    }

    @Override
    protected void onPause() {
        super.onPause();
        h.removeCallbacks(ticker);
    }
}
