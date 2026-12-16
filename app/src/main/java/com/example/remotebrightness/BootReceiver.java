package com.example.remotebrightness;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import androidx.core.content.ContextCompat;

public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            return;
        }

        SharedPreferences prefs = context.getSharedPreferences(
                MainActivity.PREFS_NAME,
                Context.MODE_PRIVATE
        );

        boolean wasRunning = prefs.getBoolean(MainActivity.KEY_SERVICE_RUNNING, false);
        String roomCode = prefs.getString(MainActivity.KEY_ROOM_CODE, "");
        boolean enableGps = prefs.getBoolean(MainActivity.KEY_ENABLE_GPS, true);
        int intervalSec = prefs.getInt(MainActivity.KEY_INTERVAL_SEC, 15);

        if (wasRunning && roomCode != null && roomCode.length() >= 8) {
            Intent serviceIntent = new Intent(context, BrightnessReceiverService.class);
            serviceIntent.putExtra(BrightnessReceiverService.EXTRA_ROOM_CODE, roomCode);
            serviceIntent.putExtra(BrightnessReceiverService.EXTRA_ENABLE_GPS, enableGps);
            serviceIntent.putExtra(BrightnessReceiverService.EXTRA_INTERVAL_SEC, intervalSec);
            ContextCompat.startForegroundService(context, serviceIntent);
        }
    }
}
