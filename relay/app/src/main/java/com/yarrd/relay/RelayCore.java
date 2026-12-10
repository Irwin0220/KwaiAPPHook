package com.yarrd.relay;

import org.json.JSONObject;

import java.util.Iterator;
import java.util.concurrent.TimeUnit;

import okhttp3.Headers;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

public final class RelayCore {

    private static final MediaType FORM =
            MediaType.parse("application/x-www-form-urlencoded; charset=utf-8");

    private static volatile OkHttpClient CLIENT = null;

    private RelayCore() {}

    private static OkHttpClient client(int timeoutSec) {
        OkHttpClient c = CLIENT;
        if (c == null || c.readTimeoutMillis() != timeoutSec * 1000) {
            c = new OkHttpClient.Builder()
                    .connectTimeout(timeoutSec, TimeUnit.SECONDS)
                    .readTimeout(timeoutSec, TimeUnit.SECONDS)
                    .writeTimeout(timeoutSec, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(true)
                    .build();
            CLIENT = c;
        }
        return c;
    }

    public static JSONObject post(String url, String body, JSONObject headers, int timeoutSec) {
        JSONObject out = new JSONObject();
        try {
            Request.Builder rb = new Request.Builder().url(url);
            if (headers != null) {
                Iterator<String> it = headers.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    String v = headers.optString(k, "");
                    if (v.length() > 0) {
                        rb.addHeader(k, v);
                    }
                }
            }
            RequestBody reqBody = RequestBody.create(body == null ? "" : body, FORM);
            rb.post(reqBody);
            rb.header("Connection", "keep-alive");

            Response resp = client(timeoutSec).newCall(rb.build()).execute();
            int code = resp.code();
            String proto = resp.protocol().toString();
            Headers hs = resp.headers();
            ResponseBody b = resp.body();
            String text = b == null ? "" : b.string();

            out.put("status", code);
            out.put("text", text);
            out.put("proto", proto);
            String seen = hs.get("X-KSClient-IP");
            if (seen != null) {
                out.put("clientIp", seen);
            }
            out.put("ok", true);
            resp.close();
        } catch (Throwable t) {
            try {
                out.put("ok", false);
                out.put("status", 0);
                out.put("text", t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage()));
            } catch (Exception ignored) {
            }
        }
        return out;
    }
}
