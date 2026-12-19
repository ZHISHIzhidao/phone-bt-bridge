package com.btbridge.phone;

import android.content.Context;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 只监听 127.0.0.1:8765 的极简 HTTP 服务。
 * 电脑通过 `adb reverse tcp:8765 tcp:8765` 把 PC 的 127.0.0.1:8765 转发到手机这里。
 */
public class BridgeServer {

    private final Context ctx;
    private final BleManager ble;
    private final BleManager.Logger logger;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private ServerSocket server;
    private volatile boolean running = false;
    private Thread acceptThread;

    public BridgeServer(Context ctx, BleManager ble, BleManager.Logger logger) {
        this.ctx = ctx.getApplicationContext();
        this.ble = ble;
        this.logger = logger;
    }

    public void start() throws IOException {
        if (running) return;
        server = new ServerSocket();
        server.setSoTimeout(0);
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), BridgeService.PORT), 16);
        running = true;
        acceptThread = new Thread(() -> {
            while (running) {
                try {
                    final Socket s = server.accept();
                    s.setSoTimeout(30000);
                    pool.execute(() -> handle(s));
                } catch (IOException e) {
                    if (running) logger.log("accept 异常: " + e.getMessage());
                }
            }
        }, "btbridge-accept");
        acceptThread.start();
        logger.log("HTTP 服务已启动：127.0.0.1:" + BridgeService.PORT);
    }

    public void stop() {
        running = false;
        try {
            if (server != null) server.close();
        } catch (Exception ignored) {
        }
        pool.shutdownNow();
    }

    // ------------------------------------------------------------------ 连接处理

    private void handle(Socket socket) {
        try (Socket s = socket) {
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = new BufferedOutputStream(s.getOutputStream());

            String reqLine = readLine(in);
            if (reqLine == null || reqLine.isEmpty()) return;
            String[] parts = reqLine.split(" ");
            if (parts.length < 2) return;
            String method = parts[0].toUpperCase(Locale.US);
            String target = parts[1];

            Map<String, String> headers = new HashMap<>();
            String line;
            int headerCount = 0;
            while ((line = readLine(in)) != null && !line.isEmpty() && headerCount++ < 100) {
                int idx = line.indexOf(':');
                if (idx > 0) headers.put(line.substring(0, idx).trim().toLowerCase(Locale.US), line.substring(idx + 1).trim());
            }
            int contentLen = 0;
            try {
                contentLen = Integer.parseInt(headers.getOrDefault("content-length", "0"));
            } catch (Exception ignored) {
            }
            if (contentLen > 0 && contentLen <= (1 << 20)) {
                byte[] skip = new byte[contentLen];
                readFully(in, skip);
            }

            String path = target;
            String queryStr = "";
            int q = target.indexOf('?');
            if (q >= 0) {
                path = target.substring(0, q);
                queryStr = target.substring(q + 1);
            }
            Map<String, String> params = parseQuery(queryStr);

            if ("OPTIONS".equals(method)) {
                respond(out, 204, "text/plain; charset=utf-8", new byte[0]);
                return;
            }

            if ("GET".equals(method) && ("/".equals(path) || "/index.html".equals(path))) {
                byte[] html = readAsset("ui.html");
                if (html == null) {
                    respond(out, 500, "text/plain; charset=utf-8", "ui.html missing".getBytes(StandardCharsets.UTF_8));
                } else {
                    respond(out, 200, "text/html; charset=utf-8", html);
                }
                return;
            }

            JSONObject resp;
            try {
                resp = route(method, path, params);
            } catch (Exception e) {
                resp = new JSONObject();
                resp.put("ok", false);
                resp.put("error", e.getMessage() == null ? e.toString() : e.getMessage());
            }
            respond(out, 200, "application/json; charset=utf-8", resp.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    private JSONObject route(String method, String path, Map<String, String> p) throws Exception {
        JSONObject o = new JSONObject();
        String mac = p.get("mac");
        String ch = p.get("char");
        switch (path) {
            case "/api/status": {
                o = ble.status();
                o.put("serverTime", System.currentTimeMillis());
                return o;
            }
            case "/api/scan": {
                String mode = p.getOrDefault("mode", "ble");
                int sec = parseInt(p.get("seconds"), 6);
                if ("classic".equals(mode)) return ble.scanClassic(sec);
                return ble.scanBle(sec);
            }
            case "/api/bonded":
                return ble.bonded();
            case "/api/connect":
                return ble.connect(mac);
            case "/api/disconnect":
                return ble.disconnect(mac);
            case "/api/read":
                return ble.read(mac, ch);
            case "/api/write": {
                String hex = p.get("hex");
                if (hex == null) hex = "";
                boolean noResp = "1".equals(p.get("noresp")) || "true".equalsIgnoreCase(p.get("noresp"));
                return ble.write(mac, ch, hex, noResp);
            }
            case "/api/notify": {
                boolean enable = !("0".equals(p.get("enable")) || "false".equalsIgnoreCase(p.get("enable")));
                return ble.setNotify(mac, ch, enable);
            }
            case "/api/value":
                return ble.value(mac, ch);
            case "/api/bond":
                return ble.bond(mac);
            default:
                o.put("ok", false);
                o.put("error", "未知接口: " + path);
                return o;
        }
    }

    // ------------------------------------------------------------------ HTTP 工具

    private static void respond(OutputStream out, int code, String contentType, byte[] body) throws IOException {
        String status;
        if (code == 200) status = "OK";
        else if (code == 204) status = "No Content";
        else if (code == 400) status = "Bad Request";
        else if (code == 404) status = "Not Found";
        else status = "Internal Server Error";
        String head = "HTTP/1.1 " + code + " " + status + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Access-Control-Allow-Headers: Content-Type\r\n"
                + "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') buf.write(b);
            if (buf.size() > 16384) break;
        }
        if (b == -1 && buf.size() == 0) return null;
        return new String(buf.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void readFully(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) break;
            off += n;
        }
    }

    private static Map<String, String> parseQuery(String qs) {
        Map<String, String> m = new HashMap<>();
        if (qs == null || qs.isEmpty()) return m;
        for (String pair : qs.split("&")) {
            if (pair.isEmpty()) continue;
            int i = pair.indexOf('=');
            try {
                if (i >= 0) {
                    m.put(URLDecoder.decode(pair.substring(0, i), "UTF-8"),
                            URLDecoder.decode(pair.substring(i + 1), "UTF-8"));
                } else {
                    m.put(URLDecoder.decode(pair, "UTF-8"), "");
                }
            } catch (Exception ignored) {
            }
        }
        return m;
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return def;
        }
    }

    private byte[] readAsset(String name) {
        try (InputStream is = ctx.getAssets().open(name)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }
}
