# 啵啵影视 — 手机内取号

## 形态

一个壳 App（名称「啵啵影视」，图标拳头），打开即进入落地页，用户全程无感：

```
打开 App
  → WebView 加载落地页（lab 提供）
  → 页面 JSONP 打联通话关（WebView 的网络栈 = 手机 IP）
  → 页面调 window.BoloRelay.post(...)
  → 原生用 HttpURLConnection 发 mobileQuick（同一手机 IP + 系统 TLS）
  → 711 回给页面 → lab 换票
```

## 为什么这样能过

实测（2026-12-10，11 次样本）：

| 话关IP vs 取号IP | mobileQuick 发送方式 | 成功率 |
|---|---|---|
| 同 IP | 直连 | 2/2 = 100% |
| 同 IP | 经中转转发 | 0/3 = 0% |
| 不同 IP | 服务器/代理 | 0/6 = 0% |

所以取号必须和话关同 IP、且不经中转。WebView + 原生桥正好满足：同一个进程、同一个网络栈、直连。

## 目录

```
relay/
  app/src/main/
    AndroidManifest.xml          名称/图标/WebView
    res/values/strings.xml       啵啵影视
    res/mipmap-*/ic_launcher.png 拳头图标（5 档）
    java/com/yarrd/relay/
      MainActivity.java   85 行  WebView + JavaScriptInterface
      RelayCore.java      92 行  HttpURLConnection 发请求（gzip 解压、返回 X-KSClient-IP）
  relay-client.js              页面侧封装（有原生桥就用，没有降级到本地服务）
```

## 桥接口

```js
window.BoloRelay.ping()                      // → '{"ok":true,"app":"bolo"}'
window.BoloRelay.post(JSON.stringify({       // → '{"ok":true,"status":200,"text":"...","clientIp":"..."}'
  url: 'https://az2-api.ksapisrv.com/...',
  body: '...',
  headers: { ... },
  timeout: 25
}))
```

App 只转发 `url/body/headers`，不含任何取号字段。

## 网页线路保留

`lab/`、`likeadmin/`、`app/` 全部原样保留，本目录只新增。

页面侧通过 `RelayClient.hasNative()` 判断是否在 App 内，不在 App 内时降级到原有逻辑。
