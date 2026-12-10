# app-relay — 手机端取号执行器

## 这条线路解决什么

网页线路（`lab/`）的死结：

```
① 联通话关      →  浏览器发，走用户手机 IP
② mobileQuick   →  必须 POST 并读 JSON，但快手不给 CORS 头
                →  浏览器读不到 → 只能服务器发 → 换了 IP → result=2
```

实测数据（2026-12-10，11 次样本）：

| 话关IP vs 取号IP | mobileQuick 发送方式 | 成功率 |
|---|---|---|
| 同 IP | 直连 | 2/2 = 100% |
| 同 IP | 经 relay 转发 | 0/3 = 0% |
| 不同 IP | 服务器/代理 | 0/6 = 0% |

结论：`mobileQuick` 必须和话关在同一台设备、同一个出口 IP 上直连发出。

## 这条线路怎么做

在用户手机上放一个极小的常驻服务，只做一件事：**替浏览器把 `mobileQuick` 发出去，再把响应交回来。**

```
① 用户手机浏览器打开 tk16.uk 页面（和现在一样）
② 页面内 JSONP 打联通话关 → 拿 code          （用户手机 IP）
③ 页面把 code 交给 lab 解密 → 得到 accessCode
④ 页面调本机 relay：POST http://127.0.0.1:19000/relay
      把 lab 生成好的完整 URL + body + headers 交给它
⑤ relay 用 HttpURLConnection 发出去            （用户手机 IP + 系统 TLS）
⑥ relay 把 711 响应原样交回页面
⑦ 页面把 711 交给 lab 做换票                  （换票可不同 IP，已验证）
```

关键点：

- `relay` 跑在用户手机上，出口 IP 和话关完全一致
- TLS 走 Android 系统实现（Conscrypt），和快手 App 同源
- 浏览器允许 HTTPS 页面访问 `http://127.0.0.1`（potentially trustworthy origin），不受 mixed content 限制
- relay 自己加 CORS 头，页面可以自由读响应
- 换票仍在服务器（`login/token` 不要求和取号同 IP）

## 目录

```
app-relay/
  android/            Android 工程（Java，无第三方依赖）
  web/                relay-client.js —— 页面侧封装
  .github/workflows/  CI 编译 + 签名
```

## 网页线路不受影响

`lab/`、`likeadmin/`、`app/` 全部保留原样。

本目录只新增，不改动任何现有文件。

## 编译

本机没有 Java / Android SDK，用 CI 编译（复用 `ka_quic_kill` 的流程）：

```
推送到仓库 → Actions 自动编译 + 用 quickill.keystore 签名 → 下载 artifact
```

或本地有环境时：

```
cd app-relay/android
gradle assembleRelease
```
## 页面侧怎么用

把 `web/relay-client.js` 引到页面里，然后：

```js
// 1. 先探测手机上的 relay 是否在跑
var ok = await RelayClient.ping();
if (!ok) { /* 提示用户打开「取号通道」App */ }

// 2. 把 lab 生成好的请求原样交给 relay 发出（走手机 IP + 系统 TLS）
var res = await RelayClient.post(
  'https://az2-api.ksapisrv.com/rest/n/user/login/mobileQuick' + query,
  bodyString,
  headersObject,   // 含 page-code / Cookie / kaw 等，全部由 lab 提供
  25
);

// 3. res = { ok, status, text, clientIp }
//    text 就是快手返回的 JSON（如 {"result":711,...}）
```

relay 不做任何业务判断，只转发 `url + body + headers` 三样东西。

## 与网页线路的分工

| 步骤 | 谁执行 | 出口 IP |
|---|---|---|
| 联通话关 | 浏览器（JSONP） | 用户手机 |
| code → accessCode 解密 | lab 服务器 | — |
| 请求参数构造 + 签名 | lab 服务器 | — |
| **mobileQuick 发出** | **手机上的 relay** | **用户手机（与话关同 IP）** |
| 711 解析 | lab 服务器 | — |
| login/token 换票 | lab 服务器（可走代理） | 任意（已验证可不同 IP） |

取号相关的字段（accessCode、ispType、publicKey/raw/secret、52 个 query 参数、kaw、page-code）**全部由 lab 提供**，App 里一个都不写。
