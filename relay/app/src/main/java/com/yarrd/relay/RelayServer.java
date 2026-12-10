package com.yarrd.relay;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class RelayServer {

    public static final int PORT = 19000;

    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private volatile boolean running = false;
    private ServerSocket server = null;
    private Thread acceptThread = null;

    public interface Log {
        void onLog(String line);
    }

    private Log log;

    public void setLog(Log l) {
        this.log = l;
    }

    private void emit(String s) {
        Log l = log;
        if (l != null) {
            l.onLog(s);
        }
    }

    public boolean isRunning() {
        return running;
    }

    public synchronized void start() {
        if (running) {
            return;
        }
        try {
            server = new ServerSocket(PORT, 32, InetAddress.getByName("127.0.0.1"));
            running = true;
            acceptThread = new Thread(() -> {
                emit("监听 127.0.0.1:" + PORT);
                while (running) {
                    try {
                        Socket s = server.accept();
                        pool.execute(() -> handle(s));
                    } catch (Throwable t) {
                        if (running) {
                            emit("accept 异常: " + t);
                        }
                    }
                }
                emit("服务已停止");
            });
            acceptThread.setDaemon(true);
            acceptThread.start();
        } catch (Throwable t) {
            running = false;
            emit("启动失败: " + t);
        }
    }

    public synchronized void stop() {
        running = false;
        try {
            if (server != null) {
                server.close();
            }
        } catch (Throwable ignored) {
        }
        server = null;
    }

    private void handle(Socket s) {
        try {
            s.setSoTimeout(60000);
            InputStream in = s.getInputStream();
            String head = readHead(in);
            if (head == null) {
                s.close();
                return;
            }
            String[] lines = head.split("\r\n");
            String reqLine = lines[0];
            String[] parts = reqLine.split(" ");
            String method = parts.length > 0 ? parts[0] : "";
            String path = parts.length > 1 ? parts[1] : "";

            int contentLength = 0;
            for (int i = 1; i < lines.length; i++) {
                int c = lines[i].indexOf(':');
                if (c > 0) {
                    String k = lines[i].substring(0, c).trim();
                    String v = lines[i].substring(c + 1).trim();
                    if (k.equalsIgnoreCase("Content-Length")) {
                        try {
                            contentLength = Integer.parseInt(v);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }

            if ("OPTIONS".equalsIgnoreCase(method)) {
                writeResp(s, 204, "{}", null);
                return;
            }

            if ("GET".equalsIgnoreCase(method) && path.startsWith("/ping")) {
                JSONObject o = new JSONObject();
                o.put("ok", true);
                o.put("port", PORT);
                writeResp(s, 200, o.toString(), null);
                return;
            }

            if (!"POST".equalsIgnoreCase(method)) {
                writeResp(s, 405, "{\"ok\":false}", null);
                return;
            }

            byte[] body = new byte[contentLength];
            int read = 0;
            while (read < contentLength) {
                int n = in.read(body, read, contentLength - read);
                if (n <= 0) {
                    break;
                }
                read += n;
            }

            String json = new String(body, 0, read, "UTF-8");
            JSONObject req = new JSONObject(json);
            String url = req.optString("url", "");
            String reqBody = req.optString("body", "");
            JSONObject headers = req.optJSONObject("headers");
            int timeout = req.optInt("timeout", 25);

            if (url.length() == 0) {
                writeResp(s, 400, "{\"ok\":false,\"text\":\"url 为空\"}", null);
                return;
            }

            JSONObject res = RelayCore.post(url, reqBody, headers, timeout);
            String seen = res.optString("clientIp", "");
            if (seen.length() > 0) {
                emit("出口 " + seen + " → " + res.optInt("status", 0));
            }
            writeResp(s, 200, res.toString(), null);
        } catch (Throwable t) {
            try {
                writeResp(s, 500, "{\"ok\":false,\"text\":\"" + String.valueOf(t).replace("\"", "'") + "\"}", null);
            } catch (Throwable ignored) {
            }
        } finally {
            try {
                s.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private String readHead(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        int state = 0;
        while (state < 4) {
            int b = in.read();
            if (b < 0) {
                return null;
            }
            bo.write(b);
            if ((state == 0 || state == 2) && b == '\r') {
                state++;
            } else if ((state == 1 || state == 3) && b == '\n') {
                state++;
            } else {
                state = (b == '\r') ? 1 : 0;
            }
            if (bo.size() > 65536) {
                return null;
            }
        }
        return new String(bo.toByteArray(), "UTF-8");
    }

    private void writeResp(Socket s, int code, String text, String extra) throws Exception {
        byte[] b = text.getBytes("UTF-8");
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(code).append(code == 204 ? " No Content" : " OK").append("\r\n");
        sb.append("Content-Type: application/json; charset=utf-8\r\n");
        sb.append("Access-Control-Allow-Origin: *\r\n");
        sb.append("Access-Control-Allow-Methods: POST, GET, OPTIONS\r\n");
        sb.append("Access-Control-Allow-Headers: Content-Type\r\n");
        sb.append("Access-Control-Max-Age: 600\r\n");
        sb.append("Content-Length: ").append(code == 204 ? 0 : b.length).append("\r\n");
        sb.append("Connection: close\r\n\r\n");
        OutputStream os = s.getOutputStream();
        os.write(sb.toString().getBytes("UTF-8"));
        if (code != 204) {
            os.write(b);
        }
        os.flush();
    }
}
