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
| 第三步 | 本地化：启动拉最近 20 条入 SQLite；"同步"按钮推送草稿+分页拉全量；离线保存草稿手动上传；多关键词 AND 模糊搜索（本地缓存） |
| 第四步 | 草稿置顶增强（按本地修改时间排、✎ 标记、与已上传区的分隔线）；语音输入（tinyasr 离线听写，中文默认、可切英文）；保存遇代理 502 也落草稿 |

### 1.2 非目标（本期不做）

- 附件上传、图片粘贴、标签、reactions。
- ~~远程图片渲染~~ 已实现（2026-12-20）：v0.29 的图片在 memo 的 `attachments` 字段里（不在正文 markdown），列表接口就会带回；客户端按 `/file/{attachment.name}/{filename}` + PAT 下载到 `filesDir/images/` 缓存（sha1(url) 命名）后用 Compose Image 显示，降采样长边 ≤1080，下载过离线可看。不引 Coil/Markwon image 插件。编辑态仿 memos web 管理图片：缩略图列表 + 删除 + 上下移动 + 系统选择器插入（`OpenMultipleDocuments`），保存时先 `POST /api/attachments`（base64 JSON，同 web uploadService）上传新图，再 `PATCH /api/memos/{id}/attachments` 整体覆盖列表，最后 `DELETE /api/attachments/{id}` 清掉移除的。老笔记正文里内联的 `![](images/...)`（有道导入残留）服务器上并不存在（404），渲染为空白，不做处理。
- 服务端全文搜索：目前只搜本地缓存（同步后可搜全量已缓存内容）。
- 多账号 / 多服务器手动切换（配置一组主备地址，见下）；PAT 共用。
- 可见性（PUBLIC/PRIVATE）选择：创建时默认 PRIVATE，后续需要再加。
- ~~增量同步~~ 已实现（2026-12-27 二次修订）：同步按钮首次（或配置保存后）全量拉取 + 删除对账，之后增量——只拉 `updated_ts > 阈值`。阈值 = 本批最大 updateTime − 60s 重叠窗（epoch 秒，存 SQLite `meta` 表，配置保存时清除）：updateTime 来自服务端，阈值因此就在服务端时钟域，没有手机与服务器的钟差问题；重叠窗覆盖分页竞态（翻页途中被更新的 memo 可能错过它那一页，持续几秒）与同秒并列更新，重拉无害（upsert 幂等）。阈值只在拉取成功后写，失败下次同步重付同一窗口，不丢更新。增量证明不了删除（删除不留足迹，缺席只有对着全集才有意义），只有全量路径 prune——服务器侧删除要等下次全量同步（配置变更或清除应用数据）才从缓存消失，这是接受的取舍。“快速”按钮（推草稿 + 拉最新 20 条窗口）同日实现又移除：20 条窗口分不清“已删”和“窗口外”，与“同步”并存只制造困惑。`timestamp(epoch)` + `updated_ts` 比较在 26.11.3 实测可用；旧版本服务端（≥26.10 未验证）拒绝该 filter 会如实报同步错误，不做自动回退全量。冲突处理仍是后写覆盖：离线编辑的草稿以本地内容为准上传。

---

## 2. 技术方案

**Android 原生：Kotlin + Jetpack Compose**，单模块 `android/`。

不选 React Native 的理由：这是纯粹的 CRUD + 一个渲染库，原生没有桥接层、无需 Node 工具链，代码量最少；samadhi 已验证同构的模板（AGP 9 + Compose + CI）可直接复用。

### 2.1 依赖（能少则少）

| 依赖 | 用途 | 备注 |
|------|------|------|
| Compose BOM / Material3 | UI | 与 samadhi 相同版本目录 |
| kotlinx-serialization-json | JSON | API 模型 + 请求体 |
| Markwon (+ commonmark-tables) | 第二步的 Markdown 渲染 | 成熟的 view 库，经 `AndroidView` 嵌入 Compose。**不启用** raw-HTML 扩展，备忘内容里的 HTML 原样显示不执行。渲染前把单个换行补成硬换行（行尾两空格），与 memos web 的“单回车即换行”一致 |
| **无 HTTP 库** | — | `HttpURLConnection` 手写约 30 行，CRUD 五个端点够用，不引入 OkHttp/Retrofit |
| **无 DataStore** | — | 配置只有三个字符串（主地址 / 备用地址 / PAT），直接存 app 私有目录的 properties 文件（沙箱内，root/adb 之外不可读） |

版本目录、wrapper（Gradle 9.1）、`debug.keystore` 固定签名策略：从 samadhi 复制。

### 2.2 本机 / CI 环境

- 本机：JDK 25、SDK 已装 android-36；编译目标 compileSdk 36 / minSdk 30 / targetSdk 36，JDK 17 语法级别。
- 依赖下载走本机 brook 代理（`-Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=8010`）。

---

## 3. 服务端 API 事实（已实测，26.11.3）

来源：本仓库 `memos-api.sh` 已在 100.101.190.83:5230 上全链路验证。

- 认证：`Authorization: Bearer memos_pat_...`。
- 路由前缀 **`/api`**（26.10 起去掉 `v1`；旧 `/api/v1` 返回 410 Gone，下个版本删路由）。proto 包同步变为 `memos.api`。
- **请求体是扁平的**：`Memo` 字段直接放在顶层，不套 `memo` 包裹层；对 `{"memo":{...}}` 不报错但静默丢弃内容。
- **评论就是 memo**：26.10 起评论是带 `parent` 的 memo，`Memo.parent`/`Memo.commentCount` 都在列表响应里；列表页只显示顶层（`parent == ''`），评论在备忘详情页里读写，删评论回 web。
- **列表要显式排除评论**：26.10 起评论就是带 `parent` 的 memo，`ListMemos` 默认混在一起返回，必须带 `filter=parent == null`（`ListMemoComments` 已删除）。
- **update mask 由网关从 body 推断**：`X-Update-Mask` 头从来没被读过（0.29.1 也是），PATCH 只发 `{"content":"..."}` 即可。

| 操作 | 请求 |
|------|------|
| 列表 | `GET /api/memos?page_size=N&filter=parent%20%3D%3D%20null` → `{"memos":[...]}` |
| 详情 | `GET /api/memos/{id}` |
| 创建 | `POST /api/memos`，body `{"content":"...","visibility":"PRIVATE"}` |
| 更新 | `PATCH /api/memos/{id}`，body `{"content":"..."}`（mask 由 body 推断） |
| 删除 | `DELETE /api/memos/{id}` → `{}` |
| 评论列表 | `GET /api/memos?filter=parent%20%3D%3D%20%22memos/{id}%22`（`ListMemoComments` 已删除） |
| 发评论 | `POST /api/memos`，body `{"content":"...","visibility":"PRIVATE","parent":"memos/{id}"}`（parent 创建后不可变） |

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
    ├── scripts/build-tinyasr.sh   # 交叉编译 tinyasr → libtinyasr.a（见 5A）
    └── app/
        ├── build.gradle.kts        # 同 samadhi 结构（versionName 走 -P 参数）；CMake + buildTinyAsr
        └── src/
            ├── main/cpp/           # tinyasr_jni.c（JNI 桥）+ CMakeLists.txt + tinyasr.h + libs/（产物，gitignore）
            ├── main/java/io/github/dongyuwei/memos/
            │   ├── MainActivity.kt        # 单 Activity + 路由；列表/编辑/设置三个页面
            │   ├── ListViewModel.kt      # 列表状态：刷新/同步/保存/删除（草稿落盘的信任边界在这）
            │   ├── Api.kt                 # HttpURLConnection 封装 + Settings（服务器/PAT/语音语言）
            │   ├── Models.kt              # kotlinx.serialization 数据类
            │   ├── MemoStore.kt           # SQLite 缓存 + 同步状态 + meta
            │   ├── Images.kt              # 附件下载/缓存/上传
            │   ├── Theme.kt
            │   └── voice/                 # 语音输入（5A）：TinyAsrJni / VoiceModels / DictationController / DictationText / DictationHud（胶囊 HUD）/ SoundCues
            └── test/java/...              # 单元测试（见 §6），含进程内假服务器 MockStore（4B）
```

页面状态：列表走 `ListViewModel`（`StateFlow<ListState>`，刷新/同步/保存/删除都在这）；编辑页和评论区的局部状态放各 Screen 的 `remember`/`collect` 里。

## 4A. 本地存储与同步（第三步）

- **SQLite**（框架自带，零依赖），`memos` 表字段镜像 memos 的 `content/visibility/create_time/update_time` + 本地 `state`（`synced`/`draft`）。不复制 memos 完整 schema——只走 REST，用不上 users/spaces/reactions 等表。
- **排序**：草稿置顶，草稿组内按 `local_mtime DESC`（本地修改时刻，epoch millis），其后按 `update_time DESC`，同值按 `create_time DESC`。离线编辑一条老备忘时服务端 `update_time` 不变，只有 `local_mtime` 能把它顶到草稿区最上面（v4→v5 迁移加列；`insertDraft` 同时补 `createTime`，卡片上草稿显示本地时刻）。`drafts()`（上传顺序）仍按 `create_time ASC`，不变。
- **启动**：拉最近 20 条入缓存；失败则直接显示缓存（离线可用）。
- **同步按钮**：先上传所有草稿（`pushDrafts`：本地 `local_` 前缀 → POST 创建并换服务器 id；服务器 id → PATCH），再分页（page_size=1000，即服务端 MaxPageSize，+ page_token）拉取：首次 `filter=null` 收齐全量，之后带 `updated_ts > 阈值` 过滤只拉更新过的（通常一页）；整批一个事务写入（逐行 autocommit 实测慢 ~7 倍：2233 行写库 1.9s vs 0.27s；网络拉取不在事务内）。全量路径拉完清理服务器已删除的行（仅 `synced`，草稿保留待上传）；增量路径不 prune（证明不了删除）。阈值（`nextThreshold`，服务端时钟域 + 60s 重叠窗）只在拉取成功后写；配置保存时清除（下次全量重建基线）。启动窗口拉取（`pullRecent`）是另一回事，不推进阈值。
- **离线草稿**：保存遇 IOException（网络类错误）**或网关类 HTTP 错误（502/503/504，`ApiException.isGatewayError`）**自动落本地标 `draft`；其余服务端拒绝（4xx、500 等 ApiException）如实报错不落草稿。502 的来源：公网 VPS / 反向代理 / tailscale serve 在线，但后端 memos 本体失联（家里 mac mini 断电），代理替它回 502——这是"连不上"而非"拒绝内容"，与超时同等对待（2027-01-02 真机复现后修正；此前被当成服务端拒绝，保存失败且无草稿）。手动点"同步"上传。**评论同走这条路**：离线发的评论落成本地草稿（带 `parent`，同步时按 `POST /api/memos` + parent 创建），离线改的评论保留服务器 id 标 `draft`（同步时 PATCH）；`drafts()` 因此不能带 `parent = ''` 过滤，否则评论草稿永远传不上去。删评论/删备忘不排队（提示"删除需要联网"，502/503/504 同样给这句）。
- **返回键**：系统返回键 = App 内的返回/取消（`BackHandler`）：查看态回列表，编辑态退回查看态（新备忘则丢弃），**设置页回列表**（`BackHandler(enabled = canReturn)`：有服务器配置才接管；首次启动无处可回，返回键照旧退出 App）。
- **REST 调用点统一走 `Settings.api()`**：一次操作一个实例、用完即弃（failover 的"粘住备用地址"依赖这一点），不要各处手写 `MemosApi(servers, token)`。附件下载（`Images.kt` 直连 URL，不经 HttpSender）地址列表就是 `Settings.servers`。
- **Ghost 备忘**（web 上已删、增量不同步删除所以缓存里残留的）：App 里删除时服务端回 404 → 本地副本一并删掉，用户看到“删除成功”（26.11.3 实测：DELETE 不存在的 memo 返回 404 + "memo not found"）；编辑保存 ghost 提示“已在服务器上删除，可在列表长按删除本地副本”（不落草稿——服务端拒绝不是网络问题，信任边界不变）；打开 ghost 时评论照常对账（父备忘的评论在服务器上也没了，拉回空列表即清掉本地残留），父备忘 `get` 的 404 只跳过徽标更新不弹错。已知边角：离线改过的草稿恰好被服务器删掉时，同步会因该草稿的 404 失败并阻塞整个同步，直到手动删掉那条草稿（404 自动删草稿太破坏性，不做）。
- **搜索**：空格分词，每个关键词 `content LIKE %kw%`（大小写不敏感），SQL AND 组合；关键词里的 `%` `_` 转义按字面匹配。
- 上限（ponytail 注记）：启动的 20 条窗口不清理已删除行（分不清“已删”和“窗口外”），服务器侧删除要靠手动“同步”全量对账才从缓存消失；草稿冲突是后写覆盖。

## 4B. 进程内假服务器（仅测试，不随 App 发布）

真服务器不可达时的读写测试：`app/src/test/.../MockStore.kt` 实现 `HttpSender` 塞进 `MemosApi`，请求不过网。2027-01-02 曾以"演示模式"（设置页开关 + 127.0.0.1 回环供附件下载）随 App 发布，真机验证语音与草稿后按用户要求从产品里移除（设置页不留此开关），只留作单测替身。实现的是 App 用到的子集：memo CRUD、`parent == null` / `parent == "memos/<id>"` / 增量 `updated_ts > timestamp(N)` 三种 filter、page_token（offset）分页、附件上传（base64）/列表覆盖/删除、404 `{"message":"memo not found"}`（ghost 路径可测）。id 形如 `mock_<n>`（不是 `local_` 前缀），`pushDrafts` 把它们当服务器行；状态全量重写到 JSON 文件，新建实例从盘读回。

## 5. UI

- **设置**：首屏无配置时显示，输入主服务器地址、可选的备用服务器地址、PAT，“测试连接”即 `GET /api/memos?page_size=1`（主地址连不上时 5s 连接超时后自动试备用，任一通即保存）。列表顶栏“设置”进入同一界面：预填已存内容（token 掩码显示），可“返回主界面”不改配置（系统返回键同效）；改完点“连接”即覆盖保存。底部“语音输入”卡片（见 5A）。
- **主备地址**：`Settings.servers` = 主地址优先、备用其次（`serverFallback` 键缺失时旧配置照常只用主地址）。`MemosApi` 收地址列表：只有 `IOException`（连接/读超时、拒绝、未知主机）才切下一台，HTTP 错误不切（服务器已应答，后端同一台、PAT 同一枚）；切换后在本 `MemosApi` 实例内粘住备用地址，避免分页同步每页重付连接超时，下一次操作新建实例重新探测主地址。图片下载同样逐个尝试，但语义与 API 层一致：只有连不上才换地址，404/403 即终止（同一后端答案一样）。超时取值实测于 2026-12-27（2242 条备忘的库）：tailscale 路径连接 25ms、全量同步 0.6s；VPS 路径手机侧 TCP+TLS ~1s、TTFB 1.1–1.7s、1.5MB 整页 2.7–9.2s（波动大）；**tailscale 关闭时对端 IP 的 TCP 不会快速失败，而是一路挂到超时**（小米 10 Pro 真机验证），故 connectTimeout 就是主服务器挂掉时每次操作要多等的时长，取 5s（`SERVER_CONNECT_TIMEOUT_MS`，比正常连接最坏值大一个数量级，误切无害）；readTimeout 是字节间隔而非整页时长的上限，15s 覆盖移动网重传停顿（`SERVER_READ_TIMEOUT_MS`）。注意：写操作（POST/PATCH）读超时后会在备用地址重发，若主地址其实已处理（仅响应回程丢失，窗口极窄——tailscale 断时连接根本建不起来），同一条会建两次；同步后能看到重复条目，手动删即可。**顺序即优先级，把常用时最快的那台放主地址**（如 tailscale）：failover 只认“连不连得上”不认快慢，慢而健康的主地址永远胜出，快而不可达的备用只在主地址挂掉时才被用上；顺序也决定安全网位置——末位地址是“前面全挂”时的兜底，应放可用性最广的那台（如公网 VPS）。不做延迟探测/择优（每次操作多付探测开销或要做带失效的缓存，YAGNI）。
- **列表**：LazyColumn，倒序按 `updateTime`；顶栏仅“同步”一个网络按钮（手动轻量刷新曾于 2026-12-27 以“快速”之名加回又移除：20 条窗口分不清“已删”和“窗口外”，删除对账只能全量，与“同步”并存只制造困惑，见非目标；启动时自动轻量拉取保留）；FAB 新建；条目显示内容前几行 + 时间，点击进入查看。**草稿区**：未上传的草稿永远在最上面（按本地修改时间），卡片带“✎ 草稿”药丸、时间显示本地修改时刻；第一条已同步备忘前插一道带“已上传”小字的分隔线（`firstSynced = rows.indexOfFirst { !it.isDraft }`，有草稿在它上面才画），搜索结果同样适用。
- **查看**：Markwon 渲染。顶栏：编辑 / 删除 / 返回（删除走 `vm.delete`，与列表长按同一套；ghost 备忘的 404 视为已删，见 4A；新备忘无删除按钮）。
- **编辑**：`BasicTextField` 多行原文；保存 → PATCH，取消即丢弃。第二步的"查看/编辑切换"就是同一页面的两种显示模式。编辑态顶栏有 🎤（听写，见 5A）；正文用 `TextFieldValue` 保存选区，听写结果插到光标处（有选区则替换）。
- **外观**：`Theme.kt` 里手写的两套配色（亮色“暖纸白 + 深青绿 + 琥珀”，暗色同色系墨绿灰）和一套字号（正文 16.5sp/行高 26sp），不走 Material You 动态取色——备忘本要每次打开都长一个样。卡片圆角 20dp 药丸标签，设置页顶部一道渐变。删除入口改为长按卡片（卡片上不再常驻红字按钮）。

## 5A. 语音输入（tinyasr 离线听写）

- **引擎**：[tinyasr](https://github.com/dkaraush/tinyasr)（纯 Rust、零依赖、C API，**GPL-3.0-or-later**——APK 含其代码，对外分发需遵循 GPL）。可行性评估（2027-01-02）：上游 README 实测 Galaxy 机型可用，头文件自带 Android 大核绑定配方；`aarch64-linux-android` 交叉编译 10s，最终 `libtinyasr_jni.so` 仅 1.8MB。参考实现是本机 `inputmethod/tinyasr-app`（macOS），词拼接规则移植自它的 `VoiceSupport.m`。只构建 arm64-v8a（小米 10 Pro 与 arm64 模拟器都是它）。
- **构建链**：`scripts/build-tinyasr.sh` 以 NDK clang wrapper 作 linker 跑 `cargo build --release --features c-api`，`llvm-strip --strip-debug`（**不能整表 strip**：会把链接需要的符号表一起剥掉，.a 链不上——踩过），产物 `app/src/main/cpp/libs/arm64-v8a/libtinyasr.a`（16MB，gitignore，不进仓库）。Gradle 的 `buildTinyAsr` Exec 任务挂在 `preBuild`，按 stamp 比对 rust 源码未变即瞬时跳过；CMake 把它和 `tinyasr_jni.c` 链成 `libtinyasr_jni.so`。源码位置取 `TINYASR_SRC`（默认仓库旁的 `inputmethod/tinyasr`）；CI 检出固定 commit `39021c5` 并用 `dtolnay/rust-toolchain` 加 android target。
- **JNI（`tinyasr_jni.c`）**：句柄 = 裸指针转 jlong（0 视为 NULL，库本身 NULL 安全）。`loadModel`（`tinyasr_load_file` + 按 `/sys/devices/system/cpu/cpuN/cpu_capacity` 绑大核 + `tinyasr_set_threads`，要在之后跑 session 的线程上做）、`sessionNew/Push/Finish/Free`、`langs`。两个坑：导出名必须与 Kotlin `external fun` 同名（不带 `native` 前缀，否则 `UnsatisfiedLinkError`）；Kotlin `object` 里的 external fun 是实例方法，receiver 是 `jobject`。
- **Kotlin（`voice/` 包，零新 Maven 依赖）**：
  - `TinyAsrJni`：`available` 用 `loadLibrary` 的 try/catch 守护，缺库时编辑页不显示 🎤。
  - `VoiceModels`：`filesDir/tinyasr/` 下 `zh.tzf` / `en-es-it-pt.tzf` + 共用的 `silero_vad.onnx`。`download` 流式 gunzip 到 `.part` 再改名，镜像顺序 GitHub raw → huggingface.co → hf-mirror.com（国内兜底），revision 固定。APK 不打包模型（每个 ~35MB）。
  - `DictationController`：`AudioRecord`（VOICE_RECOGNITION，16kHz mono float，100ms 一块）；**所有 native 调用收在单线程 executor**（tinyasr 对象级非线程安全，且大核绑定要落在同一线程）；每次听写 load → session → push 循环 → finish → free，模型（~50MB）不常驻；`StateFlow<DictationUiState>` 给 HUD；`catch (e: Throwable)`——`UnsatisfiedLinkError` 不是 Exception，漏出去会带崩进程。
  - `DictationText.kt`：事件 JSON → 文本的纯函数（commit / partial / replace；`join=true` 直连，宽字符与全角标点两侧不加空格，其余 ASCII 词间补空格）+ 光标插入，JVM 可单测。
- **语言**：`Settings.voiceLang`，`zh`（默认）/ `en`。模型码解析 `resolveLangCode`：zh 优先 `zh-Hans`，其余精确 → 前缀 → 兜底第一个。设置页“语音输入”卡片：整行可点的复选框二选一（原 FilterChip 的选中态在暗色下看不出来，真机反馈后换掉）+ 模型状态 / 线性下载进度 / 失败提示。
- **HUD**：mac 版 tinyasr-app 悬浮胶囊的复刻（`DictationHud.kt`，源 = `App/VoiceHUDPanel.m` + `VoiceTheme.m` matrix 皮肤）：330×36dp 胶囊（底 `#1B2530`、边 `#26343F`），左侧音量呼吸圆点（录音橙 `#F2740B` 发光、待机青 `#2BE4C0`），全宽细波形（bar 1.5dp / pitch 4.5dp，头插最新、右进左出，高度 = 2.5 + 20 × (level^0.95 × 0.85)），单行尾随转写（已提交青色实色、partial 78% 透明、文字超宽两端渐隐 14/10dp、底色光晕），胶囊 Popup 悬在屏幕顶部（不占编辑区），下挂取消/完成小按钮。音量映射同 mac：`level = min(1, rms × 8)`，100ms 一采样（mac 是 75ms）。加载/整理时切 status 形态：波形隐藏、圆点青色、胶囊收缩到文字宽度。
- **提示音**：开始/结束/出错的双音 chime（`SoundCues.kt`，移植 `VoiceSoundFeedback.m` 的合成：587→880 / 740→1175 / 330→220Hz，平方正弦包络防爆音，AudioTrack 静态流播放，独立线程）。
- **流程**：编辑态 🎤 → 未下载模型提示去处 → `RequestPermission(RECORD_AUDIO)` → 悬浮胶囊 HUD → 完成把文本插到光标处（有选区则替换），取消丢弃；取消编辑/离开页面会连带取消听写并释放引擎线程。评论区不加（需求只提新建/编辑）。
- **验证**：小米 10 Pro 真机 App 内下载模型成功、中文听写可用。模拟器的麦克风拾不到宿主扬声器声音，识别质量只能在真机验；同一 zh 模型在 Mac 上用 tinyasr CLI 转写测试 TTS，输出完全正确。

## 6. 测试

两层预案。第一层进 CI（失败即阻断发布）；第二层是开发期手动冒烟，不进 CI。

### 6.1 CI 单元测试（桌面 JVM，零额外测试依赖）

跑 `./gradlew :app:testDebugUnitTest`：

| 测试 | 手段 | 断言 |
|------|------|------|
| 请求形状 | JDK 内置 `com.sun.net.httpserver.HttpServer` 起假服务器，跑真实 `Api.kt` | 路径 `/api/...`、方法、`Authorization: Bearer` 头、列表带 `filter=parent==null`、**扁平 JSON 体**（防回退到会静默丢数据的嵌套 `"memo":{...}`）、PATCH 不带 mask 头 |
| 响应解析 | 实测真实响应存 fixture | 列表 `memos/[]`、错误体 `{"code":5}`、404 映射 |
| 配置读写 | 临时目录 | 存取往返、无配置返回 null |
| 本地存储 | Robolectric（真实 SQLite） | 排序（update→create）、草稿置顶、**离线编辑老备忘按 local_mtime 浮到草稿区顶部**、AND 搜索、LIKE 通配符转义、离线草稿标记、创建后换 id |
| 网关错误分类 | 假 sender 回 502（HTML 正文） | `isGatewayError`：502/503/504 为真，400/401/404/500/501 为假；错误体无 message 字段回落 `HTTP 502` |
| 假服务器 | 直接驱动 `MockStore`（HttpSender 替身），不过网 | CRUD 往返、404 ghost、parent 过滤、分页、增量 filter、跨实例持久化、附件往返 |
| 语音文本 | 纯函数 | commit/partial 解析、中英文拼接空格规则、`join` 直连、坏 JSON 静默、语言码解析、光标插入与选区替换 |

### 6.2 手动冒烟（不进 CI）

模拟器装 APK → 填真实服务器 → 增删改查走一遍；断网存一条草稿 → 联网点“同步”验证草稿推上去。**502 场景**（2027-01-02）：Mac 上起一个只回 502 的假代理（`python3` 一小段），模拟器连 `10.0.2.2:<port>`，新建保存应落草稿置顶。UI 自动化要引 Espresso/UIAutomator，收益配不上成本，不做。

**不做**：instrumentation 单测、UI 快照、coverage 工具。

## 6A. 安全

| 面 | 处置 |
|---|---|
| PAT 存储 | app 私有目录 properties 文件（沙箱保护）+ `allowBackup=false`。不引加密库：密钥同在 keystore，防同一批攻击者，收益≈0 |
| PAT 传输 | 服务器地址由用户输入，无法用 networkSecurityConfig 按域名限制，因此**全局允许明文 + 配置页 http 警告**（模拟器实测：不放宽则 http 服务器直接连不上）。推荐 https（`tailscale serve` 一行拿真证书） |
| 渲染 XSS | Markwon 不启用 raw-HTML 扩展；无 WebView |
| Token 泄漏 | 全链路不打印 token，异常信息不含 Authorization 头 |
| PAT 权限 | memos PAT 无 scope 细分＝账号全权。建议为本 App 单独建 PAT，泄露时单独吊销 |
| 输入边界 | 主/备用地址校验 scheme 必须 http/https、去尾部斜杠；备用地址与主地址相同则拒绝 |

不做 instrumentation 测试、不做 UI 测试（YAGNI）。

## 7. CI

复制 `../samadhi/.github/workflows/android.yml`，两处适配：

- 秘密变量前缀 `SAMADHI_` → `MEMOS_`；
- 产物名 `memos-$VERSION.apk`，notes 里的 samadhi 文案替换。

流程不变：master 推送 → 单测 + release 构建 + 按 run number 发 pre-release（可手动提为正式版）；推 `v*` tag → 同一套构建流程但发**正式版** release（非 pre-release、latest、tag 即该 tag），这是切正式版的正道；PR 只构建。JDK 21（Robolectric 跑 API 36 需要），`android-36` + `build-tools;36.0.0`。语音输入加入后（2027-01-02）两个 job 都多两步：检出 tinyasr 固定 commit 到 `tinyasr-src`、`dtolnay/rust-toolchain@stable` 加 `aarch64-linux-android` target，并把 `TINYASR_SRC` 传给 Gradle（`buildTinyAsr` 任务在 `preBuild` 现场交叉编译）。

## 8. 已确认决策（2026-12-19）

1. minSdk 30，包名 `io.github.dongyuwei.memos`。
2. PAT 存 app 私有目录，不引加密库。
3. 分两步提交：先"列表 + 原文编辑 + 删除"，再加 Markwon 渲染。
4. 传输只允许 https（http 仅限 Tailscale 场景并给出警告）。

## 9. 已确认决策（2027-01-02）

1. 草稿区按本地修改时刻排序、✎ 标记，与已上传区之间加带“已上传”小字的分隔线。
2. 反向代理回的 502/503/504 视为后端不可达 → 自动落草稿；**不加“存为草稿”按钮**（修根因即可；4xx/500 仍不落草稿，避免同步时反复被服务器拒绝）。
3. 语音引擎用 tinyasr（GPL-3.0），只构建 arm64-v8a，模型按需下载不打包，默认中文、设置页可切英文。
4. 语言选择用整行可点的复选框（单选语义），FilterChip 淘汰。
5. 假服务器只做测试替身（`MockStore`，测试源码集）：曾以“演示模式”随 App 发布，真机验证后按用户要求移除，设置页不留开关；REST 调用点统一走 `Settings.api()`。