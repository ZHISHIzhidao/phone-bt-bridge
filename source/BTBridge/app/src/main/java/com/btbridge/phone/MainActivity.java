package com.btbridge.phone;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

public class MainActivity extends Activity {

    private static final int REQ_PERMS = 100;
    private static final int REQ_ENABLE_BT = 101;

    private Button btnToggle;
    private Button btnCopy;
    private Button btnOpen;
    private View statusDot;
    private TextView tvStatus;
    private TextView tvDevice;
    private TextView tvCmd;
    private TextView tvLog;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refresher = new Runnable() {
        @Override
        public void run() {
            refreshUi();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        btnToggle = findViewById(R.id.btnToggle);
        btnCopy = findViewById(R.id.btnCopy);
        btnOpen = findViewById(R.id.btnOpen);
        statusDot = findViewById(R.id.statusDot);
        tvStatus = findViewById(R.id.tvStatus);
        tvDevice = findViewById(R.id.tvDevice);
        tvCmd = findViewById(R.id.tvCmd);
        tvLog = findViewById(R.id.tvLog);

        btnToggle.setOnClickListener(v -> onToggleClicked());
        btnCopy.setOnClickListener(v -> copyCommand());
        btnOpen.setOnClickListener(v -> openConsole());
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.removeCallbacks(refresher);
        handler.post(refresher);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(refresher);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacks(refresher);
    }

    // ------------------------------------------------------------------ 按钮逻辑

    private void onToggleClicked() {
        if (BridgeService.running) {
            stopService(new Intent(this, BridgeService.class));
            handler.postDelayed(this::refreshUi, 300);
            return;
        }
        if (!hasRequiredPermissions()) {
            requestPermissions(runtimePermissions(), REQ_PERMS);
            return;
        }
        startFlow();
    }

    /** 是否包含启动所必需的蓝牙权限（通知权限不阻塞启动） */
    private boolean hasRequiredPermissions() {
        String[] required = Build.VERSION.SDK_INT >= 31
                ? new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT}
                : new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
        for (String p : required) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    private String[] runtimePermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            return new String[]{
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.POST_NOTIFICATIONS};
        }
        return new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }

    private void startFlow() {
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = bm != null ? bm.getAdapter() : null;
        if (adapter == null) {
            Toast.makeText(this, "这台手机没有蓝牙适配器", Toast.LENGTH_LONG).show();
            return;
        }
        boolean enabled;
        try {
            enabled = adapter.isEnabled();
        } catch (SecurityException e) {
            enabled = false;
        }
        if (!enabled) {
            try {
                startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_ENABLE_BT);
            } catch (Exception e) {
                Toast.makeText(this, "无法弹出蓝牙开启窗口：" + e.getMessage(), Toast.LENGTH_LONG).show();
            }
            return;
        }
        startBridge();
    }

    private void startBridge() {
        try {
            Intent i = new Intent(this, BridgeService.class);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
            handler.postDelayed(this::refreshUi, 500);
        } catch (Exception e) {
            Toast.makeText(this, "启动失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERMS) return;
        // 只校验蓝牙必需权限；通知权限被拒绝也允许启动（只是不显示状态栏通知）
        if (hasRequiredPermissions()) {
            startFlow();
        } else {
            Toast.makeText(this, "需要「附近的设备」权限才能把手机蓝牙借给电脑，请再点一次按钮授权", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_ENABLE_BT) {
            if (resultCode == RESULT_OK) startBridge();
            else Toast.makeText(this, "蓝牙未开启，无法启动", Toast.LENGTH_SHORT).show();
        }
    }

    // ------------------------------------------------------------------ 界面刷新

    private void refreshUi() {
        boolean running = BridgeService.running;
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = bm != null ? bm.getAdapter() : null;
        boolean btOn = false;
        try {
            btOn = adapter != null && adapter.isEnabled();
        } catch (Exception ignored) {
        }

        if (running) {
            btnToggle.setText("关闭电脑蓝牙");
            btnToggle.setBackgroundResource(R.drawable.btn_stop);
            tvStatus.setText("运行中 · 等待电脑连接");
            tvStatus.setTextColor(0xFF7FE3FF);
            setDotColor(0xFF22C55E);
        } else {
            btnToggle.setText("开启电脑蓝牙");
            btnToggle.setBackgroundResource(R.drawable.btn_primary);
            tvStatus.setText("未开启");
            tvStatus.setTextColor(0xFFEAF1FF);
            setDotColor(0xFF55607A);
        }

        String btState = adapter == null ? "无蓝牙硬件" : (btOn ? "已开启" : "未开启");
        tvDevice.setText(Build.MANUFACTURER + " " + Build.MODEL + " · Android " + Build.VERSION.RELEASE + " · 手机蓝牙" + btState);

        List<String> logs = BridgeService.getLogs();
        if (logs.isEmpty()) {
            tvLog.setText("等待操作…");
        } else {
            StringBuilder sb = new StringBuilder();
            int from = Math.max(0, logs.size() - 8);
            for (int i = logs.size() - 1; i >= from; i--) {
                sb.append(logs.get(i)).append('\n');
            }
            tvLog.setText(sb.toString().trim());
        }
    }

    private void setDotColor(int color) {
        try {
            if (statusDot.getBackground() instanceof GradientDrawable) {
                ((GradientDrawable) statusDot.getBackground()).setColor(color);
            }
        } catch (Exception ignored) {
        }
    }

    private void copyCommand() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("adb", "adb reverse tcp:8765 tcp:8765"));
            Toast.makeText(this, "已复制：adb reverse tcp:8765 tcp:8765", Toast.LENGTH_SHORT).show();
        }
    }

    private void openConsole() {
        if (!BridgeService.running) {
            Toast.makeText(this, "请先开启电脑蓝牙", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("http://127.0.0.1:" + BridgeService.PORT + "/")));
        } catch (Exception e) {
            Toast.makeText(this, "没有可用浏览器", Toast.LENGTH_SHORT).show();
        }
    }
}
