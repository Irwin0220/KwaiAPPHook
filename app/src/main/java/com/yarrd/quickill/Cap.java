package com.yarrd.quickill;

import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.net.URL;
import java.net.URLConnection;
import java.util.Map;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 最小化抓包 —— 只挂框架层，不做任何类加载拦截。
 *
 * 目标：抓到运营商 SDK（com.unicom.online.account.kernel）发出的请求。
 * SDK 的网络走蜂窝绑定，okhttp hook 看不见，但 java.net.URL 是框架层，绕不过。
 *
 * 刻意不做的事：
 *   ✗ 全局 hook ClassLoader.loadClass  —— 会导致 App 卡死在运营商登录页（已实测）
 *   ✗ hook WebView 相关              —— 对运营商授权链路无帮助
 */
public final class Cap {

    /** 设备标识，从 FormBody 公共参数里顺手抓下来 */
    static volatile String DID = "";
    static volatile String EGID = "";


    private static final String TAG = "QUICKCAP";
    private static final File OUT = new File("/data/local/tmp/quickcap.log");

    public static synchronized void w(String s) {
        Log.i(TAG, s);
        try (FileWriter fw = new FileWriter(OUT, true)) { fw.write(s); fw.write("\n"); } catch (Throwable ignored) {}
    }

    /** true = 记录全部接口；false = 只记评论 + 鉴权相关（默认，避免日志膨胀） */
    static final boolean CAP_ALL = false;

    /** 评论相关 URL 判定 */
    static boolean isComment(String u) {
        if (u == null) return false;
        String l = u.toLowerCase();
        return l.contains("/comment")
                || l.contains("comment/list")
                || l.contains("photo/comment")
                || l.contains("/reply")
                || l.contains("comment/photo");
    }

    /**
     * 鉴权相关 URL 判定 —— 抓 api_client_salt（salt）的来源。
     * 登录/刷新响应里含 kuaishou.api_client_salt，这是 token----salt----did----egid----api_st
     * 里第二段 salt 的唯一来源。
     */
    static boolean isAuth(String u) {
        if (u == null) return false;
        String l = u.toLowerCase();
        return l.contains("/user/login")
                || l.contains("/user/refresh")
                || l.contains("/user/authorize")
                || l.contains("refreshtoken")
                || l.contains("/passport/")
                || l.contains("/user/token")
                || l.contains("/n/user/")
                || l.contains("/n/passport/")
                || l.contains("client_salt")
                || l.contains("/user/info")
                // 运营商取号：电信 id6.me / open.e.189.cn / api-e189.21cn.com，
                // 联通 enrichgw/wosms/nisportal，移动 cmpassport
                || l.contains("189.cn")
                || l.contains("21cn.com")
                || l.contains("id6.me")
                || l.contains("chinatelecom")
                || l.contains("wosms")
                || l.contains("enrichgw")
                || l.contains("nisportal")
                || l.contains("10010.com")
                || l.contains("cmpassport")
                || l.contains("/mobile/uaid")
                || l.contains("mobilequick")
                || l.contains("/login/token");
    }

    /**
     * 读 okhttp RequestBody 内容。
     * 优先用 FormBody 的公开 API（name/value），比 okio.Buffer 稳——
     * 快手里 okio.Buffer 往往在另一个 ClassLoader，取不到。
     */
    static String bodyToStr(Object body) {
        // ① FormBody：size() / name(i) / value(i)
        try {
            Object sz = XposedHelpers.callMethod(body, "size");
            if (sz instanceof Integer) {
                int n = (Integer) sz;
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < n; i++) {
                    Object nm = XposedHelpers.callMethod(body, "name", i);
                    Object vl = XposedHelpers.callMethod(body, "value", i);
                    if (i > 0) sb.append('&');
                    sb.append(nm).append('=').append(vl);
                }
                if (sb.length() > 0) return sb.toString();
            }
        } catch (Throwable ignored) {}
        // ② 兜底：okio.Buffer（用 body 自己的 ClassLoader）
        try {
            Class<?> bufCls = XposedHelpers.findClass("okio.Buffer", body.getClass().getClassLoader());
            Object buf = bufCls.getDeclaredConstructor().newInstance();
            XposedHelpers.callMethod(body, "writeTo", buf);
            return String.valueOf(XposedHelpers.callMethod(buf, "readUtf8"));
        } catch (Throwable ignored) {}
        return body.toString();
    }

    private static volatile boolean WIREFIRED = false;

    /** 全局一次性：等插件 loader 里出现 okhttp/Cronet 类时再挂登录抓包 */
    private static void watchLoadersOnce() {
        if (WIREFIRED) return;
        WIREFIRED = true;
        // 不再 hook ClassLoader.loadClass（全 App 高频路径，拖死 App）。
        // okhttp / Cronet 都在主 dex，直接用主 loader 找一次即可；
        // 插件 loader 由 Sdk.install 的 hookSdk 负责。
        try {
            Class<?> k = XposedHelpers.findClass("aegon.chrome.net.impl.CronetUrlRequest", MAIN_CL);
            XposedBridge.hookAllConstructors(k, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam q) {
                    try {
                        for (Object a : q.args) {
                            if (a instanceof String) {
                                String s2 = (String) a;
                                if (s2.length() > 10 && isAuth(s2)) w("[CRONET] " + s2);
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            });
            w("hook Cronet ctor ok");
        } catch (Throwable t) { w("hook Cronet ctor failed: " + t); }
    }

    public static void install(ClassLoader cl) {
        MAIN_CL = cl;
        w("=== Cap(minimal) installed ===");
        watchLoadersOnce();

        // 只保留 2 个 hook，且都在最前面按 URL 过滤。
        // 之前 hook 了 MessageDigest / Signature / URL.openConnection /
        // HttpURLConnection / ClassLoader，这些是 App 高频路径，
        // 每次加密、每次建连接都要过一次 Xposed，直接把 App 拖死，
        // 一键登录连 711 都到不了。全部删掉。

        // ① okhttp 请求：URL + 头 + body
        try {
            Class<?> b = XposedHelpers.findClass("okhttp3.Request$Builder", cl);
            XposedBridge.hookAllMethods(b, "build", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object req = p.getResult();
                        if (req == null) return;
                        String u = String.valueOf(XposedHelpers.callMethod(req, "url"));
                        if (!isAuth(u)) return;
                        w("[REQ] " + u);
                        try {
                            Object hh = XposedHelpers.callMethod(req, "headers");
                            w("    H " + String.valueOf(hh).replace('\n', '|'));
                        } catch (Throwable ignored) {}
                        try {
                            Object body = XposedHelpers.callMethod(req, "body");
                            if (body != null) w("    B " + bodyToStr(body));
                        } catch (Throwable ignored) {}
                    } catch (Throwable ignored) {}
                }
            });
            w("hook okhttp req ok");
        } catch (Throwable t) { w("hook okhttp req failed: " + t); }

        // ② okhttp 响应：只对运营商/登录 URL 读 body
        try {
            Class<?> chain = XposedHelpers.findClass("okhttp3.internal.http.RealInterceptorChain", cl);
            XposedBridge.hookAllMethods(chain, "proceed", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object resp = p.getResult();
                        if (resp == null) return;
                        Object req = XposedHelpers.callMethod(resp, "request");
                        String u = String.valueOf(XposedHelpers.callMethod(req, "url"));
                        if (!isAuth(u)) return;
                        int code = (Integer) XposedHelpers.callMethod(resp, "code");
                        String body = "";
                        try {
                            Object peek = XposedHelpers.callMethod(resp, "peekBody", 200000L);
                            body = String.valueOf(XposedHelpers.callMethod(peek, "string"));
                        } catch (Throwable ignored) {}
                        w("[RESP " + code + "] " + u);
                        w("    R " + body);
                    } catch (Throwable ignored) {}
                }
            });
            w("hook okhttp resp ok");
        } catch (Throwable t) { w("hook okhttp resp failed: " + t); }

        // ③ 只抓 getOpenId 的 sign 输入：MessageDigest 每次 update 都看一眼，
        //    但只有输入里含 clientId=8237710421 才记录 —— 极低频，不影响 App。
        try {
            Class<?> md = Class.forName("java.security.MessageDigest");
            XposedBridge.hookAllMethods(md, "update", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (p.args == null || p.args.length < 1) return;
                        Object a0 = p.args[0];
                        if (!(a0 instanceof byte[])) return;
                        byte[] b = (byte[]) a0;
                        if (b.length < 16 || b.length > 1024) return;
                        String s = new String(b, "UTF-8");
                        if (!s.contains("8237710421")) return;
                        w("[CT-SIGNIN] len=" + b.length + " " + s);
                    } catch (Throwable ignored) {}
                }
            });
            w("hook MessageDigest(CT) ok");
        } catch (Throwable t) { w("hook MessageDigest(CT) failed: " + t); }
    }

    private static volatile ClassLoader MAIN_CL = null;
    private static final java.util.Set<String> NET_HOOKED = java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    /**
     * 对任意 ClassLoader 挂一份网络抓取（插件 loader 里的 okhttp / Cronet 与主 loader 不是同一个类）。
     * 只关心登录接口：mobileQuick / login/token。
     */


    private static final java.util.Set<String> SDK_HOOKED = java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    /** hook 运营商 SDK 的 token 解析器 */


    private static String mhash(XC_MethodHook.MethodHookParam q) {
        return String.valueOf(q.method != null ? ((java.lang.reflect.Method) q.method).getName() : "?");
    }


    private static String readInject() {
        try {
            byte[] buf = java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("/data/local/tmp/inject_token.txt"));
            String s = new String(buf, "UTF-8").trim();
            return s.length() == 64 ? s : null;
        } catch (Throwable t) { return null; }
    }


    private static final java.util.Map<Integer, String> SIGN_DATA =
            java.util.Collections.synchronizedMap(new java.util.HashMap<Integer, String>());

    private static String readFile(String path) {
        try {
            byte[] b = java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path));
            String v = new String(b, "UTF-8").trim();
            return v.isEmpty() ? null : v;
        } catch (Throwable t) { return null; }
    }
}
