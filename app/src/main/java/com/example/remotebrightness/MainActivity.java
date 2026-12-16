package com.example.remotebrightness;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.MotionEvent;
import android.view.View;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import org.json.JSONObject;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

public class MainActivity extends AppCompatActivity {

    public static final String PREFS_NAME = "remote_brightness_prefs";
    public static final String KEY_ROOM_CODE = "room_code";
    public static final String KEY_ENABLE_GPS = "enable_gps";
    public static final String KEY_INTERVAL_SEC = "interval_sec";
    public static final String KEY_SERVICE_RUNNING = "service_running";

    private static final int REQ_PERMISSIONS = 2001;
    private static final int REQ_BACKGROUND_LOCATION = 2002;

    private EditText etRoomCode;
    private Switch switchEnableGps;
    private Spinner spinnerInterval;
    private TextView tvTelemetry;
    private TextView tvPercent;
    private TextView tvStatus;
    private SeekBar seekBrightness;
    private WebView webMap;

    private SharedPreferences prefs;
    private OkHttpClient httpClient;
    private WebSocket monitorWebSocket;
    private Handler mainHandler;
    private boolean mapReady = false;

    private double lastLat = Double.NaN;
    private double lastLng = Double.NaN;

    private final int[] intervalOptionsSec = new int[]{10, 15, 30, 60};
    private final String[] intervalLabels = new String[]{
            "Every 10 sec",
            "Every 15 sec (Recommended)",
            "Every 30 sec",
            "Every 60 sec"
    };

    private final BroadcastReceiver localLocationReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            double lat = intent.getDoubleExtra(BrightnessReceiverService.EXTRA_LAT, Double.NaN);
            double lng = intent.getDoubleExtra(BrightnessReceiverService.EXTRA_LNG, Double.NaN);
            float spd = intent.getFloatExtra(BrightnessReceiverService.EXTRA_SPD, 0f);
            float acc = intent.getFloatExtra(BrightnessReceiverService.EXTRA_ACC, 0f);
            int bat = intent.getIntExtra(BrightnessReceiverService.EXTRA_BAT, -1);
            long ts = intent.getLongExtra(BrightnessReceiverService.EXTRA_TS, System.currentTimeMillis());
            if (!Double.isNaN(lat) && !Double.isNaN(lng)) {
                updateLiveLocationUi(lat, lng, spd, acc, bat, ts);
            }
        }
    };

    @SuppressLint({"SetJavaScriptEnabled", "ClickableViewAccessibility"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        mainHandler = new Handler(Looper.getMainLooper());
        httpClient = new OkHttpClient.Builder()
                .pingInterval(30, TimeUnit.SECONDS)
                .build();

        etRoomCode = findViewById(R.id.etRoomCode);
        switchEnableGps = findViewById(R.id.switchEnableGps);
        spinnerInterval = findViewById(R.id.spinnerInterval);
        tvTelemetry = findViewById(R.id.tvTelemetry);
        tvPercent = findViewById(R.id.tvPercent);
        tvStatus = findViewById(R.id.tvStatus);
        seekBrightness = findViewById(R.id.seekBrightness);
        webMap = findViewById(R.id.webMap);

        String savedCode = prefs.getString(KEY_ROOM_CODE, "");
        if (savedCode.isEmpty()) {
            savedCode = generateSecretCode();
            prefs.edit().putString(KEY_ROOM_CODE, savedCode).apply();
        }
        etRoomCode.setText(savedCode);

        boolean savedEnableGps = prefs.getBoolean(KEY_ENABLE_GPS, true);
        switchEnableGps.setChecked(savedEnableGps);
        switchEnableGps.setOnCheckedChangeListener((btn, checked) ->
                prefs.edit().putBoolean(KEY_ENABLE_GPS, checked).apply()
        );

        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this,
                android.R.layout.simple_spinner_item,
                intervalLabels
        );
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinnerInterval.setAdapter(adapter);

        int savedInterval = prefs.getInt(KEY_INTERVAL_SEC, 15);
        int selectedIdx = 1;
        for (int i = 0; i < intervalOptionsSec.length; i++) {
            if (intervalOptionsSec[i] == savedInterval) {
                selectedIdx = i;
                break;
            }
        }
        spinnerInterval.setSelection(selectedIdx);
        spinnerInterval.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                prefs.edit().putInt(KEY_INTERVAL_SEC, intervalOptionsSec[position]).apply();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });

        setupLiveMapWebView();

        Button btnCopyCode = findViewById(R.id.btnCopyCode);
        Button btnGenerateCode = findViewById(R.id.btnGenerateCode);
        Button btnGrantGps = findViewById(R.id.btnGrantGps);
        Button btnGrantBrightness = findViewById(R.id.btnGrantBrightness);
        Button btnStartService = findViewById(R.id.btnStartService);
        Button btnStopService = findViewById(R.id.btnStopService);
        Button btnPingNow = findViewById(R.id.btnPingNow);
        Button btnOpenMaps = findViewById(R.id.btnOpenMaps);

        btnCopyCode.setOnClickListener(v -> {
            String code = getValidRoomCode();
            if (code == null) return;
            ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText("Pairing Code", code));
                Toast.makeText(this, "Pairing code copied", Toast.LENGTH_SHORT).show();
            }
            connectMonitorWebSocket();
        });

        btnGenerateCode.setOnClickListener(v -> {
            String code = generateSecretCode();
            etRoomCode.setText(code);
            prefs.edit().putString(KEY_ROOM_CODE, code).apply();
            connectMonitorWebSocket();
        });

        btnGrantGps.setOnClickListener(v -> requestLocationPermissionsFlow());

        btnGrantBrightness.setOnClickListener(v -> {
            if (Settings.System.canWrite(this)) {
                Toast.makeText(this, "Brightness permission already granted", Toast.LENGTH_SHORT).show();
            } else {
                Intent intent = new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS);
                intent.setData(Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            }
        });

        btnStartService.setOnClickListener(v -> startTrackerFlow());

        btnStopService.setOnClickListener(v -> {
            stopService(new Intent(this, BrightnessReceiverService.class));
            tvStatus.setText("Status: Tracker service stopped");
        });

        btnPingNow.setOnClickListener(v -> sendCommandJson("{"cmd":"ping"}", "Requested live GPS ping..."));

        btnOpenMaps.setOnClickListener(v -> {
            if (Double.isNaN(lastLat) || Double.isNaN(lastLng)) {
                Toast.makeText(this, "No GPS fix received yet", Toast.LENGTH_SHORT).show();
                return;
            }
            String uri = String.format(Locale.US, "geo:%f,%f?q=%f,%f(Bike+Location)", lastLat, lastLng, lastLat, lastLng);
            Intent mapIntent = new Intent(Intent.ACTION_VIEW, Uri.parse(uri));
            startActivity(mapIntent);
        });

        seekBrightness.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                tvPercent.setText("Target Brightness: " + progress + "%");
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                sendBrightness(seekBar.getProgress());
            }
        });

        findViewById(R.id.btnPreset10).setOnClickListener(v -> setAndSendPreset(10));
        findViewById(R.id.btnPreset35).setOnClickListener(v -> setAndSendPreset(35));
        findViewById(R.id.btnPreset70).setOnClickListener(v -> setAndSendPreset(70));
        findViewById(R.id.btnPreset100).setOnClickListener(v -> setAndSendPreset(100));
    }

    @SuppressLint({"SetJavaScriptEnabled", "ClickableViewAccessibility"})
    private void setupLiveMapWebView() {
        WebSettings ws = webMap.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        webMap.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_DOWN || event.getAction() == MotionEvent.ACTION_MOVE) {
                v.getParent().requestDisallowInterceptTouchEvent(true);
            }
            return false;
        });

        webMap.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                mapReady = true;
                if (!Double.isNaN(lastLat) && !Double.isNaN(lastLng)) {
                    pushPinToMap(lastLat, lastLng, 15f);
                }
            }
        });

        String html = "<!DOCTYPE html><html><head>"
                + "<meta name='viewport' content='width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no'/>"
                + "<link rel='stylesheet' href='https://unpkg.com/leaflet@1.9.4/dist/leaflet.css'/>"
                + "<script src='https://unpkg.com/leaflet@1.9.4/dist/leaflet.js'></script>"
                + "<style>html,body,#map{height:100%;margin:0;padding:0;background:#0f172a;}</style>"
                + "</head><body><div id='map'></div><script>"
                + "var map = L.map('map').setView([20.5937, 78.9629], 5);"
                + "L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png',{maxZoom:19,attribution:'OSM'}).addTo(map);"
                + "var marker = null; var circle = null; var trail = L.polyline([], {color:'#38bdf8', weight:4}).addTo(map);"
                + "function updateBike(lat, lng, acc) {"
                + "  var pos = [lat, lng];"
                + "  if (!marker) {"
                + "    marker = L.marker(pos).addTo(map).bindPopup('Bike Location').openPopup();"
                + "    circle = L.circle(pos, {radius: acc, color:'#38bdf8', fillOpacity:0.15}).addTo(map);"
                + "    map.setView(pos, 16);"
                + "  } else {"
                + "    marker.setLatLng(pos);"
                + "    circle.setLatLng(pos); circle.setRadius(acc);"
                + "    map.panTo(pos);"
                + "  }"
                + "  trail.addLatLng(pos);"
                + "}"
                + "</script></body></html>";

        webMap.loadDataWithBaseURL("https://localhost/", html, "text/html", "UTF-8", null);
    }

    private void pushPinToMap(double lat, double lng, float acc) {
        if (!mapReady || webMap == null) return;
        String js = String.format(Locale.US, "if(typeof updateBike==='function'){updateBike(%f,%f,%f);}", lat, lng, acc);
        webMap.evaluateJavascript(js, null);
    }

    private void updateLiveLocationUi(double lat, double lng, float spd, float acc, int bat, long ts) {
        lastLat = lat;
        lastLng = lng;
        String timeStr = new SimpleDateFormat("hh:mm:ss a", Locale.getDefault()).format(new Date(ts));
        String batStr = (bat >= 0) ? (bat + "%") : "N/A";
        String info = String.format(
                Locale.US,
                "LIVE GPS FIX (%s)
Lat: %.6f  |  Lng: %.6f
Speed: %.1f km/h  |  Accuracy: ±%.0f m
Bike Phone Battery: %s",
                timeStr, lat, lng, spd, acc, batStr
        );
        tvTelemetry.setText(info);
        pushPinToMap(lat, lng, acc);
    }

    private void requestLocationPermissionsFlow() {
        boolean fineGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;

        if (!fineGranted) {
            ActivityCompat.requestPermissions(
                    this,
                    new String[]{
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                    },
                    REQ_PERMISSIONS
            );
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                && ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(
                    this,
                    "Select 'Allow all the time' so GPS works with the screen locked",
                    Toast.LENGTH_LONG
            ).show();
            ActivityCompat.requestPermissions(
                    this,
                    new String[]{Manifest.permission.ACCESS_BACKGROUND_LOCATION},
                    REQ_BACKGROUND_LOCATION
            );
        } else {
            Toast.makeText(this, "All GPS permissions already granted", Toast.LENGTH_SHORT).show();
        }
    }

    private void startTrackerFlow() {
        boolean wantGps = switchEnableGps.isChecked();
        boolean fineGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;

        if (wantGps && !fineGranted) {
            Toast.makeText(this, "Tap 'Grant GPS' first or turn off GPS switch", Toast.LENGTH_LONG).show();
            requestLocationPermissionsFlow();
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(
                    this,
                    new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    REQ_PERMISSIONS
            );
            return;
        }

        launchTrackerService();
    }

    private void launchTrackerService() {
        String code = getValidRoomCode();
        if (code == null) return;

        boolean wantGps = switchEnableGps.isChecked();
        int interval = intervalOptionsSec[spinnerInterval.getSelectedItemPosition()];

        prefs.edit()
                .putString(KEY_ROOM_CODE, code)
                .putBoolean(KEY_ENABLE_GPS, wantGps)
                .putInt(KEY_INTERVAL_SEC, interval)
                .apply();

        Intent serviceIntent = new Intent(this, BrightnessReceiverService.class);
        serviceIntent.putExtra(BrightnessReceiverService.EXTRA_ROOM_CODE, code);
        serviceIntent.putExtra(BrightnessReceiverService.EXTRA_ENABLE_GPS, wantGps);
        serviceIntent.putExtra(BrightnessReceiverService.EXTRA_INTERVAL_SEC, interval);
        ContextCompat.startForegroundService(this, serviceIntent);

        tvStatus.setText(wantGps
                ? "Status: Live GPS tracking active (" + interval + "s interval)"
                : "Status: Remote listener active (" + code + ")");
    }

    private void connectMonitorWebSocket() {
        String code = getValidRoomCode();
        if (code == null) return;

        if (monitorWebSocket != null) {
            monitorWebSocket.cancel();
            monitorWebSocket = null;
        }

        String wsUrl = "wss://ntfy.sh/" + code + "/ws";
        Request request = new Request.Builder().url(wsUrl).build();

        monitorWebSocket = httpClient.newWebSocket(request, new WebSocketListener() {
            @Override
            public void onMessage(@NonNull WebSocket ws, @NonNull String text) {
                try {
                    JSONObject envelope = new JSONObject(text);
                    if (!"message".equals(envelope.optString("event"))) return;
                    String body = envelope.optString("message", "").trim();
                    if (body.startsWith("{")) {
                        JSONObject cmdObj = new JSONObject(body);
                        if ("loc".equals(cmdObj.optString("cmd"))) {
                            double lat = cmdObj.optDouble("lat", Double.NaN);
                            double lng = cmdObj.optDouble("lng", Double.NaN);
                            float spd = (float) cmdObj.optDouble("spd", 0.0);
                            float acc = (float) cmdObj.optDouble("acc", 0.0);
                            int bat = cmdObj.optInt("bat", -1);
                            long ts = cmdObj.optLong("ts", System.currentTimeMillis());
                            if (!Double.isNaN(lat) && !Double.isNaN(lng)) {
                                runOnUiThread(() -> updateLiveLocationUi(lat, lng, spd, acc, bat, ts));
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        });
    }

    private void setAndSendPreset(int percent) {
        seekBrightness.setProgress(percent);
        sendBrightness(percent);
    }

    private void sendBrightness(int percent) {
        sendCommandJson("{"cmd":"bright","val":" + percent + "}", "Sent brightness " + percent + "%");
    }

    private void sendCommandJson(String jsonPayload, String successStatus) {
        String code = getValidRoomCode();
        if (code == null) return;

        tvStatus.setText("Status: Sending command...");

        RequestBody body = RequestBody.create(
                jsonPayload,
                MediaType.parse("text/plain; charset=utf-8")
        );

        Request request = new Request.Builder()
                .url("https://ntfy.sh/" + code)
                .post(body)
                .build();

        httpClient.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                runOnUiThread(() -> tvStatus.setText("Status: Send failed (" + e.getMessage() + ")"));
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) {
                boolean ok = response.isSuccessful();
                int httpCode = response.code();
                response.close();
                runOnUiThread(() -> tvStatus.setText(
                        ok ? "Status: " + successStatus : "Status: Error HTTP " + httpCode
                ));
            }
        });
    }

    private String getValidRoomCode() {
        String raw = etRoomCode.getText().toString().trim().replaceAll("[^a-zA-Z0-9_-]", "");
        if (raw.length() < 8) {
            Toast.makeText(this, "Use a pairing code with at least 8 characters", Toast.LENGTH_SHORT).show();
            return null;
        }
        etRoomCode.setText(raw);
        prefs.edit().putString(KEY_ROOM_CODE, raw).apply();
        return raw;
    }

    private String generateSecretCode() {
        return "vc-bright-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter(BrightnessReceiverService.ACTION_LOCATION_BROADCAST);
        ContextCompat.registerReceiver(this, localLocationReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
        connectMonitorWebSocket();
    }

    @Override
    protected void onStop() {
        super.onStop();
        try {
            unregisterReceiver(localLocationReceiver);
        } catch (Exception ignored) {
        }
        if (monitorWebSocket != null) {
            monitorWebSocket.close(1000, "UI paused");
            monitorWebSocket = null;
        }
    }

    @Override
    protected void onDestroy() {
        httpClient.dispatcher().executorService().shutdown();
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMISSIONS) {
            boolean fineGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                    == PackageManager.PERMISSION_GRANTED;
            if (fineGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    && ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                    != PackageManager.PERMISSION_GRANTED) {
                requestLocationPermissionsFlow();
            } else if (fineGranted) {
                Toast.makeText(this, "GPS permission granted", Toast.LENGTH_SHORT).show();
            }
        } else if (requestCode == REQ_BACKGROUND_LOCATION) {
            Toast.makeText(this, "Background location setup complete", Toast.LENGTH_SHORT).show();
        }
    }
}
