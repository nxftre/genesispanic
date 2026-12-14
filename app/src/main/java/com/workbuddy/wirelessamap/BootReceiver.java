package com.workbuddy.wirelessamap;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

/** 开机后按用户此前的开关恢复监听；是否成功受厂商自启动策略约束。 */
public final class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            return;
        }
        SharedPreferences prefs = context.getSharedPreferences("prefs", Context.MODE_PRIVATE);
        if (!prefs.getBoolean("monitor_enabled", false)) {
            return;
        }
        try {
            context.startForegroundService(new Intent(context, ChargingWatchService.class));
        } catch (Throwable t) {
            Log.w("WirelessAmap", "Cannot restore watch service after boot: " + t);
        }
    }
}
