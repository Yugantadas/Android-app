package com.example.remotebrightness;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import org.json.JSONObject;

import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

public class BrightnessReceiverService extends Service {

    public static final String EXTRA_ROOM_CODE = "extra_room_code";
    private static final String CHANNEL_ID = "remote_brightness_channel";
    private static final int NOTIFICATION_ID = 1001;

    private OkHttpClient client;
    private WebSocket webSocket;
    private Handler mainHandler;
    private String roomCode;
    private volatile boolean isRunning = false;

    @Override
    public void onCreate() {
        super.onCreate();
        mainHandler = new Handler(Looper.getMainLooper());
        client = new OkHttpClient.Builder()
                .pingInterval(30, TimeUnit.SECONDS)
                .build();
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.hasExtra(EXTRA_ROOM_CODE)) {
            roomCode = intent.getStringExtra(EXTRA_ROOM_CODE);
        }

        if (roomCode == null || roomCode.trim().isEmpty()) {
            stopSelf();
            return START_NOT_STICKY;
        }

        Notification notification = buildNotification("Connecting to room: " + roomCode);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
            );
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }

        isRunning = true;
        connectWebSocket();
        return START_STICKY;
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
                updateNotification("Listening on: " + roomCode);
            }

            @Override
            public void onMessage(@NonNull WebSocket ws, @NonNull String text) {
                try {
                    JSONObject json = new JSONObject(text);
                    if ("message".equals(json.optString("event"))) {
                        String body = json.optString("message", "").trim();
                        int percent = Integer.parseInt(body);
                        applyBrightness(percent);
                    }
                } catch (Exception ignored) {
                    // Ignore keepalive or non-numeric messages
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
                    updateNotification("Reconnecting...");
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
            updateNotification("Listening - Brightness set to " + clampedPercent + "%");
        } catch (SecurityException e) {
            updateNotification("Permission denied: re-enable Modify System Settings");
        }
    }

    private void createNotificationChannel() {
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                "Remote Brightness Listener",
                NotificationManager.IMPORTANCE_LOW
        );
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.createNotificationChannel(channel);
        }
    }

    private Notification buildNotification(String contentText) {
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("Remote Brightness Active")
                .setContentText(contentText)
                .setSmallIcon(android.R.drawable.ic_menu_day)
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
