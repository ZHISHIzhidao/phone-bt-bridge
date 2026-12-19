package com.btbridge.phone;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 蓝牙桥核心：BLE 扫描 / GATT 连接 / 读写 / 订阅，经典蓝牙发现与配对。
 * 所有方法都可能阻塞（最长约十几秒），由 HTTP 线程池调用。
 */
public class BleManager {

    public interface Logger {
        void log(String msg);
    }

    private static final UUID CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private final Context ctx;
    private final Logger logger;
    private final BluetoothManager bm;
    private final BluetoothAdapter adapter;

    private final Object scanLock = new Object();
    private final Map<String, JSONObject> bleScanMap = new LinkedHashMap<>();
    private final Map<String, JSONObject> classicScanMap = new LinkedHashMap<>();
    private final Map<String, GattConn> conns = new ConcurrentHashMap<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public BleManager(Context ctx, Logger logger) {
        this.ctx = ctx.getApplicationContext();
        this.logger = logger;
        this.bm = (BluetoothManager) this.ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        this.adapter = bm != null ? bm.getAdapter() : null;
    }

    // ------------------------------------------------------------------ 基础状态

    public JSONObject status() {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", true);
            o.put("model", Build.MODEL);
            o.put("android", Build.VERSION.RELEASE);
            o.put("sdk", Build.VERSION.SDK_INT);
            o.put("btEnabled", adapter != null && adapter.isEnabled());
            String btName = "";
            try {
                if (adapter != null) btName = adapter.getName();
            } catch (SecurityException ignored) {
            }
            o.put("btName", btName == null ? "" : btName);
            o.put("port", BridgeService.PORT);
            o.put("connectedCount", conns.size());
        } catch (Exception e) {
            putError(o, e);
        }
        return o;
    }

    private void requireAdapter() throws IOException {
        if (adapter == null) throw new IOException("这台手机没有可用的蓝牙适配器");
        if (!adapter.isEnabled()) throw new IOException("手机蓝牙未开启，请先打开蓝牙");
    }

    // ------------------------------------------------------------------ 扫描

    public JSONObject scanBle(int seconds) throws Exception {
        requireAdapter();
        seconds = Math.max(2, Math.min(20, seconds));
        final Map<String, JSONObject> found = new LinkedHashMap<>();
        final Object lock = new Object();
        final int[] failCode = {-1};

        ScanCallback cb = new ScanCallback() {
            @Override
            public void onScanResult(int callbackType, ScanResult result) {
                try {
                    BluetoothDevice d = result.getDevice();
                    if (d == null) return;
                    String mac = d.getAddress();
                    String name = null;
                    try {
                        name = d.getName();
                    } catch (SecurityException ignored) {
                    }
                    if (name == null && result.getScanRecord() != null) {
                        name = result.getScanRecord().getDeviceName();
                    }
                    synchronized (lock) {
                        JSONObject j = found.get(mac);
                        if (j == null) {
                            j = new JSONObject();
                            found.put(mac, j);
                        }
                        j.put("name", name == null ? "" : name);
                        j.put("mac", mac);
                        j.put("rssi", result.getRssi());
                        j.put("connectable", result.isConnectable());
                        j.put("time", System.currentTimeMillis());
                    }
                } catch (Exception ignored) {
                }
            }

            @Override
            public void onBatchScanResults(List<ScanResult> results) {
                if (results == null) return;
                for (ScanResult r : results) onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, r);
            }

            @Override
            public void onScanFailed(int errorCode) {
                synchronized (failCode) {
                    failCode[0] = errorCode;
                    failCode.notifyAll();
                }
            }
        };

        synchronized (scanLock) {
            logger.log("开始 BLE 扫描（" + seconds + " 秒）…");
            android.bluetooth.le.BluetoothLeScanner scanner = adapter.getBluetoothLeScanner();
            if (scanner == null) throw new IOException("无法启动 BLE 扫描（扫描器为空）");
            ScanSettings settings = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build();
            scanner.startScan(null, settings, cb);
            long deadline = System.currentTimeMillis() + seconds * 1000L;
            synchronized (failCode) {
                while (System.currentTimeMillis() < deadline && failCode[0] == -1) {
                    long waitMs = Math.min(200, Math.max(1, deadline - System.currentTimeMillis()));
                    try {
                        failCode.wait(waitMs);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            try {
                scanner.stopScan(cb);
            } catch (Exception ignored) {
            }
            if (failCode[0] != -1) {
                throw new IOException("BLE 扫描启动失败，错误码 " + failCode[0]);
            }
        }

        JSONArray arr = new JSONArray();
        synchronized (lock) {
            List<JSONObject> list = new ArrayList<>(found.values());
            list.sort((a, b) -> Integer.compare(b.optInt("rssi", -999), a.optInt("rssi", -999)));
            for (JSONObject j : list) arr.put(j);
        }
        logger.log("BLE 扫描完成，发现 " + arr.length() + " 个设备");
        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("mode", "ble");
        o.put("devices", arr);
        return o;
    }

    public JSONObject scanClassic(int seconds) throws Exception {
        requireAdapter();
        seconds = Math.max(2, Math.min(20, seconds));
        final Map<String, JSONObject> found = new LinkedHashMap<>();
        final Object lock = new Object();

        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                try {
                    if (!BluetoothDevice.ACTION_FOUND.equals(intent.getAction())) return;
                    BluetoothDevice d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    if (d == null) return;
                    short rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE);
                    String name = null;
                    try {
                        name = d.getName();
                    } catch (SecurityException ignored) {
                    }
                    synchronized (lock) {
                        JSONObject j = new JSONObject();
                        j.put("name", name == null ? "" : name);
                        j.put("mac", d.getAddress());
                        j.put("rssi", (int) rssi);
                        j.put("bonded", d.getBondState() == BluetoothDevice.BOND_BONDED);
                        j.put("type", d.getType());
                        found.put(d.getAddress(), j);
                    }
                } catch (Exception ignored) {
                }
            }
        };

        synchronized (scanLock) {
            logger.log("开始经典蓝牙扫描（" + seconds + " 秒）…");
            IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_FOUND);
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                ctx.registerReceiver(receiver, filter);
            }
            try {
                if (adapter.isDiscovering()) adapter.cancelDiscovery();
                boolean started = adapter.startDiscovery();
                if (!started) throw new IOException("经典蓝牙扫描启动失败");
                try {
                    Thread.sleep(seconds * 1000L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                try {
                    adapter.cancelDiscovery();
                } catch (Exception ignored) {
                }
            } finally {
                try {
                    ctx.unregisterReceiver(receiver);
                } catch (Exception ignored) {
                }
            }
        }

        JSONArray arr = new JSONArray();
        synchronized (lock) {
            List<JSONObject> list = new ArrayList<>(found.values());
            list.sort((a, b) -> Integer.compare(b.optInt("rssi", -999), a.optInt("rssi", -999)));
            for (JSONObject j : list) arr.put(j);
        }
        logger.log("经典蓝牙扫描完成，发现 " + arr.length() + " 个设备");
        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("mode", "classic");
        o.put("devices", arr);
        return o;
    }

    public JSONObject bonded() throws Exception {
        requireAdapter();
        JSONArray arr = new JSONArray();
        try {
            for (BluetoothDevice d : adapter.getBondedDevices()) {
                JSONObject j = new JSONObject();
                String name = null;
                try {
                    name = d.getName();
                } catch (SecurityException ignored) {
                }
                j.put("name", name == null ? "" : name);
                j.put("mac", d.getAddress());
                j.put("type", d.getType());
                j.put("bonded", true);
                arr.put(j);
            }
        } catch (SecurityException e) {
            throw new IOException("缺少「附近的设备」权限，请在手机应用里重新授权");
        }
        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("devices", arr);
        return o;
    }

    public JSONObject bond(String mac) throws Exception {
        requireAdapter();
        BluetoothDevice d = adapter.getRemoteDevice(mac);
        boolean ok = d.createBond();
        logger.log("发起配对 " + mac + (ok ? " 已提交" : " 被系统拒绝"));
        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("initiated", ok);
        return o;
    }

    // ------------------------------------------------------------------ GATT

    private static class Op {
        final CountDownLatch latch = new CountDownLatch(1);
        int status = -1;
        byte[] value;
        volatile boolean done = false;
    }

    private static class GattConn {
        final String mac;
        final CountDownLatch connectedLatch = new CountDownLatch(1);
        final CountDownLatch discoveryLatch = new CountDownLatch(1);
        volatile BluetoothGatt gatt;
        volatile boolean connected = false;
        volatile boolean discovered = false;
        volatile int lastStatus = 0;
        volatile Op op;
        volatile String opKind;
        final JSONArray services = new JSONArray();
        final Map<String, Boolean> subscribed = new ConcurrentHashMap<>();
        final Map<String, JSONObject> latest = new ConcurrentHashMap<>();

        GattConn(String mac) {
            this.mac = mac;
        }
    }

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {

        @Override
        public void onConnectionStateChange(BluetoothGatt gatt, int status, int newState) {
            GattConn c = conns.get(gatt.getDevice().getAddress());
            if (c == null) {
                gatt.close();
                return;
            }
            c.lastStatus = status;
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                c.connected = true;
                logger.log("已连接 " + gatt.getDevice().getAddress() + "，正在发现服务…");
                c.connectedLatch.countDown();
                try {
                    if (!gatt.discoverServices()) c.discoveryLatch.countDown();
                } catch (Exception e) {
                    c.discoveryLatch.countDown();
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                boolean wasConnected = c.connected;
                c.connected = false;
                c.connectedLatch.countDown();
                c.discoveryLatch.countDown();
                Op op = c.op;
                if (op != null && !op.done) {
                    op.status = status == BluetoothGatt.GATT_SUCCESS ? 1 : status;
                    op.done = true;
                    op.latch.countDown();
                }
                if (wasConnected) logger.log("连接已断开 " + c.mac + "（status=" + status + "）");
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt gatt, int status) {
            GattConn c = conns.get(gatt.getDevice().getAddress());
            if (c == null) return;
            if (status == BluetoothGatt.GATT_SUCCESS) {
                c.discovered = true;
                rebuildServices(c, gatt);
                logger.log("服务发现完成，共 " + c.services.length() + " 个服务");
            } else {
                logger.log("服务发现失败 status=" + status);
            }
            c.discoveryLatch.countDown();
        }

        @Override
        public void onCharacteristicRead(BluetoothGatt gatt, BluetoothGattCharacteristic ch, int status) {
            finishRead(gatt, ch, status, ch.getValue());
        }

        @Override
        public void onCharacteristicRead(BluetoothGatt gatt, BluetoothGattCharacteristic ch, byte[] value, int status) {
            finishRead(gatt, ch, status, value);
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt gatt, BluetoothGattCharacteristic ch, int status) {
            finishOp(gatt, "write", status, null);
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt gatt, BluetoothGattDescriptor descriptor, int status) {
            finishOp(gatt, "desc", status, null);
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt gatt, BluetoothGattCharacteristic ch) {
            handleNotify(gatt, ch.getUuid().toString(), ch.getValue());
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt gatt, BluetoothGattCharacteristic ch, byte[] value) {
            handleNotify(gatt, ch.getUuid().toString(), value);
        }
    };

    private void finishRead(BluetoothGatt gatt, BluetoothGattCharacteristic ch, int status, byte[] value) {
        GattConn c = conns.get(gatt.getDevice().getAddress());
        if (c == null) return;
        Op op = c.op;
        if (op == null || op.done || !"read".equals(c.opKind)) return;
        op.status = status;
        op.value = value;
        op.done = true;
        op.latch.countDown();
    }

    private void finishOp(BluetoothGatt gatt, String kind, int status, byte[] value) {
        GattConn c = conns.get(gatt.getDevice().getAddress());
        if (c == null) return;
        Op op = c.op;
        if (op == null || op.done || !kind.equals(c.opKind)) return;
        op.status = status;
        op.value = value;
        op.done = true;
        op.latch.countDown();
    }

    private void handleNotify(BluetoothGatt gatt, String uuid, byte[] value) {
        GattConn c = conns.get(gatt.getDevice().getAddress());
        if (c == null) return;
        if (!Boolean.TRUE.equals(c.subscribed.get(uuid))) return;
        JSONObject j = new JSONObject();
        try {
            j.put("hex", hex(value));
            j.put("text", printable(value));
            j.put("time", System.currentTimeMillis());
            JSONObject old = c.latest.get(uuid);
            j.put("count", old == null ? 1 : old.optInt("count", 0) + 1);
        } catch (Exception ignored) {
        }
        c.latest.put(uuid, j);
    }

    private void rebuildServices(GattConn c, BluetoothGatt gatt) {
        JSONArray arr = new JSONArray();
        try {
            for (BluetoothGattService s : gatt.getServices()) {
                JSONObject sj = new JSONObject();
                UUID su = s.getUuid();
                sj.put("uuid", su.toString());
                sj.put("name", knownServiceName(su));
                sj.put("type", s.getType());
                JSONArray chars = new JSONArray();
                for (BluetoothGattCharacteristic ch : s.getCharacteristics()) {
                    UUID cu = ch.getUuid();
                    int p = ch.getProperties();
                    JSONObject cj = new JSONObject();
                    cj.put("uuid", cu.toString());
                    cj.put("name", knownCharName(cu));
                    cj.put("properties", p);
                    cj.put("readable", (p & BluetoothGattCharacteristic.PROPERTY_READ) != 0);
                    cj.put("writable", (p & (BluetoothGattCharacteristic.PROPERTY_WRITE
                            | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0);
                    cj.put("notify", (p & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0);
                    cj.put("indicate", (p & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0);
                    chars.put(cj);
                }
                sj.put("characteristics", chars);
                arr.put(sj);
            }
        } catch (Exception ignored) {
        }
        // 用新数组替换
        synchronized (c) {
            while (c.services.length() > 0) c.services.remove(c.services.length() - 1);
            for (int i = 0; i < arr.length(); i++) {
                try {
                    c.services.put(arr.get(i));
                } catch (Exception ignored) {
                }
            }
        }
    }

    public JSONObject connect(String mac) throws Exception {
        requireAdapter();
        if (mac == null || !BluetoothAdapter.checkBluetoothAddress(mac)) throw new IOException("蓝牙地址格式不正确");
        closeConn(mac);

        BluetoothDevice dev = adapter.getRemoteDevice(mac);
        GattConn c = new GattConn(mac);
        conns.put(mac, c);
        logger.log("正在连接 " + mac + " …");

        BluetoothGatt g;
        try {
            g = dev.connectGatt(ctx, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
        } catch (SecurityException e) {
            conns.remove(mac);
            throw new IOException("缺少蓝牙连接权限，请在手机应用里重新授权");
        }
        if (g == null) {
            conns.remove(mac);
            throw new IOException("connectGatt 返回空，无法连接");
        }
        c.gatt = g;

        boolean ok = c.connectedLatch.await(12, TimeUnit.SECONDS);
        if (!ok || !c.connected) {
            closeConn(mac);
            throw new IOException("连接失败或超时（status=" + c.lastStatus + "）。请确认设备在附近且支持 BLE，并已熄屏/被其他手机占用时重试");
        }
        boolean disc = c.discoveryLatch.await(12, TimeUnit.SECONDS);
        if (!disc || !c.discovered) {
            // 有些设备发现服务较慢，保留连接但提示
            logger.log("服务发现超时，可尝试重连");
        }

        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("mac", mac);
        String name = "";
        try {
            name = dev.getName();
        } catch (Exception ignored) {
        }
        o.put("name", name == null ? "" : name);
        o.put("services", c.services);
        return o;
    }

    private GattConn requireConn(String mac) throws IOException {
        if (mac == null) throw new IOException("缺少 mac 参数");
        GattConn c = conns.get(mac);
        if (c == null || c.gatt == null || !c.connected) throw new IOException("设备尚未连接，请先点击连接");
        return c;
    }

    private BluetoothGattCharacteristic findChar(GattConn c, String uuid) throws IOException {
        if (uuid == null) throw new IOException("缺少 char 参数");
        for (BluetoothGattService s : c.gatt.getServices()) {
            for (BluetoothGattCharacteristic ch : s.getCharacteristics()) {
                if (ch.getUuid().toString().equalsIgnoreCase(uuid)) return ch;
            }
        }
        throw new IOException("未找到特征 " + uuid);
    }

    public JSONObject read(String mac, String uuid) throws Exception {
        GattConn c = requireConn(mac);
        synchronized (c) {
            BluetoothGattCharacteristic ch = findChar(c, uuid);
            int props = ch.getProperties();
            if ((props & BluetoothGattCharacteristic.PROPERTY_READ) == 0) {
                throw new IOException("该特征不支持读取（可能只支持通知/写入）");
            }
            Op op = new Op();
            c.opKind = "read";
            c.op = op;
            boolean started = c.gatt.readCharacteristic(ch);
            if (!started) {
                c.op = null;
                throw new IOException("发起读取失败（上一次操作可能尚未结束）");
            }
            boolean got = op.latch.await(6, TimeUnit.SECONDS);
            c.op = null;
            if (!got) throw new IOException("读取超时");
            if (op.status != BluetoothGatt.GATT_SUCCESS) throw new IOException("读取失败 status=" + op.status);
            byte[] v = op.value != null ? op.value : ch.getValue();
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("hex", hex(v));
            o.put("text", printable(v));
            o.put("length", v == null ? 0 : v.length);
            return o;
        }
    }

    public JSONObject write(String mac, String uuid, String hexStr, boolean noResponse) throws Exception {
        GattConn c = requireConn(mac);
        byte[] data = parseHex(hexStr);
        if (data.length > 512) throw new IOException("单次写入最多 512 字节（默认 MTU 下单包通常为 20 字节）");
        synchronized (c) {
            BluetoothGattCharacteristic ch = findChar(c, uuid);
            int props = ch.getProperties();
            boolean canWrite = (props & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0;
            boolean canWriteNoResp = (props & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0;
            if (!canWrite && !canWriteNoResp) throw new IOException("该特征不支持写入");
            int writeType;
            if (noResponse) {
                if (!canWriteNoResp) throw new IOException("该特征不支持无响应写入，请改用「带响应写入」");
                writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE;
            } else {
                if (canWrite) writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT;
                else writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE;
            }

            Op op = new Op();
            c.opKind = "write";
            c.op = op;
            boolean started;
            if (Build.VERSION.SDK_INT >= 33) {
                started = c.gatt.writeCharacteristic(ch, data, writeType) == 0;
            } else {
                ch.setWriteType(writeType);
                ch.setValue(data);
                started = c.gatt.writeCharacteristic(ch);
            }
            if (!started) {
                c.op = null;
                throw new IOException("发起写入失败（上一次操作可能尚未结束）");
            }
            boolean got = op.latch.await(writeType == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE ? 3 : 6, TimeUnit.SECONDS);
            c.op = null;
            if (!got && writeType != BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) throw new IOException("写入超时");
            if (got && op.status != BluetoothGatt.GATT_SUCCESS) throw new IOException("写入失败 status=" + op.status);
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("bytes", data.length);
            return o;
        }
    }

    public JSONObject setNotify(String mac, String uuid, boolean enable) throws Exception {
        GattConn c = requireConn(mac);
        synchronized (c) {
            BluetoothGattCharacteristic ch = findChar(c, uuid);
            boolean hasNotify = (ch.getProperties() & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0;
            boolean hasIndicate = (ch.getProperties() & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0;
            if (enable && !hasNotify && !hasIndicate) throw new IOException("该特征不支持通知/指示");
            BluetoothGattDescriptor cccd = ch.getDescriptor(CCCD_UUID);
            if (enable && cccd == null) throw new IOException("该特征没有 CCCD 描述符，无法开启订阅");

            boolean enableLocal = c.gatt.setCharacteristicNotification(ch, enable);
            if (!enableLocal) throw new IOException("setCharacteristicNotification 失败");

            if (cccd != null) {
                byte[] value = enable
                        ? (hasNotify ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE : BluetoothGattDescriptor.ENABLE_INDICATION_VALUE)
                        : BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE;
                Op op = new Op();
                c.opKind = "desc";
                c.op = op;
                boolean started;
                if (Build.VERSION.SDK_INT >= 33) {
                    started = c.gatt.writeDescriptor(cccd, value) == 0;
                } else {
                    cccd.setValue(value);
                    started = c.gatt.writeDescriptor(cccd);
                }
                if (!started) {
                    c.op = null;
                    throw new IOException("写入 CCCD 失败（上一次操作可能尚未结束）");
                }
                boolean got = op.latch.await(6, TimeUnit.SECONDS);
                c.op = null;
                if (!got) throw new IOException("开启/关闭订阅超时");
                if (op.status != BluetoothGatt.GATT_SUCCESS) throw new IOException("设置订阅失败 status=" + op.status);
            }

            String key = ch.getUuid().toString();
            if (enable) {
                c.subscribed.put(key, true);
                JSONObject blank = new JSONObject();
                blank.put("count", 0);
                blank.put("hex", "");
                blank.put("text", "");
                blank.put("time", 0);
                c.latest.put(key, blank);
                logger.log("已订阅通知 " + shortUuid(key));
            } else {
                c.subscribed.remove(key);
                c.latest.remove(key);
                logger.log("已取消订阅 " + shortUuid(key));
            }
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("enabled", enable);
            return o;
        }
    }

    public JSONObject value(String mac, String uuid) throws Exception {
        GattConn c = conns.get(mac);
        JSONObject o = new JSONObject();
        if (c == null || uuid == null) {
            o.put("ok", true);
            o.put("count", 0);
            return o;
        }
        JSONObject j = uuid == null ? null : c.latest.get(uuid.toLowerCase(Locale.US));
        if (j == null) {
            o.put("ok", true);
            o.put("count", 0);
            return o;
        }
        o.put("ok", true);
        o.put("count", j.optInt("count", 0));
        o.put("hex", j.optString("hex", ""));
        o.put("text", j.optString("text", ""));
        o.put("time", j.optLong("time", 0));
        return o;
    }

    public JSONObject disconnect(String mac) throws Exception {
        closeConn(mac);
        logger.log("已断开 " + mac);
        JSONObject o = new JSONObject();
        o.put("ok", true);
        return o;
    }

    private void closeConn(String mac) {
        GattConn c = conns.remove(mac);
        if (c == null) return;
        try {
            if (c.gatt != null) {
                c.gatt.disconnect();
                c.gatt.close();
            }
        } catch (Exception ignored) {
        }
        Op op = c.op;
        if (op != null && !op.done) {
            op.done = true;
            op.latch.countDown();
        }
    }

    public void destroy() {
        for (String mac : new ArrayList<>(conns.keySet())) closeConn(mac);
    }

    // ------------------------------------------------------------------ 工具

    private static JSONObject putError(JSONObject o, Exception e) {
        try {
            o.put("ok", false);
            o.put("error", e.getMessage() == null ? e.toString() : e.getMessage());
        } catch (Exception ignored) {
        }
        return o;
    }

    public static String hex(byte[] v) {
        if (v == null) return "";
        StringBuilder sb = new StringBuilder(v.length * 2);
        for (byte b : v) sb.append(String.format(Locale.US, "%02x", b & 0xff));
        return sb.toString();
    }

    public static byte[] parseHex(String s) throws IOException {
        if (s == null) return new byte[0];
        String t = s.replace(" ", "").replace("0x", "").replace("0X", "").replace("\n", "").replace("\r", "");
        if (t.length() % 2 != 0) throw new IOException("十六进制长度必须是偶数");
        if (!t.matches("[0-9a-fA-F]*")) throw new IOException("包含非十六进制字符");
        byte[] out = new byte[t.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(t.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    public static String printable(byte[] v) {
        if (v == null || v.length == 0) return "";
        String s = new String(v, StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\n' || ch == '\r' || ch == '\t' || (ch >= 0x20 && ch != 0x7f && ch != 0xfffd)) sb.append(ch);
            else sb.append('.');
        }
        return sb.toString();
    }

    public static String shortUuid(String u) {
        if (u == null) return "";
        String s = u.toLowerCase(Locale.US);
        if (s.startsWith("0000") && s.endsWith("-0000-1000-8000-00805f9b34fb")) return s.substring(4, 8);
        return s;
    }

    private static String knownServiceName(UUID u) {
        String s = u.toString().toLowerCase(Locale.US);
        switch (s) {
            case "00001800-0000-1000-8000-00805f9b34fb": return "通用访问";
            case "00001801-0000-1000-8000-00805f9b34fb": return "通用属性";
            case "0000180a-0000-1000-8000-00805f9b34fb": return "设备信息";
            case "0000180f-0000-1000-8000-00805f9b34fb": return "电池服务";
            case "00001812-0000-1000-8000-00805f9b34fb": return "人机接口(HID)";
            case "0000ffe0-0000-1000-8000-00805f9b34fb": return "透传服务(FFE0)";
            case "0000fff0-0000-1000-8000-00805f9b34fb": return "厂商自定义(FFF0)";
            default: return "";
        }
    }

    private static String knownCharName(UUID u) {
        String s = u.toString().toLowerCase(Locale.US);
        switch (s) {
            case "00002a00-0000-1000-8000-00805f9b34fb": return "设备名称";
            case "00002a01-0000-1000-8000-00805f9b34fb": return "外观";
            case "00002a19-0000-1000-8000-00805f9b34fb": return "电量";
            case "00002a29-0000-1000-8000-00805f9b34fb": return "厂商名称";
            case "00002a24-0000-1000-8000-00805f9b34fb": return "型号";
            case "00002a25-0000-1000-8000-00805f9b34fb": return "序列号";
            case "00002a26-0000-1000-8000-00805f9b34fb": return "固件版本";
            case "0000ffe1-0000-1000-8000-00805f9b34fb": return "透传特征(FFE1)";
            case "0000fff1-0000-1000-8000-00805f9b34fb": return "FFF1";
            case "0000fff2-0000-1000-8000-00805f9b34fb": return "FFF2";
            default: return "";
        }
    }
}
