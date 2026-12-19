package com.yarrd.quickill;

import org.json.JSONObject;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 移动 SDK（com.cmic.sso.sdk）请求抓取 —— 只为看清 App 到底发了什么。
 *
 * 背景：服务端按 24 个字段手拼 scripAndTokenForHttps，逐个头/字段修到
 *   sdkVer → interfacever → sdkType → funcType，最后卡在「funcType非法」。
 *   而 sdk/c/c/c.java 的构造里 this.f7796a = gVar.b().toString()，
 *   说明请求体就是明文 JSON，没有加密。所以差异只能在字段值上。
 *
 * 抓这几个点：
 *   c/b/h#b()          → 明文字段（JSONObject）
 *   c/b/h#toString()   → 明文串
 *   c/b/d#b()          → 加密信封 {ver,data,userCapaid,funcType}
 *   c/c/a#a(...)       → 发出去的 URL / body / traceId
 * 加上 Cap 里已有的 okhttp 抓取，就能对照出完整请求。
 */
public final class Sdk {

    private Sdk() {
    }

    public static void install(ClassLoader cl) {
        hookHttp(cl);
        hookHeaderMap(cl);
        hookPlain(cl);
        hookEnvelope(cl);
        hookSender(cl);
        hookTelecom(cl);
        hookLoginChain(cl);
    }

    /**
     * 一键登录失败定位：只看结果，不做任何修改。
     *  ekm.q.a(z, obj, msg)   —— z=false 就是降级，msg 说明原因
     *  o.g(ctx)               —— 一键登录总开关
     *  o.h(ctx, params)       —— 环境检查（SIM/流量/系统版本）
     *  k.y(ctx, cb, params)   —— 入口
     */
    private static void hookLoginChain(final ClassLoader cl) {
        // ① ekm.q#a(boolean, Object, String)
        try {
            Class<?> q = XposedHelpers.findClass("ekm.q", cl);
            XposedBridge.hookAllMethods(q, "a", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam m) {
                    try {
                        if (m.args == null || m.args.length < 3) return;
                        Cap.w("[CT-RESULT] z=" + m.args[0] + " msg=" + m.args[2]
                          + " obj=" + (m.args[1] == null ? "null" : m.args[1].getClass().getSimpleName()));
                    } catch (Throwable ignored) {}
                }
            });
            Cap.w("hook ekm.q#a ok");
        } catch (Throwable t) { Cap.w("hook ekm.q#a failed: " + t); }

        // ② o.g / o.h
        try {
            Class<?> o = XposedHelpers.findClass("com.yxcorp.login.userlogin.utils.o", cl);
            XposedBridge.hookAllMethods(o, "g", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam m) {
                    Cap.w("[CT-SWITCH] o.g = " + m.getResult());
                }
            });
            XposedBridge.hookAllMethods(o, "h", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam m) {
                    Cap.w("[CT-ENV] o.h = " + m.getResult());
                }
            });
            Cap.w("hook o.g/o.h ok");
        } catch (Throwable t) { Cap.w("hook o.g/o.h failed: " + t); }

        // ③ k.y 入口
        try {
            Class<?> k = XposedHelpers.findClass("com.yxcorp.login.userlogin.utils.k", cl);
            XposedBridge.hookAllMethods(k, "y", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam m) {
                    Cap.w("[CT-ENTRY] k.y called");
                }
            });
            Cap.w("hook k.y ok");
        } catch (Throwable t) { Cap.w("hook k.y failed: " + t); }
    }

    /**
     * 从 DvaPlugin 的插件 APK 里直接构造一个 DexClassLoader，找 Helper。
     * 不走 ClassLoader.loadClass hook（那是全 App 高频路径，会拖死 App）。
     * 插件加载后这类一定存在，找不到就静默放弃。
     */
    public static void tryTelecomFromPluginApk() {
        if (CT_HOOKED) return;
        try {
            java.io.File dir = new java.io.File(
                    "/data/user/0/com.smile.gifmaker/app_DvaPlugin/login_gateway_plugin");
            if (!dir.isDirectory()) return;
            java.io.File[] subs = dir.listFiles();
            if (subs == null) return;
            for (java.io.File sub : subs) {
                java.io.File[] apks = sub.listFiles();
                if (apks == null) continue;
                for (java.io.File f : apks) {
                    if (!f.getName().endsWith(".apk")) continue;
                    try {
                        dalvik.system.DexClassLoader dl = new dalvik.system.DexClassLoader(
                                f.getAbsolutePath(),
                                sub.getAbsolutePath(),
                                null,
                                Sdk.class.getClassLoader());
                        Class<?> h = dl.loadClass("cn.com.chinatelecom.account.api.Helper");
                        if (h != null) {
                            Cap.w("[SDK] telecom Helper via " + f.getName());
                            hookTelecomHelper(h);
                            if (CT_HOOKED) return;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable t) {
            Cap.w("[SDK] tryTelecomFromPluginApk: " + t);
        }
    }

    /**
     * 电信 SDK（cn.com.chinatelecom.account）—— 全部逻辑在 libCtaApiLib.so，
     * Java 层只有 Helper 的 native 转发。hook 这些 native 方法的入参/返回值，
     * 就能拿到明文请求体和解密后的响应，不用逆 .so。
     *
     *   Helper.cepahsul(boolean)             -> 目标 URL
     *   Helper.dnepah(ctx, s, s2, s3, j, z, z2, s4) -> 加密后的请求体
     *   Helper.dnepmret(byte[], String)      -> 解密后的响应
     *   Helper.dneulret(byte[])              -> 另一个解密入口
     *   Helper.gscret(ctx, String)           -> 会话/设备标识
     */
    private static void hookTelecom(ClassLoader cl) {
        // 不 hook ClassLoader.loadClass（全 App 高频路径，会拖死 App）。
        // 先试主 loader，再直接从插件 APK 造 loader 找。
        try {
            Class<?> h0 = XposedHelpers.findClass(
                    "cn.com.chinatelecom.account.api.Helper", cl);
            if (h0 != null) { hookTelecomHelper(h0); return; }
        } catch (Throwable ignored) {
        }
        tryTelecomFromPluginApk();
    }

    private static volatile boolean CT_HOOKED = false;

    private static void hookTelecomHelper(final Class<?> h) {
        if (CT_HOOKED) return;
        synchronized (Sdk.class) {
            if (CT_HOOKED) return;
        }
        try {
            Cap.w("[SDK] telecom Helper found, hooking: " + h.getClassLoader());

            XposedBridge.hookAllMethods(h, "cepahsul", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Cap.w("[CT-URL] " + String.valueOf(p.getResult()));
                    } catch (Throwable ignored) {
                    }
                }
            });

            XposedBridge.hookAllMethods(h, "dnepah", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        StringBuilder sb = new StringBuilder("[CT-BODY]");
                        Object[] a = p.args;
                        for (int i = 0; a != null && i < a.length; i++) {
                            sb.append(" a").append(i).append("=").append(String.valueOf(a[i]));
                        }
                        sb.append(" => ").append(String.valueOf(p.getResult()));
                        Cap.w(sb.toString());
                    } catch (Throwable ignored) {
                    }
                }
            });

            XposedBridge.hookAllMethods(h, "dnepmret", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object r = p.getResult();
                        String txt = (r instanceof byte[])
                                ? new String((byte[]) r, "UTF-8") : String.valueOf(r);
                        Cap.w("[CT-RESP] " + txt);
                    } catch (Throwable ignored) {
                    }
                }
            });

            XposedBridge.hookAllMethods(h, "dneulret", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object r = p.getResult();
                        String txt = (r instanceof byte[])
                                ? new String((byte[]) r, "UTF-8") : String.valueOf(r);
                        Cap.w("[CT-DNEULRET] " + txt);
                    } catch (Throwable ignored) {
                    }
                }
            });

            XposedBridge.hookAllMethods(h, "gscret", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Cap.w("[CT-GSCRET] " + String.valueOf(p.getResult()));
                    } catch (Throwable ignored) {
                    }
                }
            });

            CT_HOOKED = true;
            Cap.w("[SDK] hook telecom Helper ok");
        } catch (Throwable t) {
            // 不置 CT_HOOKED，下次加载还能再试
            Cap.w("[SDK] hook telecom failed: " + t);
        }
    }

    /** 明文字段：c/b/h#b() 返回 JSONObject */
    private static void hookPlain(ClassLoader cl) {
        try {
            Class<?> h = XposedHelpers.findClass("com.cmic.sso.sdk.c.b.h", cl);
            XposedBridge.hookAllMethods(h, "b", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object r = p.getResult();
                        if (r instanceof JSONObject) {
                            Cap.w("[CMCC-PLAIN] " + ((JSONObject) r).toString());
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            XposedBridge.hookAllMethods(h, "toString", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Cap.w("[CMCC-TOSTR] " + p.getResult());
                    } catch (Throwable ignored) {
                    }
                }
            });
            // 签名输入串（关键）：h#a_(String) 返回拼接串
            XposedBridge.hookAllMethods(h, "a_", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Cap.w("[CMCC-SIGNIN] " + p.getResult());
                    } catch (Throwable ignored) {
                    }
                }
            });
            // 签名结果：g#v(String)
            try {
                Class<?> g = XposedHelpers.findClass("com.cmic.sso.sdk.c.b.g", cl);
                XposedBridge.hookAllMethods(g, "v", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            Cap.w("[CMCC-SIGNOUT] " + p.getResult());
                        } catch (Throwable ignored) {
                        }
                    }
                });
            } catch (Throwable ignored) {
            }
            Cap.w("[SDK] hook c/b/h ok");
        } catch (Throwable t) {
            Cap.w("[SDK] c/b/h 未找到: " + t);
        }
    }

    /** 加密信封：c/b/d#b() */
    private static void hookEnvelope(ClassLoader cl) {
        try {
            Class<?> d = XposedHelpers.findClass("com.cmic.sso.sdk.c.b.d", cl);
            XposedBridge.hookAllMethods(d, "b", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object r = p.getResult();
                        if (r instanceof JSONObject) {
                            Cap.w("[CMCC-ENVELOPE] " + ((JSONObject) r).toString());
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            Cap.w("[SDK] hook c/b/d ok");
        } catch (Throwable t) {
            Cap.w("[SDK] c/b/d 未找到: " + t);
        }
    }

    /** 发送点：c/c/a#a(g, d) / a(JSONObject, a, d) 之类的入口，把 g 的 b() 打出来 */
    private static void hookSender(ClassLoader cl) {
        for (String cls : new String[]{
                "com.cmic.sso.sdk.c.c.a",
                "com.cmic.sso.sdk.c.c.c"}) {
            try {
                Class<?> c = XposedHelpers.findClass(cls, cl);
                XposedBridge.hookAllConstructors(c, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            StringBuilder sb = new StringBuilder("[CMCC-NEW] ").append(cls);
                            for (Object a : p.args) {
                                if (a == null) continue;
                                String t = a.getClass().getSimpleName();
                                if ("String".equals(t)) {
                                    String v = (String) a;
                                    if (v.length() > 20) {
                                        sb.append("\n      ").append(v);
                                    }
                                    continue;
                                }
                                if ("JSONObject".equals(t)) {
                                    sb.append("\n      BODY ").append(a);
                                    continue;
                                }
                                if (a instanceof java.util.Map) {
                                    java.util.Map<?, ?> m = (java.util.Map<?, ?>) a;
                                    StringBuilder hm = new StringBuilder("[CMCC-HEADERS] {");
                                    for (java.util.Map.Entry<?, ?> en : m.entrySet()) {
                                        hm.append(en.getKey()).append("=").append(en.getValue()).append("  ");
                                    }
                                    hm.append("}");
                                    Cap.w(hm.toString());
                                    continue;
                                }
                                // g 子类（h / d）：调 b() 拿 JSONObject
                                try {
                                    Object j = XposedHelpers.callMethod(a, "b");
                                    if (j != null) {
                                        sb.append("\n      G[").append(t).append("] ").append(j);
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                            Cap.w(sb.toString());
                        } catch (Throwable ignored) {
                        }
                    }
                });
                Cap.w("[SDK] hook " + cls + " ctor ok");
            } catch (Throwable t) {
                Cap.w("[SDK] " + cls + " 未找到");
            }
        }
    }

    /** 连接层：抓 SDK 实际设置的 header 与写出的 body（只关心 cmpassport） */
    private static void hookHttp(ClassLoader cl) {
        try {
            Class<?> uc = XposedHelpers.findClass("java.net.URLConnection", cl);
            XposedBridge.hookAllMethods(uc, "setRequestProperty", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (!isCmcc(p.thisObject)) return;
                        Cap.w("[CMCC-HDR] " + p.args[0] + " = " + p.args[1]);
                    } catch (Throwable ignored) {
                    }
                }
            });
            XposedBridge.hookAllMethods(uc, "setRequestMethod", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (!isCmcc(p.thisObject)) return;
                        Cap.w("[CMCC-METHOD] " + p.args[0] + "  URL=" + url(p.thisObject));
                    } catch (Throwable ignored) {
                    }
                }
            });
            Cap.w("[SDK] hook URLConnection ok");
        } catch (Throwable t) {
            Cap.w("[SDK] hook URLConnection failed: " + t);
        }
        // 写出 body 的字节
        try {
            Class<?> os = XposedHelpers.findClass("java.io.OutputStream", cl);
            XposedBridge.hookAllMethods(os, "write", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (!CMCC_WRITING.get()) return;
                        Object a0 = p.args[0];
                        int len = a0 instanceof byte[] ? ((byte[]) a0).length : -1;
                        if (len <= 0) return;
                        if (p.args.length == 3) {
                            len = (Integer) p.args[2];
                        }
                        if (len > 60 && len < 4096) {
                            Cap.w("[CMCC-BODY] " + new String((byte[]) a0, 0, len, "UTF-8"));
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            Cap.w("[SDK] hook OutputStream ok");
        } catch (Throwable t) {
            Cap.w("[SDK] hook OutputStream failed: " + t);
        }
    }

    private static final ThreadLocal<Boolean> CMCC_WRITING = new ThreadLocal<Boolean>() {
        @Override
        protected Boolean initialValue() {
            return Boolean.FALSE;
        }
    };

    private static String url(Object conn) {
        try {
            Object u = XposedHelpers.callMethod(conn, "getURL");
            return String.valueOf(u);
        } catch (Throwable t) {
            return "?";
        }
    }

    private static boolean isCmcc(Object conn) {
        String u = url(conn);
        // 原来只认移动的 cmpassport；电信 SDK 走 open.e.189.cn / api-e189.21cn.com，
        // 不放开这几个域名，电信的 URL / 请求头 / 请求体全都抓不到。
        boolean hit = u != null && (u.contains("cmpassport")
                || u.contains("189.cn")
                || u.contains("21cn.com")
                || u.contains("chinatelecom"));
        CMCC_WRITING.set(hit);
        return hit;
    }

    /** c.c.c#k() 把所有头填进 f7798c，hook 后直接 dump */
    private static void hookHeaderMap(ClassLoader cl) {
        try {
            Class<?> c = XposedHelpers.findClass("com.cmic.sso.sdk.c.c.c", cl);
            XposedBridge.hookAllMethods(c, "k", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        // 混淆后的字段名不可靠，直接枚举所有字段找 Map
                        for (java.lang.reflect.Field f : p.thisObject.getClass().getDeclaredFields()) {
                            try {
                                f.setAccessible(true);
                                Object v = f.get(p.thisObject);
                                if (v instanceof java.util.Map && !((java.util.Map<?, ?>) v).isEmpty()) {
                                    StringBuilder sb = new StringBuilder(
                                            "[CMCC-HEADERS:" + f.getName() + "] {");
                                    for (java.util.Map.Entry<?, ?> e : ((java.util.Map<?, ?>) v).entrySet()) {
                                        sb.append(e.getKey()).append("=").append(e.getValue()).append("  ");
                                    }
                                    sb.append("}");
                                    Cap.w(sb.toString());
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    } catch (Throwable t) {
                        Cap.w("[SDK] k() dump failed: " + t);
                    }
                }
            });
            Cap.w("[SDK] hook c.c.c#k ok");
        } catch (Throwable t) {
            Cap.w("[SDK] hook k failed: " + t);
        }
    }
}
