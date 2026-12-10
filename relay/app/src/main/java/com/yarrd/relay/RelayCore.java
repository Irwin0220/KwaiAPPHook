package com.yarrd.relay;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Iterator;
import java.util.zip.GZIPInputStream;

public final class RelayCore {

    private RelayCore() {}

    public static JSONObject post(String url, String body, JSONObject headers, int timeoutSec) {
        JSONObject out = new JSONObject();
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setDoInput(true);
            conn.setUseCaches(false);
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(timeoutSec * 1000);
            conn.setReadTimeout(timeoutSec * 1000);

            if (headers != null) {
                Iterator<String> it = headers.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    String v = headers.optString(k, "");
                    if (v.length() > 0) {
                        conn.setRequestProperty(k, v);
                    }
                }
            }

            byte[] payload = body == null ? new byte[0] : body.getBytes("UTF-8");
            conn.setFixedLengthStreamingMode(payload.length);
            OutputStream os = conn.getOutputStream();
            os.write(payload);
            os.flush();
            os.close();

            int code = conn.getResponseCode();
            out.put("status", code);

            InputStream raw = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (raw == null) {
                out.put("text", "");
            } else {
                InputStream is = raw;
                String enc = conn.getHeaderField("Content-Encoding");
                if (enc != null && enc.toLowerCase().contains("gzip")) {
                    is = new GZIPInputStream(raw);
                }
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) {
                    bo.write(buf, 0, n);
                    if (bo.size() > 512 * 1024) {
                        break;
                    }
                }
                is.close();
                out.put("text", new String(bo.toByteArray(), "UTF-8"));
            }

            String seen = conn.getHeaderField("X-KSClient-IP");
            if (seen != null) {
                out.put("clientIp", seen);
            }
            out.put("ok", true);
        } catch (Throwable t) {
            try {
                out.put("ok", false);
                out.put("status", 0);
                out.put("text", t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage()));
            } catch (Exception ignored) {
            }
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        return out;
    }
}
