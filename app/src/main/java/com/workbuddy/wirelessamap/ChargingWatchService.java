package com.workbuddy.wirelessamap;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.graphics.PixelFormat;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.BatteryManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.Settings;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.TextView;

/**
 * 常驻前台服务：动态监听充电广播，仅在“进入无线充电状态”的上升沿打开高德。
 * 离开无线充电时只复位状态位，不关闭、不跳转、不发通知、不做任何其他操作。
 */
public final class ChargingWatchService extends Service {

    public static final String ACTION_STOP = "com.workbuddy.wirelessamap.STOP";
    private static final String TAG = "WirelessAmap";
    private static final String CHANNEL_ID = "wireless_watch";
    private static final int NOTIFICATION_ID = 1001;
    private static final String AMAP_PACKAGE = "com.autonavi.minimap";

    private static volatile boolean sRunning = false;

    private BroadcastReceiver receiver;
    private boolean lastWireless;
    private boolean initialized;
    private SharedPreferences prefs;

    public static boolean isRunning() {
        return sRunning;
    }

    /** 读取当前是否处于无线充电（含部分机型上报为 Dock 的无线底座）。 */
    public static boolean isWirelessNow(Context context) {
        Intent battery = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (battery == null) {
            return false;
        }
        int plugged = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        int wireless = BatteryManager.BATTERY_PLUGGED_WIRELESS; // 4
        int dock = 8; // BatteryManager.BATTERY_PLUGGED_DOCK, API 33+
        int ac = BatteryManager.BATTERY_PLUGGED_AC;             // 1
        int usb = BatteryManager.BATTERY_PLUGGED_USB;           // 2
        boolean wirelessBit = (plugged & wireless) != 0;
        boolean dockOnly = (plugged & dock) != 0 && (plugged & (ac | usb)) == 0;
        return wirelessBit || dockOnly;
    }

    /** 把高德地图切到前台；仅此一处会启动外部应用。 */
    public static void launchAmap(Context context) {
        PackageManager pm = context.getPackageManager();
        Intent launchIntent = pm.getLaunchIntentForPackage(AMAP_PACKAGE);
        if (launchIntent == null) {
            Log.w(TAG, "Amap is not installed: " + AMAP_PACKAGE);
            return;
        }
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            if (!(context instanceof android.app.Activity)
                    && Build.VERSION.SDK_INT >= 26
                    && Settings.canDrawOverlays(context)) {
                // A short, visible overlay makes the user initiated automation apparent and
                // satisfies platforms/OEMs that require an active overlay for background starts.
                WindowManager wm = (WindowManager) context.getSystemService(WINDOW_SERVICE);
                if (wm != null) {
                    TextView banner = new TextView(context);
                    banner.setText("正在打开高德地图…");
                    banner.setTextColor(0xFFFFFFFF);
                    banner.setTextSize(15);
                    banner.setPadding(32, 18, 32, 18);
                    banner.setBackgroundColor(0xE6333333);
                    int windowType = Build.VERSION.SDK_INT >= 26
                            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                            : WindowManager.LayoutParams.TYPE_PHONE;
                    WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                            WindowManager.LayoutParams.WRAP_CONTENT,
                            WindowManager.LayoutParams.WRAP_CONTENT,
                            windowType,
                            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                    | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                            PixelFormat.TRANSLUCENT);
                    lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                    lp.y = 48;
                    wm.addView(banner, lp);
                    new Handler(Looper.getMainLooper()).postDelayed(() -> {
                        try {
                            wm.removeView(banner);
                        } catch (IllegalArgumentException ignored) {
                        }
                    }, 1800L);
                    new Handler(Looper.getMainLooper()).postDelayed(() -> {
                        try {
                            context.startActivity(launchIntent);
                            Log.i(TAG, "Amap launched to foreground from visible overlay");
                        } catch (Throwable t) {
                            Log.w(TAG, "Failed to launch Amap from background: " + t);
                        }
                    }, 250L);
                    return;
                }
            }
            context.startActivity(launchIntent);
            Log.i(TAG, "Amap launched to foreground");
        } catch (Throwable t) {
            // BAL 拦截可能不会抛异常；厂商还可能要求在系统设置中允许后台弹出。
            Log.w(TAG, "Failed to launch Amap from background: " + t);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = getSharedPreferences("prefs", MODE_PRIVATE);
        createChannel();
        startForegroundCompat();
        sRunning = true;

        receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
                PowerManager.WakeLock lock = pm == null ? null
                        : pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wirelessamap:event");
                if (lock != null) {
                    lock.acquire(5000L);
                }
                try {
                    onPowerEvent();
                } finally {
                    if (lock != null && lock.isHeld()) {
                        lock.release();
                    }
                }
            }
        };

        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_POWER_CONNECTED);
        filter.addAction(Intent.ACTION_POWER_DISCONNECTED);
        filter.addAction(Intent.ACTION_BATTERY_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(receiver, filter);
        }

        // 若用户在已无线充电时开启监听，也立即执行一次，避免必须重新放下设备才触发。
        lastWireless = isWirelessNow(this);
        initialized = true;
        Log.i(TAG, "Watch service started, wirelessNow=" + lastWireless);
        if (lastWireless) {
            launchAmap(this);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            prefs.edit().putBoolean("monitor_enabled", false).apply();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (receiver != null) {
            try {
                unregisterReceiver(receiver);
            } catch (Throwable ignored) {
            }
            receiver = null;
        }
        sRunning = false;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void onPowerEvent() {
        boolean now = isWirelessNow(this);
        if (!initialized) {
            lastWireless = now;
            initialized = true;
            return;
        }
        if (now && !lastWireless) {
            lastWireless = true;
            launchAmap(this);
            return;
        }
        if (!now && lastWireless) {
            // 需求明确要求：无线充电停止/离开时不做任何操作，只复位内部状态。
            lastWireless = false;
            return;
        }
        // 状态未变化：不做任何操作。
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) {
            return;
        }
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(getString(R.string.notification_channel_desc));
        channel.setShowBadge(false);
        nm.createNotificationChannel(channel);
    }

    private void startForegroundCompat() {
        Intent openApp = new Intent(this, MainActivity.class);
        PendingIntent contentIntent = PendingIntent.getActivity(this, 1, openApp,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stopIntent = new Intent(this, ChargingWatchService.class).setAction(ACTION_STOP);
        PendingIntent stopPendingIntent = PendingIntent.getService(this, 2, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
        }
        Notification notification = builder
                .setSmallIcon(R.drawable.ic_stat_notify)
                .setContentTitle(getString(R.string.notification_title))
                .setContentText(getString(R.string.notification_text))
                .setContentIntent(contentIntent)
                .setOngoing(true)
                .addAction(android.R.drawable.ic_delete, getString(R.string.notification_stop), stopPendingIntent)
                .build();

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }
}
