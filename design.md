# memos-android 设计文档

> memos 的 Android 客户端：连接自建 memos 服务器，对备忘做 CRUD。
> 第一步：Markdown 原文编辑。第二步：渲染 Markdown，编辑时显示原文。

本文档是实现依据。实现中如有偏离，同步更新本文。

---

## 1. 范围

### 1.1 两步交付

| 阶段 | 内容 |
|------|------|
| 第一步 | 连接设置（服务器地址 + PAT）→ 备忘列表 → 新建/查看/编辑（原始 Markdown）/删除 |
| 第二步 | 详情页渲染 Markdown（Markwon）；点"编辑"切回原文编辑框 |

### 1.2 非目标（本期不做）

- 附件上传、图片粘贴、标签、 reactions、搜索、离线缓存。
- 多账号 / 多服务器切换（配置只存一组）。
- 可见性（PUBLIC/PRIVATE）选择：创建时默认 PRIVATE，后续需要再加。
- 增量同步、冲突处理：每次进入列表全量拉取。

---

## 2. 技术方案

**Android 原生：Kotlin + Jetpack Compose**，单模块 `android/`。

不选 React Native 的理由：这是纯粹的 CRUD + 一个渲染库，原生没有桥接层、无需 Node 工具链，代码量最少；samadhi 已验证同构的模板（AGP 9 + Compose + CI）可直接复用。

### 2.1 依赖（能少则少）

| 依赖 | 用途 | 备注 |
|------|------|------|
| Compose BOM / Material3 | UI | 与 samadhi 相同版本目录 |
| kotlinx-serialization-json | JSON | API 模型 + 请求体 |
| Markwon (+ commonmark-tables) | 第二步的 Markdown 渲染 | 成熟的 view 库，经 `AndroidView` 嵌入 Compose。**不启用** raw-HTML 扩展，备忘内容里的 HTML 原样显示不执行 |
| **无 HTTP 库** | — | `HttpURLConnection` 手写约 30 行，CRUD 五个端点够用，不引入 OkHttp/Retrofit |
| **无 DataStore** | — | 配置只有两个字符串，直接存 app 私有目录的 properties 文件（沙箱内，root/adb 之外不可读） |

版本目录、wrapper（Gradle 9.1）、`debug.keystore` 固定签名策略：从 samadhi 复制。

### 2.2 本机 / CI 环境

- 本机：JDK 25、SDK 已装 android-36；编译目标 compileSdk 36 / minSdk 30 / targetSdk 36，JDK 17 语法级别。
- 依赖下载走本机 brook 代理（`-Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=8010`）。

---

## 3. 服务端 API 事实（已实测，0.29.1）

来源：本仓库 `memos-api.sh` 已在 100.101.190.83:5230 上全链路验证。

- 认证：`Authorization: Bearer memos_pat_...`。
- 路由前缀 **`/api/v1`**（不是 ../memos 克隆源码里的 `/api`，那是未发布的新版）。
- **请求体是扁平的**：`Memo` 字段直接放在顶层，不套 `memo` 包裹层；0.29.1 对 `{"memo":{...}}` 不报错但静默丢弃内容。

| 操作 | 请求 |
|------|------|
| 列表 | `GET /api/v1/memos?page_size=N` → `{"memos":[...]}` |
| 详情 | `GET /api/v1/memos/{id}` |
| 创建 | `POST /api/v1/memos`，body `{"content":"...","visibility":"PRIVATE"}` |
| 更新 | `PATCH /api/v1/memos/{id}` + **`X-Update-Mask: content`** 头，body `{"content":"..."}` |
| 删除 | `DELETE /api/v1/memos/{id}` → `{}` |

错误形态：`{"code":5,"message":"...","details":[]}`，HTTP 404 表示已删除。

客户端模型只取需要的字段：`name`(即 `memos/{id}`)、`content`、`visibility`、`createTime`、`updateTime`，`ignoreUnknownKeys` 防服务端字段增减。

---

## 4. 结构与文件

```
memos-android/
├── memos-api.sh            # 已有的验证脚本，保留
├── design.md
└── android/
    ├── gradle/...          # 复制 samadhi
    ├── debug.keystore      # 复制 samadhi 的固定签名
    ├── settings.gradle.kts
    ├── gradle/libs.versions.toml
    └── app/
        ├── build.gradle.kts        # 同 samadhi 结构（versionName 走 -P 参数）
        └── src/
            ├── main/java/io/github/dongyuwei/memos/
            │   ├── MainActivity.kt        # 单 Activity + 路由
            │   ├── Api.kt                 # HttpURLConnection 封装 + 五个端点
            │   ├── Models.kt              # kotlinx.serialization 数据类
            │   ├── Settings.kt            # 服务器地址 + PAT 读写
            │   ├── MemoListScreen.kt      # 列表 + 删除（滑动/长按）
            │   └── MemoEditScreen.kt      # 编辑（原文）/ 查看（Markwon）
            └── test/java/.../ApiTest.kt   # 单元测试（见 §6）
```

ViewModel 状态直接放各 Screen 的顶层 `remember`/`collect` 里，不建独立的 ViewModel 层——只有列表和编辑两个页面，各管各的。

## 5. UI

- **设置**：首屏无配置时显示，输入服务器地址、PAT，"测试连接"即 `GET /api/v1/memos?page_size=1`。
- **列表**：LazyColumn，倒序按 `updateTime`；下拉刷新；FAB 新建；条目显示内容前几行 + 时间，点击进入查看。
- **查看**：Markwon 渲染（第一步阶段临时显示原文）。顶栏：编辑 / 删除。
- **编辑**：`BasicTextField` 多行原文；保存 → PATCH，取消即丢弃。第二步的"查看/编辑切换"就是同一页面的两种显示模式。

## 6. 测试

两层预案。第一层进 CI（失败即阻断发布）；第二层是开发期手动冒烟，不进 CI。

### 6.1 CI 单元测试（桌面 JVM，零额外测试依赖）

跑 `./gradlew :app:testDebugUnitTest`：

| 测试 | 手段 | 断言 |
|------|------|------|
| 请求形状 | JDK 内置 `com.sun.net.httpserver.HttpServer` 起假服务器，跑真实 `Api.kt` | 路径 `/api/v1/...`、方法、`Authorization: Bearer` 头、**扁平 JSON 体**（防回退到 0.29.1 会静默丢数据的嵌套 `"memo":{...}`）、PATCH 带 `X-Update-Mask: content` |
| 响应解析 | 实测真实响应存 fixture | 列表 `memos/[]`、错误体 `{"code":5}`、404 映射 |
| 配置读写 | 临时目录 | 存取往返、无配置返回 null |

### 6.2 手动冒烟（不进 CI）

模拟器装 APK → 填真实服务器 → 增删改查走一遍。UI 自动化要引 Espresso/UIAutomator，收益配不上成本，不做。

**不做**：instrumentation 单测、UI 快照、coverage 工具。

## 6A. 安全

| 面 | 处置 |
|---|---|
| PAT 存储 | app 私有目录 properties 文件（沙箱保护）+ `allowBackup=false`。不引加密库：密钥同在 keystore，防同一批攻击者，收益≈0 |
| PAT 传输 | **默认禁止明文流量（Android 默认，不放宽），只允许 https**。`http://` 地址在配置页明确警告：仅当走 Tailscale（WireGuard IP 层加密）时可用，推荐 `tailscale serve` 拿真证书转 https |
| 渲染 XSS | Markwon 不启用 raw-HTML 扩展；无 WebView |
| Token 泄漏 | 全链路不打印 token，异常信息不含 Authorization 头 |
| PAT 权限 | memos PAT 无 scope 细分＝账号全权。建议为本 App 单独建 PAT，泄露时单独吊销 |
| 输入边界 | 服务器地址校验 scheme 必须 http/https、去尾部斜杠 |

不做 instrumentation 测试、不做 UI 测试（YAGNI）。

## 7. CI

复制 `../samadhi/.github/workflows/android.yml`，两处适配：

- 秘密变量前缀 `SAMADHI_` → `MEMOS_`；
- 产物名 `memos-$VERSION.apk`，notes 里的 samadhi 文案替换。

流程不变：master 推送 → 单测 + release 构建 + 按 run number 发 pre-release（可手动提为正式版）；PR 只构建。JDK 17，`android-36` + `build-tools;36.0.0`。

## 8. 已确认决策（2026-12-19）

1. minSdk 30，包名 `io.github.dongyuwei.memos`。
2. PAT 存 app 私有目录，不引加密库。
3. 分两步提交：先"列表 + 原文编辑 + 删除"，再加 Markwon 渲染。
4. 传输只允许 https（http 仅限 Tailscale 场景并给出警告）。