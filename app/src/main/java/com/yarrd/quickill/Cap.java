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
        try {
            XposedBridge.hookAllMethods(ClassLoader.class, "loadClass", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (p.getResult() == null || p.getThrowable() != null) return;
                        Class<?> k = (Class<?>) p.getResult();
                        String n = k.getName();
                        if ("okhttp3.Request$Builder".equals(n)) {
                            XposedBridge.hookAllMethods(k, "build", new XC_MethodHook() {
                                @Override protected void afterHookedMethod(MethodHookParam q) {
                                    try {
                                        Object req = q.getResult();
                                        String u = String.valueOf(XposedHelpers.callMethod(req, "url"));
                                        if (u.contains("login/mobileQuick") || u.contains("login/token")) {
                                            w("[NET-OK] " + u);
                                            w("      H " + String.valueOf(XposedHelpers.callMethod(req, "headers")).replace('\n', '|'));
                                            Object body = XposedHelpers.callMethod(req, "body");
                                            if (body != null) w("      B " + bodyToStr(body));
                                        }
                                    } catch (Throwable ignored) {}
                                }
                            });
                        } else if ("aegon.chrome.net.impl.CronetUrlRequest".equals(n)) {
                            XposedBridge.hookAllConstructors(k, new XC_MethodHook() {
                                @Override protected void afterHookedMethod(MethodHookParam q) {
                                    try {
                                        for (Object a : q.args) {
                                            if (a instanceof String) {
                                                String s2 = (String) a;
                                                if (s2.length() > 10 && (s2.contains("ksapisrv") || s2.contains("login")))
                                                    w("[CRONET-URL] " + s2);
                                            }
                                        }
                                    } catch (Throwable ignored) {}
                                }
                            });
                        }
                    } catch (Throwable ignored) {}
                }
            });
            w("watchLoadersOnce ok");
        } catch (Throwable t) { w("watchLoadersOnce failed: " + t); }
    }

    public static void install(ClassLoader cl) {
        MAIN_CL = cl;
        w("=== Cap(minimal) installed ===");
        watchLoadersOnce();

        // ① 框架层：所有 URLConnection 都从 URL.openConnection 走
        try {
            Class<?> u = URL.class;
            XposedBridge.hookAllMethods(u, "openConnection", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        w("[URL] " + String.valueOf(p.thisObject));
                    } catch (Throwable ignored) {}
                }
            });
            w("hook URL.openConnection ok");
        } catch (Throwable t) { w("hook URL.openConnection failed: " + t); }

        // ② 请求头
        try {
            Class<?> h = java.net.HttpURLConnection.class;
            XposedBridge.hookAllMethods(h, "setRequestProperty", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        String k = String.valueOf(p.args[0]), v = String.valueOf(p.args[1]);
                        if (!k.equalsIgnoreCase("Content-Type") && !k.equalsIgnoreCase("Content-Length")
                                && !k.equalsIgnoreCase("Host") && !k.equalsIgnoreCase("Accept-Encoding"))
                            w("      H " + k + ": " + v);
                    } catch (Throwable ignored) {}
                }
            });
            XposedBridge.hookAllMethods(h, "getResponseCode", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    try { w("      RC " + p.getResult()); } catch (Throwable ignored) {}
                }
            });
            w("hook HttpURLConnection ok");
        } catch (Throwable t) { w("hook HttpURLConnection failed: " + t); }

        // ③ okhttp（App 自己的 API 请求）
        //    评论接口全量记录（URL + 头 + FormBody 参数 + 响应体）
        //    其它接口默认不记，避免日志膨胀到 64MB
        try {
            Class<?> b = XposedHelpers.findClass("okhttp3.Request$Builder", cl);
            XposedBridge.hookAllMethods(b, "build", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object req = p.getResult();
                        String u = String.valueOf(XposedHelpers.callMethod(req, "url"));
                        if (!isComment(u) && !isAuth(u) && !CAP_ALL) return;
                        w("[OKREQ] " + u);
                        try {
                            Object hh = XposedHelpers.callMethod(req, "headers");
                            w("      H " + String.valueOf(hh).replace('\n', '|'));
                        } catch (Throwable ignored) {}
                        Object body = XposedHelpers.callMethod(req, "body");
                        if (body != null) w("      B " + bodyToStr(body));
                    } catch (Throwable ignored) {}
                }
            });
            w("hook okhttp build ok");
        } catch (Throwable t) { w("hook okhttp failed: " + t); }

        // ③d 抓 FragmentType.getType() —— 直接观测「作品/点赞/收藏」tab 对应的枚举值
        try {
            Class<?> ft = XposedHelpers.findClass(
                    "com.yxcorp.gifshow.video.comment.fragment.FragmentType", cl);
            XposedBridge.hookAllMethods(ft, "getType", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object r = p.getResult();
                        String name = String.valueOf(p.thisObject);
                        w("[FRAGTYPE] enum=" + name + " type=" + r);
                    } catch (Throwable ignored) {}
                }
            });
            w("hook FragmentType.getType ok");
        } catch (Throwable t) { w("hook FragmentType failed: " + t); }

        // ③c 抓 __NStokensig 的输入 = sig(32hex) + salt  → 直接拿到 api_client_salt
        try {
            Class<?> md = XposedHelpers.findClass("java.security.MessageDigest", cl);
            XposedBridge.hookAllMethods(md, "update", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (p.args == null || p.args.length < 1) return;
                        Object a0 = p.args[0];
                        if (!(a0 instanceof byte[])) return;
                        byte[] b = (byte[]) a0;
                        // 记录所有 <=512 字节的可打印输入，用于反推各种 sign 算法
                        // （电信 getOpenId 的 sign 是 40 位 SHA1，输入串不长）
                        if (b.length < 8 || b.length > 512) return;
                        String s = new String(b, "UTF-8");
                        // 必须是可打印 ASCII
                        for (int i = 0; i < s.length(); i++) {
                            char c = s.charAt(i);
                            if (c < 0x20 || c > 0x7e) return;
                        }
                        // 只关心含 sign 相关字段的串
                        String l = s.toLowerCase();
                        if (!(l.contains("clientid") || l.contains("clienttype")
                                || l.contains("timestamp") || l.contains("kuaishou")
                                || l.contains("state=") || l.contains("189"))) return;
                        w("[SIGIN] len=" + b.length + " " + s);
                    } catch (Throwable ignored) {}
                }
            });
            w("hook MessageDigest.update ok");
        } catch (Throwable t) { w("hook MessageDigest failed: " + t); }

        // ③b 评论接口的响应体（proceed 后 peekBody，不影响 App）
        try {
            Class<?> chain = XposedHelpers.findClass("okhttp3.internal.http.RealInterceptorChain", cl);
            XposedBridge.hookAllMethods(chain, "proceed", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object resp = p.getResult();
                        if (resp == null) return;
                        Object req = XposedHelpers.callMethod(resp, "request");
                        String u = String.valueOf(XposedHelpers.callMethod(req, "url"));
                        if (!isComment(u) && !isAuth(u)) return;
                        int code = (Integer) XposedHelpers.callMethod(resp, "code");
                        w("[CMT-RESP " + code + "] " + u);
                        Object peek = XposedHelpers.callMethod(resp, "peekBody", 300000L);
                        w("      R " + String.valueOf(XposedHelpers.callMethod(peek, "string")));
                    } catch (Throwable ignored) {}
                }
            });
            w("hook comment response ok");
        } catch (Throwable t) { w("hook comment response failed: " + t); }


        // ⑤ 运营商 SDK（in DVA plugin dex）—— 抓 token 产出点
        try {
            for (String ln : new String[]{"dalvik.system.DexClassLoader",
                                          "dalvik.system.InMemoryDexClassLoader",
                                          "dalvik.system.PathClassLoader",
                                          "dalvik.system.BaseDexClassLoader"}) {
                try {
                    Class<?> dcl = XposedHelpers.findClass(ln, cl);
                    XposedBridge.hookAllConstructors(dcl, new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam p) {
                            try {
                                ClassLoader loader = (ClassLoader) p.thisObject;
                                w("[CL] " + loader.getClass().getSimpleName());
                                hookSdk(loader);
                                hookNet(loader);
                            } catch (Throwable ignored) {}
                        }
                    });
                } catch (Throwable ignored) {}
            }
            w("hook ClassLoader ctors ok");
        } catch (Throwable t) { w("hook DexClassLoader failed: " + t); }
        // 插件可能已经加载过，用已知 loader 再试一次
        try {
            for (java.lang.ClassLoader l : new java.lang.ClassLoader[]{
                    XposedHelpers.findClass("okhttp3.OkHttpClient", cl).getClassLoader()}) {
                hookSdk(l);
            }
        } catch (Throwable ignored) {}


        // ⑥ token 注入 + 响应抓取（核心实验：让 App 用我们的 token 发请求）
        try {
            Class<?> fb = XposedHelpers.findClass("okhttp3.FormBody$Builder", cl);
            XposedBridge.hookAllMethods(fb, "add", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        String name = String.valueOf(p.args[0]);
                        String val = String.valueOf(p.args[1]);
                        if ("publicKey".equals(name) || "raw".equals(name) || "secret".equals(name)
                                || "deviceName".equals(name) || "ispType".equals(name)) {
                            StringBuilder sb2 = new StringBuilder("[FORM] ");
                        sb2.append(name).append(" = ").append(val);
                        w(sb2.toString());
                        }
                        if ("oDid".equals(name) || "rdid".equals(name)) {
                            if (DID.isEmpty()) { DID = val; w("[DID] " + val); }
                        }
                        if ("egid".equals(name)) {
                            EGID = val;
                        }
                        if ("quickLoginToken".equals(name)) {
                            String inject = readInject();
                            w("[TOKEN-ORIG] " + p.args[1]);
                            if (inject != null && inject.length() == 64) {
                                p.args[1] = inject;
                                w("[TOKEN-INJECTED] " + inject);
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            });
            w("hook FormBody token inject ok");
        } catch (Throwable t) { w("hook FormBody inject failed: " + t); }

        try {
            Class<?> chain = XposedHelpers.findClass("okhttp3.internal.http.RealInterceptorChain", cl);
            XposedBridge.hookAllMethods(chain, "proceed", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object resp = p.getResult();
                        if (resp == null) return;
                        Object req = XposedHelpers.callMethod(resp, "request");
                        String u = String.valueOf(XposedHelpers.callMethod(req, "url"));
                        if (!u.contains("login")) return;
                        int code = (Integer) XposedHelpers.callMethod(resp, "code");
                        Object peek = XposedHelpers.callMethod(resp, "peekBody", 8000L);
                        String body = String.valueOf(XposedHelpers.callMethod(peek, "string"));
                        w("[LOGIN-RESP " + code + "] " + u.substring(0, Math.min(120, u.length())));
                        try {
                            Object hh = XposedHelpers.callMethod(req, "headers");
                            w("      HF " + String.valueOf(hh).replace('\n', '|'));
                        } catch (Throwable ignored) {}
                        w("      R " + body);
                    } catch (Throwable ignored) {}
                }
            });
            w("hook login response ok");
        } catch (Throwable t) { w("hook login response failed: " + t); }


        // ⑦ 截获 App 的 RSA 签名（框架层，任何 ClassLoader 都躲不过）
        try {
            Class<?> sig = XposedHelpers.findClass("java.security.Signature", cl);
            XposedBridge.hookAllMethods(sig, "sign", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object out = p.getResult();
                        if (!(out instanceof byte[])) return;
                        byte[] b = (byte[]) out;
                        if (b.length != 256) return;              // 只关心 RSA-2048
                        String data = SIGN_DATA.remove(System.identityHashCode(p.thisObject));
                        String hex = android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP);
                        w("[SIGN] data=" + (data == null ? "?" : data) + " secret=" + hex);
                    } catch (Throwable ignored) {}
                }
            });
            XposedBridge.hookAllMethods(sig, "update", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (p.args != null && p.args.length > 0 && p.args[0] instanceof byte[]) {
                            SIGN_DATA.put(System.identityHashCode(p.thisObject),
                                new String((byte[]) p.args[0], "UTF-8"));
                        }
                    } catch (Throwable ignored) {}
                }
            });
            w("hook java.security.Signature ok");
        } catch (Throwable t) { w("hook Signature failed: " + t); }


        // ⑧ 整条请求替换：把 mobileQuick 换成本地文件里的 URL+body，由 App 的栈发出
        try {
            Class<?> b = XposedHelpers.findClass("okhttp3.Request$Builder", cl);
            XposedBridge.hookAllMethods(b, "build", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object req = p.getResult();
                        String u = String.valueOf(XposedHelpers.callMethod(req, "url"));
                        if (!u.contains("login/mobileQuick")) return;
                        String injUrl = readFile("/data/local/tmp/inject_url.txt");
                        String injBody = readFile("/data/local/tmp/inject_body.txt");
                        if (injUrl == null || injBody == null) return;
                        w("[REPLACE] 原始: " + u.substring(0, Math.min(80, u.length())));
                        w("[REPLACE] 替换为: " + injUrl.substring(0, Math.min(120, injUrl.length())));
                        Object nb = XposedHelpers.callMethod(req, "newBuilder");
                        XposedHelpers.callMethod(nb, "url", injUrl);
                        Object rb = null;
                        for (Class<?> rbc : new Class<?>[]{
                                XposedHelpers.findClassIfExists("okhttp3.RequestBody", cl),
                                XposedHelpers.findClassIfExists("okhttp3.RequestBody$Companion", cl)}) {
                            if (rbc == null) continue;
                            try {
                                Class<?> mt = XposedHelpers.findClass("okhttp3.MediaType", cl);
                                Object media = XposedHelpers.callStaticMethod(mt, "parse",
                                        "application/x-www-form-urlencoded");
                                for (java.lang.reflect.Method m : rbc.getDeclaredMethods()) {
                                    if (!m.getName().equals("create")) continue;
                                    Class<?>[] pt = m.getParameterTypes();
                                    if (pt.length == 2 && pt[0] == mt && pt[1] == String.class) {
                                        m.setAccessible(true);
                                        rb = m.invoke(null, media, injBody);
                                        break;
                                    }
                                }
                            } catch (Throwable ignored) {}
                            if (rb != null) break;
                        }
                        if (rb == null) throw new RuntimeException("RequestBody.create 未找到");
                        XposedHelpers.callMethod(nb, "post", rb);
                        p.setResult(XposedHelpers.callMethod(nb, "build"));
                        w("[REPLACE] done");
                    } catch (Throwable t) { w("[REPLACE-ERR] " + t); }
                }
            });
            w("hook full-request replace ok");
        } catch (Throwable t) { w("hook replace failed: " + t); }

        // ④ Cronet（App 部分请求走这里，比如 mobileQuick）
        try {
            Class<?> c = XposedHelpers.findClass("aegon.chrome.net.impl.CronetUrlRequest", cl);
            XposedBridge.hookAllMethods(c, "start", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        Object v = XposedHelpers.getObjectField(p.thisObject, "l");
                        w("[CRONET] " + String.valueOf(v));
                    } catch (Throwable ignored) {}
                }
            });
            w("hook Cronet.start ok");
        } catch (Throwable t) { w("hook Cronet failed: " + t); }
    }

    private static volatile ClassLoader MAIN_CL = null;
    private static final java.util.Set<String> NET_HOOKED = java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    /**
     * 对任意 ClassLoader 挂一份网络抓取（插件 loader 里的 okhttp / Cronet 与主 loader 不是同一个类）。
     * 只关心登录接口：mobileQuick / login/token。
     */
    private static void hookNet(final ClassLoader cl) {
        if (cl == null) return;
        final String key = String.valueOf(System.identityHashCode(cl));
        if (!NET_HOOKED.add(key)) return;
        String tag = cl.getClass().getSimpleName();
        try {
            Class<?> b = XposedHelpers.findClass("okhttp3.Request$Builder", cl);
            XposedBridge.hookAllMethods(b, "build", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object req = p.getResult();
                        String u = String.valueOf(XposedHelpers.callMethod(req, "url"));
                        if (u.contains("login/mobileQuick") || u.contains("login/token")) {
                            w("[NET-OK] " + u);
                            w("      H " + String.valueOf(XposedHelpers.callMethod(req, "headers")).replace('\n', '|'));
                            Object body = XposedHelpers.callMethod(req, "body");
                            if (body != null) w("      B " + bodyToStr(body));
                        }
                    } catch (Throwable ignored) {}
                }
            });
            w("hookNet okhttp ok " + tag);
        } catch (Throwable t) { w("hookNet okhttp none " + tag); }
        try {
            Class<?> c = XposedHelpers.findClass("aegon.chrome.net.impl.CronetUrlRequest", cl);
            XposedBridge.hookAllConstructors(c, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        for (Object a : p.args) {
                            if (a instanceof String) {
                                String s2 = (String) a;
                                if (s2.length() > 10 && (s2.contains("ksapisrv") || s2.contains("login")))
                                    w("[CRONET-URL] " + s2);
                            }
                        }
                        Object lv = XposedHelpers.getObjectField(p.thisObject, "l");
                        if (lv instanceof String && ((String) lv).length() > 10)
                            w("[CRONET-L] " + lv);
                    } catch (Throwable ignored) {}
                }
            });
            w("hookNet cronet ok " + tag);
        } catch (Throwable t) { w("hookNet cronet none " + tag); }

    }

    private static final java.util.Set<String> SDK_HOOKED = java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    /** hook 运营商 SDK 的 token 解析器 */
    private static void hookSdk(final ClassLoader loader) {
        if (loader == null) return;
        if (!SDK_HOOKED.add(String.valueOf(System.identityHashCode(loader)))) return;
        for (String name : new String[]{"i21.c_f", "com.kuaishou.growth.login.gateway.model.AuthModel"}) {
            try {
                Class<?> c = XposedHelpers.findClass(name, loader);
                w(">>> SDK class found: " + name + " in " + loader);
                for (String m : new String[]{"u", "x"}) {
                    try {
                        XposedBridge.hookAllMethods(c, m, new XC_MethodHook() {
                            @Override protected void beforeHookedMethod(MethodHookParam q) {
                                try {
                                    for (Object a : q.args) {
                                        if (a instanceof String && ((String) a).length() > 40) {
                                            w("[SDK-RESP:" + mhash(q) + "] " + a);
                                        }
                                    }
                                } catch (Throwable ignored) {}
                            }
                        });
                        w("   hook " + name + "." + m + " ok");
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable t) { w("   SDK class " + name + " not found in this loader"); }
        }
        // AuthModel 字段全量 dump
        try {
            Class<?> am = XposedHelpers.findClass("com.kuaishou.growth.login.gateway.model.AuthModel", loader);
            XposedBridge.hookAllMethods(am, "toString", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam q) {
                    try { w("[AUTHMODEL] " + q.getResult()); } catch (Throwable ignored) {}
                }
            });
            w("   hook AuthModel.toString ok");
        } catch (Throwable ignored) {}
    }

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
