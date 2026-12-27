# Personal defaults

## Network access

- 本机直连外网受限。任何需要下载网络资源的命令（curl/wget 下载、git clone/fetch 远程仓库等），都必须通过 `proxychains4` 前缀执行，例如：`proxychains4 curl -O <url>`。生效配置为 `~/.proxychains/proxychains.conf`，链路是 `socks5 127.0.0.1 1080`（本机 brook 客户端）。
- 若不确定目标是否可直连，先用 `proxychains4` 执行；已确认可直连的局域网/本机地址除外。
- 例外——Go 程序（go build/test/mod download、gopls、gomobile 等自身发起的下载）：proxychains4 的动态注入对 Go 的直接系统调用无效，也不要用 ALL_PROXY（`go` 命令不认）。正确做法：`HTTPS_PROXY=socks5://127.0.0.1:1080 HTTP_PROXY=socks5://127.0.0.1:1080 go build ./...`（Go 的 HTTPS_PROXY 支持 socks5 scheme）。本仓库 go.mod 要求 go>=1.24 而本机是 1.23，还需加 `GOTOOLCHAIN=auto`。
- JVM/Gradle 下载依赖同理不走 proxychains4：用 `-Dhttp.proxyHost=127.0.0.1 -Dhttp.proxyPort=8010 -Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=8010`（本机 brook 客户端在 127.0.0.1:8010 提供 HTTP 代理，1080 为 socks5；JVM 代理属性不支持 socks5）。
- 走同一代理的等价手段（socks5://127.0.0.1:1080）优先级：原生代理参数 > 环境变量 > proxychains4。

## adb 真机 UI 验证（uiautomator dump 的滚动陷阱）

- `uiautomator dump` / 截图只包含**当前视口内已组合**的节点：LazyColumn 只组合视口附近的条目，滚动位置不在顶部时，**顶部的条目（如最新 memo）根本不在 dump 里**。已两次因此误判“列表里没有 X”（2026-12-27：quick sync 的测试 memo 其实已拉到，只是视口停在列表中部）。
- 下否定结论（“X 不在列表里”）之前，必须先把列表滚回顶部再 dump：`adb shell input swipe 540 600 540 1900 200`（手指向下滑 = 视口回到顶部）重复 2–3 次；或先确认 dump 里能看到列表第一行。
- 反之，“看见了 X”只在视口内有效，不能据此推断排序或全量状态。

## memos info
Note: my memos server (mac mini, launchd com.usememos.memos, port 5230, data /Users/shibite/.memos) is Version: 26.11.3, Commit: 09a874553a767d0b627c430b896809cf4cf8c3e6, DB schema 26.11.1. This app targets memos >= 26.10: REST prefix is /api (no v1), /api/v1 returns 410, and a comment is a memo with a `parent` (ListMemoComments is gone; list with `filter=parent == "memos/<id>"`). Comments need the USAGE_LIMITS instance setting to stay under the per-memo content limit.
You can check the latest source code of memos at ../memos.
