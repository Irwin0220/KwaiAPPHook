package com.yarrd.relay;

import android.app.Activity;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

public class MainActivity extends Activity {

    /** 落地页地址（渠道码可按需改） */
    private static final String PAGE_URL = "https://tk16.uk/?c=f8016a3b4f42d2cdf517d6a4";

    private WebView web;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setSupportZoom(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setUserAgentString(s.getUserAgentString());

        web.addJavascriptInterface(new Bridge(), "BoloRelay");
        web.setWebViewClient(new WebViewClient());
        setContentView(web);
        web.loadUrl(PAGE_URL);
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }

    /**
     * 页面通过 window.BoloRelay.post(...) 调到这里。
     * 只转发 url/body/headers，不做任何业务判断。
     */
    public class Bridge {

        @JavascriptInterface
        public String ping() {
            return "{\"ok\":true,\"app\":\"bolo\"}";
        }

        @JavascriptInterface
        public String post(String json) {
            JSONObject out = new JSONObject();
            try {
                JSONObject req = new JSONObject(json);
                String url = req.optString("url", "");
                String body = req.optString("body", "");
                JSONObject headers = req.optJSONObject("headers");
                int timeout = req.optInt("timeout", 25);
                if (url.length() == 0) {
                    out.put("ok", false);
                    out.put("text", "url 为空");
                    return out.toString();
                }
                return RelayCore.post(url, body, headers, timeout).toString();
            } catch (Throwable t) {
                try {
                    out.put("ok", false);
                    out.put("status", 0);
                    out.put("text", t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage()));
                } catch (Exception ignored) {
                }
                return out.toString();
            }
        }
    }
}
