package com.workbuddy.wirelessamap;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** 首次使用引导页：查看状态、授予必要权限、手动开启/停止监听。 */
public final class MainActivity extends Activity {

    private static final int REQ_NOTIFICATIONS = 101;

    private LinearLayout root;
    private TextView statusView;
    private SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("prefs", MODE_PRIVATE);

        ScrollView scroll = new ScrollView(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);

        TextView title = new TextView(this);
        title.setText("无线充电自动打开高德");
        title.setTextSize(20);
        root.addView(title, params());

        statusView = new TextView(this);
        statusView.setTextSize(15);
        statusView.setLineSpacing(dp(4), 1f);
        root.addView(statusView, params());

        addButton("1. 开启监听", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs.edit().putBoolean("monitor_enabled", true).apply();
                if (!hasNotificationPermission()) {
                    if (Build.VERSION.SDK_INT >= 33) {
                        requestPermissions(
                                new String[]{Manifest.permission.POST_NOTIFICATIONS},
                                REQ_NOTIFICATIONS);
                    }
                }
                try {
                    startForegroundService(new Intent(MainActivity.this, ChargingWatchService.class));
                } catch (Throwable t) {
                    Toast.makeText(MainActivity.this, "启动失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
                }
                refreshLater();
            }
        });

        addButton("停止监听（仅手动，充电停止不会触发）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs.edit().putBoolean("monitor_enabled", false).apply();
                stopService(new Intent(MainActivity.this, ChargingWatchService.class));
                refreshLater();
            }
        });

        addButton("2. 授予悬浮窗权限（后台启动必需）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSafely(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            }
        });

        addButton("3. 授予通知权限", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Build.VERSION.SDK_INT >= 33 && !hasNotificationPermission()) {
                    requestPermissions(
                            new String[]{Manifest.permission.POST_NOTIFICATIONS},
                            REQ_NOTIFICATIONS);
                } else {
                    Intent intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                    intent.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
                    openSafely(intent);
                }
            }
        });

        addButton("4. 关闭电池优化（后台保活）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSafely(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName())));
            }
        });

        addButton("5. 应用详情（厂商自启动/后台弹窗）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSafely(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())));
            }
        });

        addButton("测试：立即打开高德地图", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!isAmapInstalled()) {
                    Toast.makeText(MainActivity.this, "未检测到高德地图 com.autonavi.minimap", Toast.LENGTH_LONG).show();
                    return;
                }
                ChargingWatchService.launchAmap(MainActivity.this);
            }
        });

        TextView note = new TextView(this);
        note.setTextSize(13);
        note.setText("行为说明：检测到开始无线充电时把高德地图切到前台；如果开启监听时已经在无线充电，也会立即打开高德。无线充电停止或离开时不做任何操作（不关闭高德、不跳转、不发通知）。\n后台弹出需要授予悬浮窗权限；触发时会短暂显示“正在打开高德地图”。常驻通知是前台服务的系统要求，只表示监听正在运行，与充电停止事件无关。");
        root.addView(note, params());
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        refreshStatus();
    }

    private void refreshLater() {
        statusView.post(new Runnable() {
            @Override
            public void run() {
                refreshStatus();
            }
        });
    }

    private void refreshStatus() {
        StringBuilder sb = new StringBuilder();
        sb.append("监听服务：").append(ChargingWatchService.isRunning() ? "运行中" : "未运行").append('\n');
        sb.append("悬浮窗权限（后台启动必需）：").append(Settings.canDrawOverlays(this) ? "已授予" : "未授予").append('\n');
        sb.append("通知权限：").append(hasNotificationPermission() ? "已授予" : "未授予").append('\n');
        sb.append("电池优化：").append(isIgnoringBatteryOptimization() ? "已忽略（不受限制）" : "未忽略").append('\n');
        sb.append("高德地图：").append(isAmapInstalled() ? "已安装" : "未安装").append('\n');
        sb.append("当前无线充电：").append(ChargingWatchService.isWirelessNow(this) ? "是" : "否").append('\n');
        sb.append("开机自动恢复：").append(prefs.getBoolean("monitor_enabled", false) ? "已记录" : "未启用");
        statusView.setText(sb.toString());
    }

    private boolean hasNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) {
            return true;
        }
        return checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean isIgnoringBatteryOptimization() {
        if (Build.VERSION.SDK_INT < 23) {
            return true;
        }
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    private boolean isAmapInstalled() {
        return getPackageManager().getLaunchIntentForPackage("com.autonavi.minimap") != null;
    }

    private void openSafely(Intent intent) {
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "当前系统不支持该设置页，请到系统设置中手动查找", Toast.LENGTH_LONG).show();
        }
    }

    private void addButton(String text, View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(text);
        button.setOnClickListener(listener);
        root.addView(button, params());
    }

    private LinearLayout.LayoutParams params() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        return lp;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
