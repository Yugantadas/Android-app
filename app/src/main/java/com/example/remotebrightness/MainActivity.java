package com.example.remotebrightness;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Button;
import android.widget.EditText;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.io.IOException;
import java.util.UUID;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

public class MainActivity extends AppCompatActivity {

    private static final String PREFS_NAME = "remote_brightness_prefs";
    private static final String KEY_ROOM_CODE = "room_code";
    private static final int REQ_NOTIFICATIONS = 2001;

    private EditText etRoomCode;
    private TextView tvPercent;
    private TextView tvStatus;
    private SeekBar seekBrightness;

    private final OkHttpClient httpClient = new OkHttpClient();
    private SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);

        etRoomCode = findViewById(R.id.etRoomCode);
        tvPercent = findViewById(R.id.tvPercent);
        tvStatus = findViewById(R.id.tvStatus);
        seekBrightness = findViewById(R.id.seekBrightness);

        String savedCode = prefs.getString(KEY_ROOM_CODE, "");
        if (savedCode.isEmpty()) {
            savedCode = generateSecretCode();
            prefs.edit().putString(KEY_ROOM_CODE, savedCode).apply();
        }
        etRoomCode.setText(savedCode);

        Button btnCopyCode = findViewById(R.id.btnCopyCode);
        Button btnGenerateCode = findViewById(R.id.btnGenerateCode);
        Button btnGrantPermission = findViewById(R.id.btnGrantPermission);
        Button btnStartService = findViewById(R.id.btnStartService);
        Button btnStopService = findViewById(R.id.btnStopService);

        btnCopyCode.setOnClickListener(v -> {
            String code = getValidRoomCode();
            if (code == null) return;
            ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText("Pairing Code", code));
                Toast.makeText(this, "Pairing code copied", Toast.LENGTH_SHORT).show();
            }
        });

        btnGenerateCode.setOnClickListener(v -> {
            String code = generateSecretCode();
            etRoomCode.setText(code);
            prefs.edit().putString(KEY_ROOM_CODE, code).apply();
        });

        btnGrantPermission.setOnClickListener(v -> {
            if (Settings.System.canWrite(this)) {
                Toast.makeText(this, "Brightness permission already granted", Toast.LENGTH_SHORT).show();
            } else {
                Intent intent = new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS);
                intent.setData(Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            }
        });

        btnStartService.setOnClickListener(v -> startReceiverFlow());

        btnStopService.setOnClickListener(v -> {
            stopService(new Intent(this, BrightnessReceiverService.class));
            tvStatus.setText("Status: Receiver stopped");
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

    private void setAndSendPreset(int percent) {
        seekBrightness.setProgress(percent);
        sendBrightness(percent);
    }

    private void startReceiverFlow() {
        if (!Settings.System.canWrite(this)) {
            Toast.makeText(this, "Tap '1. Grant Brightness Permission' first", Toast.LENGTH_LONG).show();
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(
                    this,
                    new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    REQ_NOTIFICATIONS
            );
            return;
        }

        launchReceiverService();
    }

    private void launchReceiverService() {
        String code = getValidRoomCode();
        if (code == null) return;

        Intent serviceIntent = new Intent(this, BrightnessReceiverService.class);
        serviceIntent.putExtra(BrightnessReceiverService.EXTRA_ROOM_CODE, code);
        ContextCompat.startForegroundService(this, serviceIntent);
        tvStatus.setText("Status: Listening in background (" + code + ")");
    }

    private void sendBrightness(int percent) {
        String code = getValidRoomCode();
        if (code == null) return;

        tvStatus.setText("Status: Sending " + percent + "%...");

        RequestBody body = RequestBody.create(
                String.valueOf(percent),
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
                        ok ? "Status: Sent " + percent + "%" : "Status: Error HTTP " + httpCode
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
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIFICATIONS) {
            launchReceiverService();
        }
    }
}
