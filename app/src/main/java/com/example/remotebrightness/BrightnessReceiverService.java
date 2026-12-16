package com.example.remotebrightness;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.google.android.gms.location.FusedLocationProviderClient;
import com.google.android.gms.location.LocationCallback;
import com.google.android.gms.location.LocationRequest;
import com.google.android.gms.location.LocationResult;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.location.Priority;

import org.json.JSONObject;

import java.io.IOException;
import java.util.Locale;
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

public class BrightnessReceiverService extends Service {

    public static final String EXTRA_ROOM_CODE = "extra_room_code";
    public static final String EXTRA_ENABLE_GPS = "extra_enable_gps";
    public static final String EXTRA_INTERVAL_SEC = "extra_interval_sec";

    public static final String ACTION_LOCATION_BROADCAST = "com.example.remotebrightness.LOCATION_UPDATE";
    public static final String EXTRA_LAT = "lat";
    public static final String EXTRA_LNG = "lng";
    public static final String EXTRA_SPD = "spd";
    public static final String EXTRA_ACC = "acc";
    public static final String EXTRA_BAT = "bat";
    public static final String EXTRA_TS = "ts";

    private static final String CHANNEL_ID = "remote_tracker_channel";
    private static final int NOTIFICATION_ID = 1001;

    private OkHttpClient client;
    private WebSocket webSocket;
    private Handler mainHandler;
    private String roomCode;
    private boolean enableGps = true;
    private int intervalSec = 15;
    private volatile boolean isRunning = false;

    private FusedLocationProviderClient fusedLocationClient;
    private LocationCallback fusedLocationCallback;
    private LocationManager fallbackLocationManager;
    private LocationListener fallbackLocationListener;
    private long lastPublishedAtMs = 0L;

    @Override
    public void onCreate() {
        super.onCreate();
        mainHandler = new Handler(Looper.getMainLooper());
        client = new OkHttpClient.Builder()
                .pingInterval(30, TimeUnit.SECONDS)
                .build();
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this);
        fallbackLocationManager = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE);

        if (intent != null && intent.hasExtra(EXTRA_ROOM_CODE)) {
            roomCode = intent.getStringExtra(EXTRA_ROOM_CODE);
            enableGps = intent.getBooleanExtra(EXTRA_ENABLE_GPS, true);
            intervalSec = intent.getIntExtra(EXTRA_INTERVAL_SEC, 15);
        } else {
            roomCode = prefs.getString(MainActivity.KEY_ROOM_CODE, "");
            enableGps = prefs.getBoolean(MainActivity.KEY_ENABLE_GPS, true);
            intervalSec = prefs.getInt(MainActivity.KEY_INTERVAL_SEC, 15);
        }

        if (roomCode == null || roomCode.trim().isEmpty()) {
            stopSelf();
            return START_NOT_STICKY;
        }

        boolean hasLocationPermission = hasLocationPermission();
        boolean gpsActive = enableGps && hasLocationPermission;

        Notification notification = buildNotification(
                gpsActive
                        ? "Live GPS (" + intervalSec + "s) + Remote active"
                        : "Remote listener active on: " + roomCode
        );

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            int fgsTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING;
            if (gpsActive) {
                fgsTypes |= ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
            }
            startForeground(NOTIFICATION_ID, notification, fgsTypes);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }

        prefs.edit().putBoolean(MainActivity.KEY_SERVICE_RUNNING, true).apply();
        isRunning = true;

        connectWebSocket();

        stopGpsUpdates();
        if (gpsActive) {
            startGpsUpdates();
        }

        return START_STICKY;
    }

    private boolean hasLocationPermission() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED
                || ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    @SuppressLint("MissingPermission")
    private void startGpsUpdates() {
        long intervalMs = Math.max(5, intervalSec) * 1000L;

        LocationRequest request = new LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, intervalMs)
                .setMinUpdateIntervalMillis(Math.max(4000L, intervalMs / 2))
                .setWaitForAccurateLocation(false)
                .build();

        fusedLocationCallback = new LocationCallback() {
            @Override
            public void onLocationResult(@NonNull LocationResult locationResult) {
                Location loc = locationResult.getLastLocation();
                if (loc != null) {
                    onNewLocation(loc, false);
                }
            }
        };

        try {
            fusedLocationClient.requestLocationUpdates(request, fusedLocationCallback, Looper.getMainLooper());
        } catch (Exception ignored) {
        }

        // Fallback native GPS listener for devices without Google Play Services
        if (fallbackLocationManager != null) {
            fallbackLocationListener = new LocationListener() {
                @Override
                public void onLocationChanged(@NonNull Location location) {
                    onNewLocation(location, false);
                }

                @Override
                public void onStatusChanged(String provider, int status, Bundle extras) {}

                @Override
                public void onProviderEnabled(@NonNull String provider) {}

                @Override
                public void onProviderDisabled(@NonNull String provider) {}
            };
            try {
                if (fallbackLocationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    fallbackLocationManager.requestLocationUpdates(
                            LocationManager.GPS_PROVIDER,
                            intervalMs,
                            0f,
                            fallbackLocationListener,
                            Looper.getMainLooper()
                    );
                }
            } catch (Exception ignored) {
            }
        }

        triggerImmediateLocationPing();
    }

    private void stopGpsUpdates() {
        if (fusedLocationCallback != null && fusedLocationClient != null) {
            fusedLocationClient.removeLocationUpdates(fusedLocationCallback);
            fusedLocationCallback = null;
        }
        if (fallbackLocationListener != null && fallbackLocationManager != null) {
            fallbackLocationManager.removeUpdates(fallbackLocationListener);
            fallbackLocationListener = null;
        }
    }

    @SuppressLint("MissingPermission")
    private void triggerImmediateLocationPing() {
        if (!hasLocationPermission()) return;
        try {
            fusedLocationClient.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
                    .addOnSuccessListener(loc -> {
                        if (loc != null) {
                            onNewLocation(loc, true);
                        } else if (fallbackLocationManager != null) {
                            Location lastGps = fallbackLocationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER);
                            if (lastGps != null) {
                                onNewLocation(lastGps, true);
                            }
                        }
                    });
        } catch (Exception ignored) {
        }
    }

    private void onNewLocation(@NonNull Location loc, boolean forcePublish) {
        long now = System.currentTimeMillis();
        long minGapMs = Math.max(4000L, (intervalSec * 1000L) - 1500L);
        if (!forcePublish && (now - lastPublishedAtMs) < minGapMs) {
            return;
        }
        lastPublishedAtMs = now;

        double lat = loc.getLatitude();
        double lng = loc.getLongitude();
        float speedKmh = loc.hasSpeed() ? (loc.getSpeed() * 3.6f) : 0f;
        float accuracyM = loc.hasAccuracy() ? loc.getAccuracy() : 0f;
        int batteryPct = getBatteryPercentage();

        broadcastLocationLocally(lat, lng, speedKmh, accuracyM, batteryPct, now);
        publishLocationToCloud(lat, lng, speedKmh, accuracyM, batteryPct, now);

        updateNotification(String.format(
                Locale.US,
                "GPS Live: %.5f, %.5f (%.0f km/h | %d%% bat)",
                lat, lng, speedKmh, batteryPct
        ));
    }

    private int getBatteryPercentage() {
        BatteryManager bm = (BatteryManager) getSystemService(Context.BATTERY_SERVICE);
        if (bm != null) {
            int pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            if (pct >= 0 && pct <= 100) {
                return pct;
            }
        }
        return -1;
    }

    private void publishLocationToCloud(double lat, double lng, float speedKmh, float accuracyM, int batteryPct, long ts) {
        if (roomCode == null || roomCode.isEmpty()) return;

        try {
            JSONObject payload = new JSONObject();
            payload.put("cmd", "loc");
            payload.put("lat", lat);
            payload.put("lng", lng);
            payload.put("spd", Math.round(speedKmh * 10.0) / 10.0);
            payload.put("acc", Math.round(accuracyM * 10.0) / 10.0);
            payload.put("bat", batteryPct);
            payload.put("ts", ts);

            RequestBody body = RequestBody.create(
                    payload.toString(),
                    MediaType.parse("text/plain; charset=utf-8")
            );

            Request request = new Request.Builder()
                    .url("https://ntfy.sh/" + roomCode)
                    .header("X-Priority", "low")
                    .post(body)
                    .build();

            client.newCall(request).enqueue(new Callback() {
                @Override
                public void onFailure(@NonNull Call call, @NonNull IOException e) {}

                @Override
                public void onResponse(@NonNull Call call, @NonNull Response response) {
                    response.close();
                }
            });
        } catch (Exception ignored) {
        }
    }

    private void broadcastLocationLocally(double lat, double lng, float spd, float acc, int bat, long ts) {
        Intent i = new Intent(ACTION_LOCATION_BROADCAST);
        i.setPackage(getPackageName());
        i.putExtra(EXTRA_LAT, lat);
        i.putExtra(EXTRA_LNG, lng);
        i.putExtra(EXTRA_SPD, spd);
        i.putExtra(EXTRA_ACC, acc);
        i.putExtra(EXTRA_BAT, bat);
        i.putExtra(EXTRA_TS, ts);
        sendBroadcast(i);
    }

    private void connectWebSocket() {
        if (!isRunning) return;
        mainHandler.removeCallbacksAndMessages(null);
        if (webSocket != null) {
            webSocket.cancel();
            webSocket = null;
        }

        String wsUrl = "wss://ntfy.sh/" + roomCode + "/ws";
        Request request = new Request.Builder().url(wsUrl).build();

        webSocket = client.newWebSocket(request, new WebSocketListener() {
            @Override
            public void onOpen(@NonNull WebSocket ws, @NonNull Response response) {
                if (!enableGps) {
                    updateNotification("Listening on: " + roomCode);
                }
            }

            @Override
            public void onMessage(@NonNull WebSocket ws, @NonNull String text) {
                try {
                    JSONObject envelope = new JSONObject(text);
                    if (!"message".equals(envelope.optString("event"))) return;

                    String body = envelope.optString("message", "").trim();
                    if (body.startsWith("{")) {
                        JSONObject cmdObj = new JSONObject(body);
                        String cmd = cmdObj.optString("cmd", "");
                        if ("bright".equals(cmd)) {
                            applyBrightness(cmdObj.optInt("val", 50));
                        } else if ("ping".equals(cmd)) {
                            mainHandler.post(() -> triggerImmediateLocationPing());
                        } else if ("loc".equals(cmd)) {
                            broadcastLocationLocally(
                                    cmdObj.optDouble("lat", 0.0),
                                    cmdObj.optDouble("lng", 0.0),
                                    (float) cmdObj.optDouble("spd", 0.0),
                                    (float) cmdObj.optDouble("acc", 0.0),
                                    cmdObj.optInt("bat", -1),
                                    cmdObj.optLong("ts", System.currentTimeMillis())
                            );
                        }
                    } else {
                        int percent = Integer.parseInt(body);
                        applyBrightness(percent);
                    }
                } catch (Exception ignored) {
                }
            }

            @Override
            public void onClosed(@NonNull WebSocket ws, int code, @NonNull String reason) {
                if (ws == webSocket) {
                    scheduleReconnect();
                }
            }

            @Override
            public void onFailure(@NonNull WebSocket ws, @NonNull Throwable t, @Nullable Response response) {
                if (ws == webSocket) {
                    scheduleReconnect();
                }
            }
        });
    }

    private void scheduleReconnect() {
        if (!isRunning) return;
        mainHandler.removeCallbacksAndMessages(null);
        mainHandler.postDelayed(this::connectWebSocket, 3000);
    }

    private void applyBrightness(int percent) {
        if (!Settings.System.canWrite(this)) {
            updateNotification("Missing Modify System Settings permission");
            return;
        }

        int clampedPercent = Math.max(0, Math.min(100, percent));
        int systemValue = Math.max(2, Math.round(clampedPercent * 2.55f));

        try {
            ContentResolver resolver = getContentResolver();
            Settings.System.putInt(
                    resolver,
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            );
            Settings.System.putInt(
                    resolver,
                    Settings.System.SCREEN_BRIGHTNESS,
                    systemValue
            );
            updateNotification("Brightness set to " + clampedPercent + "%");
        } catch (SecurityException e) {
            updateNotification("Permission denied: re-enable Modify System Settings");
        }
    }

    private void createNotificationChannel() {
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                "Live GPS & Remote Service",
                NotificationManager.IMPORTANCE_LOW
        );
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.createNotificationChannel(channel);
        }
    }

    private Notification buildNotification(String contentText) {
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("Bike Tracker & Remote Active")
                .setContentText(contentText)
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setOngoing(true)
                .build();
    }

    private void updateNotification(String contentText) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.notify(NOTIFICATION_ID, buildNotification(contentText));
        }
    }

    @Override
    public void onDestroy() {
        isRunning = false;
        getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putBoolean(MainActivity.KEY_SERVICE_RUNNING, false)
                .apply();
        stopGpsUpdates();
        mainHandler.removeCallbacksAndMessages(null);
        if (webSocket != null) {
            webSocket.close(1000, "Service stopped");
            webSocket = null;
        }
        client.dispatcher().executorService().shutdown();
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
