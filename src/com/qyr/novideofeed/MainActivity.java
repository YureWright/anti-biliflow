package com.qyr.novideofeed;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.view.accessibility.AccessibilityManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

public class MainActivity extends Activity {

    private TextView tvAccState, tvOverlayState, tvAdminState, tvBgState, tvStats, tvDiag;
    private Button btnAcc, btnOverlay, btnAdmin, btnBg, btnSave, btnTestLock, btnResetStat;
    private EditText etThreshold, etMinutes, etGap;
    private Switch swDiag, swBili, swDouyin, swXhs, swWechat;

    private boolean loading = true;

    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            if (swDiag != null && swDiag.isChecked()) {
                long age = System.currentTimeMillis() - DiagBus.at;
                tvDiag.setText(age > 3000
                        ? "3 秒内没收到数据。\n无障碍服务可能被系统杀了 —— 去「后台保活」里设置一下。"
                        : DiagBus.text);
            }
            h.postDelayed(this, 600L);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);

        tvAccState = (TextView) findViewById(R.id.tvAccState);
        tvOverlayState = (TextView) findViewById(R.id.tvOverlayState);
        tvAdminState = (TextView) findViewById(R.id.tvAdminState);
        tvBgState = (TextView) findViewById(R.id.tvBgState);
        tvStats = (TextView) findViewById(R.id.tvStats);
        tvDiag = (TextView) findViewById(R.id.tvDiag);

        btnAcc = (Button) findViewById(R.id.btnAcc);
        btnOverlay = (Button) findViewById(R.id.btnOverlay);
        btnAdmin = (Button) findViewById(R.id.btnAdmin);
        btnBg = (Button) findViewById(R.id.btnBg);
        btnSave = (Button) findViewById(R.id.btnSave);
        btnTestLock = (Button) findViewById(R.id.btnTestLock);
        btnResetStat = (Button) findViewById(R.id.btnResetStat);

        etThreshold = (EditText) findViewById(R.id.etThreshold);
        etMinutes = (EditText) findViewById(R.id.etMinutes);
        etGap = (EditText) findViewById(R.id.etGap);

        swDiag = (Switch) findViewById(R.id.swDiag);
        swBili = (Switch) findViewById(R.id.swBili);
        swDouyin = (Switch) findViewById(R.id.swDouyin);
        swXhs = (Switch) findViewById(R.id.swXhs);
        swWechat = (Switch) findViewById(R.id.swWechat);

        loadPrefs();

        btnAcc.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                open(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
                        "找到「拒绝视频流」→ 打开开关 → 弹窗点允许");
            }
        });

        btnOverlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                if (!open(i, "打开「允许显示在其他应用上层」")) {
                    open(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION), "打开本应用的悬浮窗权限");
                }
            }
        });

        btnAdmin.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ComponentName cn = new ComponentName(MainActivity.this, AdminReceiver.class);
                Intent i = new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN);
                i.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, cn);
                i.putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                        "只用于「到点锁机时立刻熄屏」。不会抹掉任何数据，可随时在系统设置里取消。");
                open(i, "点「激活」");
            }
        });

        btnBg.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                    String pkg = getPackageName();
                    if (pm != null && !pm.isIgnoringBatteryOptimizations(pkg)) {
                        Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:" + pkg));
                        if (open(i, "允许「不优化电池」")) return;
                    }
                } catch (Throwable ignored) {
                }
                if (openVendor()) return;
                open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())), "手动打开「权限」和「耗电管理」");
            }
        });

        swBili.setOnClickListener(swListener("onBili"));
        swDouyin.setOnClickListener(swListener("onDouyin"));
        swXhs.setOnClickListener(swListener("onXhs"));
        swWechat.setOnClickListener(swListener("onWechat"));

        btnSave.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                savePrefs();
                Toast.makeText(MainActivity.this, "已保存", Toast.LENGTH_SHORT).show();
                refreshStats();
            }
        });

        btnTestLock.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                savePrefs();
                if (!Settings.canDrawOverlays(MainActivity.this)) {
                    Toast.makeText(MainActivity.this, "先授权悬浮窗，否则盖不住屏幕", Toast.LENGTH_LONG).show();
                    return;
                }
                LockManager.begin(MainActivity.this, Cfg.threshold(MainActivity.this));
            }
        });

        btnResetStat.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Cfg.sp(MainActivity.this).edit()
                        .putString("statDate", Cfg.today())
                        .putInt("todayEnter", 0)
                        .putInt("todaySwipe", 0)
                        .putInt("todayLock", 0)
                        .apply();
                refreshStats();
                Toast.makeText(MainActivity.this, "已清空", Toast.LENGTH_SHORT).show();
            }
        });

        swDiag.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Cfg.sp(MainActivity.this).edit().putBoolean("diag", swDiag.isChecked()).apply();
                if (!swDiag.isChecked()) tvDiag.setText("已关闭实时判定");
            }
        });

        if (Build.VERSION.SDK_INT >= 33) {
            try {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 7);
            } catch (Throwable ignored) {
            }
        }

        loading = false;
    }

    private View.OnClickListener swListener(final String key) {
        return new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (loading) return;
                Switch s = (Switch) v;
                Cfg.setApp(MainActivity.this, key, s.isChecked());
            }
        };
    }

    private boolean open(Intent i, String tip) {
        try {
            startActivity(i);
            if (tip != null) Toast.makeText(this, tip, Toast.LENGTH_LONG).show();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 尝试打开各厂商的「后台弹出界面 / 自启动」页面。 */
    private boolean openVendor() {
        String[][] pages = {
                {"xiaomi", "miui.intent.action.APP_PERM_EDITOR"},
                {"oppo", "com.coloros.safecenter.permission.floatwindow.FloatWindowListActivity"},
                {"oppo", "com.coloros.safecenter.sysfloatwindow.FloatWindowListActivity"},
                {"vivo", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"},
                {"huawei", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
        };
        for (String[] p : pages) {
            try {
                Intent i = new Intent();
                i.setClassName(p[0], p[1]);
                startActivity(i);
                Toast.makeText(this, "打开「允许后台弹出界面」和「自启动」", Toast.LENGTH_LONG).show();
                return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private void loadPrefs() {
        etThreshold.setText(String.valueOf(Cfg.threshold(this)));
        etMinutes.setText(String.valueOf(Cfg.lockMinutes(this)));
        etGap.setText(String.valueOf(Cfg.chainBreakMs(this) / 60000));
        swDiag.setChecked(Cfg.diag(this));
        swBili.setChecked(Cfg.onBili(this));
        swDouyin.setChecked(Cfg.onDouyin(this));
        swXhs.setChecked(Cfg.onXhs(this));
        swWechat.setChecked(Cfg.onWechat(this));
    }

    private void savePrefs() {
        Cfg.sp(this).edit()
                .putInt("threshold", Cfg.clamp(parseInt(etThreshold, 3), 1, 50))
                .putInt("lockMinutes", Cfg.clamp(parseInt(etMinutes, 5), 1, 180))
                .putInt("chainBreakMs", Cfg.clamp(parseInt(etGap, 10) * 60000, 60000, 3600000))
                .putBoolean("diag", swDiag.isChecked())
                .putBoolean("onBili", swBili.isChecked())
                .putBoolean("onDouyin", swDouyin.isChecked())
                .putBoolean("onXhs", swXhs.isChecked())
                .putBoolean("onWechat", swWechat.isChecked())
                .apply();
        loadPrefs();
    }

    private int parseInt(EditText e, int def) {
        try {
            String s = e.getText().toString().trim();
            if (s.length() == 0) return def;
            return Integer.parseInt(s);
        } catch (Throwable t) {
            return def;
        }
    }

    private boolean accOn() {
        try {
            AccessibilityManager am = (AccessibilityManager) getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am == null) return false;
            List<AccessibilityServiceInfo> list =
                    am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
            String me = getPackageName();
            for (AccessibilityServiceInfo i : list) {
                if (i.getResolveInfo() != null && i.getResolveInfo().serviceInfo != null
                        && me.equals(i.getResolveInfo().serviceInfo.packageName)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private boolean adminOn() {
        try {
            DevicePolicyManager dpm = (DevicePolicyManager) getSystemService(Context.DEVICE_POLICY_SERVICE);
            return dpm != null && dpm.isAdminActive(new ComponentName(this, AdminReceiver.class));
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean batteryOk() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    private void refreshStats() {
        int green = 0xFF10B981, red = 0xFFFF4D4F, gray = 0xFFB0B0BC;

        boolean acc = accOn();
        boolean ov = Settings.canDrawOverlays(this);
        boolean ad = adminOn();
        boolean bat = batteryOk();

        tvAccState.setText(acc ? "已开启 ✓" : "未开启（不开启完全不工作）");
        tvAccState.setTextColor(acc ? green : red);
        btnAcc.setText(acc ? "已开启" : "去开启");

        tvOverlayState.setText(ov ? "已授权 ✓" : "未授权（提醒和锁屏都弹不出来）");
        tvOverlayState.setTextColor(ov ? green : red);
        btnOverlay.setText(ov ? "已授权" : "去授权");

        tvAdminState.setText(ad ? "已激活 ✓ 到点会直接熄屏" : "未激活 · 只会盖住屏幕，不会熄屏");
        tvAdminState.setTextColor(ad ? green : gray);
        btnAdmin.setText(ad ? "已激活" : "激活");

        tvBgState.setText(bat ? "已加入电池白名单 ✓" : "未设置 · 服务可能被系统杀掉");
        tvBgState.setTextColor(bat ? green : red);
        btnBg.setText(bat ? "已设置" : "去设置");

        long age = DiagBus.beatAge();
        String hb;
        if (!acc) hb = "服务未开启";
        else if (age < 0) hb = "服务未响应过（可能刚开启，等 1 秒）";
        else if (age < 2000) hb = "服务运行中 · 心跳 " + (age / 100) / 10.0 + " 秒前";
        else hb = "⚠ 心跳已停 " + (age / 1000) + " 秒 · 服务被杀了";

        tvStats.setText(
                "今日：触发锁机 " + Cfg.todayLock(this) + " 次 · 记到的翻页 " + Cfg.todaySwipe(this) + " 次\n"
                        + "累计锁机 " + Cfg.totalLock(this) + " 次\n"
                        + "当前规则：" + Cfg.threshold(this) + " 次翻页 / 锁 " + Cfg.lockMinutes(this)
                        + " 分钟 / " + (Cfg.chainBreakMs(this) / 60000) + " 分钟没翻页算离开\n"
                        + "管着：" + appsText() + "\n"
                        + hb);
    }

    private String appsText() {
        StringBuilder sb = new StringBuilder();
        if (Cfg.onBili(this)) sb.append("B站 ");
        if (Cfg.onDouyin(this)) sb.append("抖音 ");
        if (Cfg.onXhs(this)) sb.append("小红书 ");
        if (Cfg.onWechat(this)) sb.append("视频号 ");
        return sb.length() == 0 ? "（一个都没开）" : sb.toString().trim();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStats();
        h.removeCallbacks(poll);
        h.post(poll);
    }

    @Override
    protected void onPause() {
        h.removeCallbacks(poll);
        super.onPause();
    }
}
