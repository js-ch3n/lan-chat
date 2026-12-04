# LAN Chat — 完全离线的局域网多人聊天

[English](README.md) | **简体中文**

一部 Android 手机开启个人热点并在 App 内启动内嵌聊天服务器（主机模式），同一热点下的其他手机 / 平板 / 电脑即可通过**浏览器**或**同一个 APK 的客户端模式**加入聊天。整个系统不依赖互联网、云服务或任何第三方 IM 服务，所有数据保存在主机手机本地。

```
┌──────────────────────┐        Wi-Fi 热点（用户手动开启）
│  主机手机 (Host)     │  ┌──► 浏览器  http://主机IP:8080
│  Ktor HTTP + WS      │──┼──► Android 客户端（同一个 APK）
│  Room / SQLite       │  └──► 其他 Android 客户端 …
└──────────────────────┘
```

[![Release](https://img.shields.io/github/v/release/js-ch3n/lan-chat?display_name=tag&label=release)](https://github.com/js-ch3n/lan-chat/releases/latest)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1.20-7F52FF.svg)](https://kotlinlang.org)
[![minSdk](https://img.shields.io/badge/minSdk-26-3DDC84.svg)](https://developer.android.com/about/versions/oreo)
[![Tests](https://img.shields.io/badge/tests-58%20passed-success.svg)](#测试与验证)

## 下载安装

- **APK 下载**：[Releases v1.1.1](https://github.com/js-ch3n/lan-chat/releases/tag/v1.1.1) 中的 `LANChat-debug.apk`（约 22 MB，使用项目固定发布签名，可直接安装；从 v1.0.0 / v1.1.0 升级需先卸载一次，见[构建 APK](#构建-apk)）
- 系统要求：Android 8.0（API 26）及以上
- 安装时需允许「安装未知来源应用」；首次启动主机服务时建议授予通知权限
- 也可以从源码自行构建：见 [构建 APK](#构建-apk)

## 截图

> 截图占位：将图片放入 `docs/screenshots/`（例如 `home.png`、`host.png`、`web-chat.png`），再把下表替换为图片链接。

| 首页 | 主机页（地址 + 二维码） | 浏览器客户端 |
|:---:|:---:|:---:|
| 待补充 | 待补充 | 待补充 |

## 功能一览

| 模块 | 已实现功能 |
|---|---|
| 主机（Host） | 动态检测本机 IPv4（不写死 192.168.43.1）、多候选 IP 可选、手动指定 IP、端口可改（默认 8080）、访问地址 + 二维码（ZXing）、复制 / 分享地址、在线用户列表、启动 / 停止服务、运行状态与日志、跳转系统热点设置、前台服务 + WakeLock 熄屏保活、以本机身份进入聊天 |
| 浏览器客户端 | 输入昵称加入、聊天室列表 / 创建、实时收发、发送者昵称与时间、在线用户侧栏、系统消息（加入 / 离开）、历史记录与向上翻页、自动滚动、断线提示、指数退避自动重连、断线期间消息补齐、XSS 安全渲染、移动端 / 桌面端响应式、深色与浅色主题、**图片消息**（选择 / 拖拽 / 粘贴、本地压缩、上传进度、点击放大）、极光氛围 + 磨砂玻璃 + 棱镜描边 + 新拟态按钮，以及涟漪 / 流光边框 / 乱码解码 / 黏性融合等细节 |
| Android 客户端 | 服务器地址 / 昵称配置页、聊天室列表（创建 / 加入）、原生聊天页、在线用户面板、连接状态条、指数退避重连、心跳检测、消息去重、发送失败提示与重试、历史消息翻页、**发送与查看图片**（自动压缩为 JPEG，长边 ≤ 1440 px） |
| 后端 | `GET /health`、`POST /api/v1/session`、`GET/POST /api/v1/rooms`、`POST /api/v1/rooms/{id}/join`、`GET /api/v1/rooms/{id}/messages`、`GET /api/v1/users/online`、`POST /api/v1/uploads`、`GET /media/{name}`、WebSocket `/ws`；消息先写库再广播；clientMessageId 幂等去重；Token 校验；昵称 / 消息长度 / 聊天室权限校验；限流；图片按魔数识别（仅 PNG / JPEG / GIF / WebP，拒绝 SVG 与 HTML），以不可猜测的文件名保存 |
| 数据库 | Room：`users`、`chat_rooms`、`room_members`、`messages`（服务器重启后历史消息保留，默认公共聊天室；v2 新增 `messages.image_url`，带 v1→v2 迁移） |

## 技术栈

| 模块 | 技术 / 版本 |
|---|---|
| 语言 | Kotlin 2.1.20 |
| UI | Jetpack Compose（BOM 2025.06.01）+ Material 3 |
| HTTP / WebSocket 服务器 | Ktor 3.1.3（CIO 引擎 + WebSockets） |
| HTTP / WebSocket 客户端 | Ktor Client 3.1.3（CIO） |
| 数据库 | Room 2.7.2（SQLite） |
| 二维码 | ZXing Core 3.5.3 |
| 序列化 | kotlinx.serialization 1.8.1 |
| 异步 | Kotlin Coroutines 1.10.2 |
| 构建 | AGP 8.7.3 · Gradle 8.10.2 · JDK 17 |
| 最低系统 | Android 8.0（API 26），compileSdk / targetSdk 35 |

所有依赖版本统一在 `gradle/libs.versions.toml` 中管理。网页资源（`app/src/main/assets/web/`）全部打包在 APK 中，不使用任何 CDN、在线字体或外部 JS。

## 目录结构

```
LANChat/
├── app/
│   ├── build.gradle.kts
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── assets/web/            # 浏览器客户端（index.html / style.css / app.js）
│       │   ├── java/com/lanchat/app/
│       │   │   ├── LanChatApp.kt              # Application + 依赖容器
│       │   │   ├── MainActivity.kt
│       │   │   ├── client/                   # 原生客户端：ViewModel、消息存储
│       │   │   ├── data/SettingsRepository   # DataStore 设置
│       │   │   ├── database/                 # Room 实体 / DAO / AppDatabase
│       │   │   ├── host/HostViewModel        # 主机页状态
│       │   │   ├── model/                    # 协议 DTO、校验
│       │   │   ├── network/                  # IP 检测、地址规范化、退避、Ktor 客户端
│       │   │   ├── server/                   # Ktor 服务器、Hub、Repository、媒体存储、前台服务
│       │   │   ├── ui/                       # Compose 界面（home / host / client / theme）
│       │   │   └── util/                     # 二维码生成、图片压缩
│       │   └── res/
│       └── test/                             # 单元测试 + 集成测试
├── gradle/libs.versions.toml
├── gradlew / gradlew.bat / gradle/wrapper
├── build_apk.sh / build_apk.bat              # 一键构建
├── README.md                                 # 英文版（默认）
├── README.zh-CN.md                           # 本文档（简体中文）
└── dist/LANChat-debug.apk                    # 构建产物
```

## 构建 APK

### 前置条件

- JDK 17 或更高（推荐 [Eclipse Temurin 17](https://adoptium.net/)）
- Android SDK：`platform-tools`、`platforms;android-35`、`build-tools;35.0.0`（安装 Android Studio 或使用 `sdkmanager`），并设置 `ANDROID_HOME`
  ```bash
  sdkmanager "platform-tools" "platforms;android-35" "build-tools;35.0.0"
  ```
- 首次构建需要联网下载 Gradle 与 Maven 依赖；之后可离线构建

### 一键构建

Windows：

```bat
build_apk.bat
```

Linux / Ubuntu / WSL / macOS：

```bash
./build_apk.sh
```

脚本会依次：检查 Java 版本 → 检查 Android SDK（必要时写入 `local.properties`）→ 调用 Gradle Wrapper 执行 `assembleDebug` → 校验 APK → 复制到 `dist/LANChat-debug.apk`。任何一步失败都会以非零退出码结束并打印原因（例如依赖下载失败、端口被占用等），不会伪造成功。

### 标准 Gradle 构建

```bash
./gradlew assembleDebug        # 产物：app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest    # 运行单元测试与集成测试
```

正式发布的 APK 使用**固定签名**，保证后续版本能覆盖安装。私钥放在仓库之外，由项目根目录的 `keystore.properties` 引用（两者都在 `.gitignore` 中）：

```properties
# keystore.properties（不要提交）
storeFile=/absolute/path/to/lanchat-release.jks
storePassword=…
keyAlias=lanchat
keyPassword=…
```

该文件存在时，`debug` 与 `release` 两个变体都用它签名；不存在时回退到 Gradle 默认的 Debug 密钥（`~/.android/debug.keystore`），克隆者仍可直接构建。请务必备份 keystore 与口令——丢失后将无法再更新已安装的 App。

证书 SHA-256：`7F:43:E8:AC:D2:48:74:C9:78:DF:06:82:2C:3C:82:FD:35:D6:27:6B:35:D3:5B:F3:35:0F:35:DF:31:77:5B:FC`

> **从 v1.0.0 / v1.1.0 升级？** 这两个版本用的是各机器本地的 Debug 密钥，Android 会拒绝覆盖安装（`INSTALL_FAILED_UPDATE_INCOMPATIBLE`）。先卸载旧版、安装 v1.1.1 一次，之后所有版本都能正常覆盖安装。

## 安装与使用

### 主机（手机 A）

1. 安装 `dist/LANChat-debug.apk`，打开 **LAN Chat**，点击「创建聊天室」。
2. 在系统设置中开启**个人热点**（App 不会未经授权直接开关热点，页面提供跳转按钮）。
3. 主机页会自动检测热点 / 局域网接口的 IPv4 地址并显示访问地址，例如 `http://192.168.43.1:8080/`。不同厂商热点网段不同（如 `192.168.x.1`），可从候选列表中选择或手动填写 IP；端口默认 8080，可修改。
4. 点击「启动服务」。Android 13 及以上会请求通知权限（前台服务需要）。
5. 其他设备用浏览器打开该地址，或扫描页面上的二维码。

### 浏览器客户端（任意设备）

连接主机热点 → 浏览器访问 `http://主机IP:8080/` → 输入昵称 → 进入聊天室。无需安装任何应用，支持 Android Chrome、iOS Safari、Windows Chrome / Edge 与平板浏览器。

### Android 客户端（手机 B / C）

安装同一个 APK → 「加入聊天室」→ 输入服务器地址（如 `http://192.168.43.1:8080`，也可只输 IP）与昵称 → 连接 → 选择聊天室 → 聊天。主机本人可点击主机页的「以本机身份进入聊天」直接加入。

### 多人局域网测试步骤

1. 手机 A 开启热点并启动服务，确认主机页显示「服务运行中」且有访问地址。
2. 手机 B 连接热点，浏览器访问地址，昵称「Bob」。
3. 手机 C 连接热点，安装 APK 以客户端模式加入，昵称「Carol」。
4. 三方互发消息：应即时到达，显示正确昵称与时间；主机页在线用户数同步更新。
5. 关闭手机 B 的 Wi-Fi 几秒后重新连接：页面显示「连接已断开，正在重连」，恢复后自动补齐断线期间的消息。
6. 在手机 A 停止再启动服务：历史消息仍然存在（SQLite 持久化）。
7. 关闭所有设备的移动数据重复以上测试，功能不受影响（系统完全不访问互联网）。

## 协议说明

### REST

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/health` | 健康检查 `{"status":"ok","version":"1.1.0","server_time":...}` |
| POST | `/api/v1/session` | `{"nickname":"Jason"}` → `{"token":"...","user_id":1,"nickname":"Jason"}` |
| GET | `/api/v1/rooms` | 聊天室列表（含 member_count / online_count） |
| POST | `/api/v1/rooms` | `{"name":"开发组"}` 创建聊天室 |
| POST | `/api/v1/rooms/{id}/join` | 加入聊天室，返回最近 50 条消息与成员 |
| GET | `/api/v1/rooms/{id}/messages` | `?afterId=`（断线补齐）/ `?beforeId=`（向上翻页）/ `?limit=`（≤200） |
| GET | `/api/v1/users/online` | 在线用户，可加 `?roomId=` |
| POST | `/api/v1/uploads` | 请求体为图片原始字节 → `{"url":"/media/<id>.<ext>","size":12345}`；仅 PNG / JPEG / GIF / WebP，≤8 MB |
| GET | `/media/{name}` | 读取已上传图片（无需 token，强缓存 + `nosniff`），随机文件名即访问凭证 |

除 `/health` 与 `/session` 外，均需请求头 `Authorization: Bearer <token>`（也接受 `?token=`）。`/media/*` 由 `<img src>` 直接加载，因此不校验 token，靠 32 位十六进制的随机文件名作为访问凭证。

### WebSocket

连接：`ws://主机IP:8080/ws?token=SESSION_TOKEN&roomId=1`（浏览器无法自定义 Header，因此使用查询参数；服务器不记录含 token 的访问日志）。Token 无效时返回 `error` 帧并以 4001 关闭。

客户端 → 服务器：

```json
{"type":"message.send","payload":{"clientMessageId":"uuid","roomId":1,"content":"Hello everyone!"}}
{"type":"message.send","payload":{"clientMessageId":"uuid","roomId":1,"content":"","imageUrl":"/media/9f3a….jpg"}}
{"type":"room.join","payload":{"roomId":2}}
{"type":"ping"}
```

服务器 → 客户端：`message.new`、`message.ack`（含 messageId / createdAt / duplicate）、`message.error`、`presence.online`、`presence.offline`、`presence.update`（全量在线列表）、`room.joined`、`pong`、`error`。未知 `type` 会被忽略，便于扩展。

消息处理顺序：校验 → 写入 SQLite（`(room_id, client_message_id)` 唯一，重复发送幂等） → `message.ack` 给发送者 → 广播 `message.new` 给聊天室其他成员。

## Android 系统兼容性说明

- **前台服务类型**：`specialUse`（Android 14+ 要求显式声明类型；本地局域网服务器不属于 dataSync 等预定义类型），声明 `FOREGROUND_SERVICE_SPECIAL_USE` 与 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`，运行时使用 `ServiceCompat.startForeground`。
- **通知**：Android 13+ 运行时请求 `POST_NOTIFICATIONS`；通知渠道为低重要性，提供「停止服务」操作。
- **明文流量**：局域网使用 HTTP，通过 `network_security_config` 允许明文，不引入自签名证书。
- **熄屏保活**：前台服务 + `PARTIAL_WAKE_LOCK`。部分厂商系统的省电策略仍可能终止后台服务，可将本应用加入电池优化白名单。
- **停止服务**：先关闭所有 WebSocket，再 `stop()` Ktor 引擎释放端口。
- **网络变化**：主机页每 3 秒重新枚举网络接口刷新 IP。

## 测试与验证

```bash
./gradlew testDebugUnitTest      # 58 个测试，全部通过
```

| 测试类 | 数量 | 覆盖内容 |
|---|---|---|
| `ProtocolTest` | 10 | WebSocket 信封与各 payload 编解码（含规范样例）、未知类型容错、错误帧、`WsUser` / presence 载荷 |
| `ValidationTest` | 5 | 昵称、消息内容、房间名、clientMessageId、Token 格式 |
| `BackoffTest` | 2 | 指数退避增长与上限、抖动范围 |
| `NetworkUtilsTest` | 7 | 地址规范化（含 `ws://` 拒绝、非法 IPv4）、WebSocket URL、接口评分（热点 > 普通 Wi-Fi > 排除蜂窝）、IPv4 校验、本机枚举 |
| `MessageStoreTest` | 7 | 客户端消息合并 / 去重、pending→sent 提升、失败重试、系统消息、排序与 stable key |
| `RateLimiterTest` / `SanitizeAssetPathTest` | 5 | 发送限流、静态资源路径穿越防护、MIME 类型 |
| `ChatServerEngineTest` | 3 | 端口占用检测、真实 CIO 引擎 `0.0.0.0` 绑定、HTTP 可访问、stop 后释放端口、端口被占用时快速失败 |
| `ServerIntegrationTest` | 12 | REST 全部接口 + 鉴权 + 权限校验、WebSocket 收发 / ack / 广播 / presence / 房间切换 / 非法 Token / 重复消息幂等、限流与错误帧、同一 token 重连替换旧连接、文件数据库重启后消息持久化、Hub 广播与会话替换 |
| `RealServerE2ETest` | 1 | 真实 CIO 服务器（真实端口）+ 真实 HTTP/WebSocket 客户端：网页资源、会话、房间、实时消息、REST 历史 |
| `ImageMessageTest` | 4 | 图片上传 → `/media/{name}` 按嗅探结果回传 → 图片消息 ack 与历史 → 未知 imageUrl / 非图片内容被拒绝 → 无 token 上传被拒绝 |
| `MainActivitySmokeTest` | 2 | Robolectric + Compose：启动 `MainActivity`，首页渲染、进入主机页、进入客户端配置页均不崩溃 |

说明：

- 集成测试使用**真实 Room/SQLite 数据库**与 **Ktor 测试引擎**；`RealServerE2ETest` 使用真实网络端口。
- 受限环境（家目录或系统临时目录不可写）可设置 `ROBOLECTRIC_DEPS_DIR` 指向已下载的 `android-all` jar 目录以离线运行；测试临时目录固定为项目内 `.tmp/`，避免 Windows 长路径问题。
- 本仓库在**无 Android 真机 / 模拟器**的环境中完成开发与构建，以上测试全部在 JVM 上执行。真机上的热点连通性、熄屏保活、厂商后台限制等行为未能实测，请按上文「多人局域网测试步骤」验证。

## 构建验证结果

| 项目 | 值 |
|---|---|
| APK 路径 | `dist/LANChat-debug.apk`（发布在 [Releases · v1.1.1](https://github.com/js-ch3n/lan-chat/releases/tag/v1.1.1)） |
| 大小 | 23,103,735 字节（约 22 MB） |
| SHA-256 | `54B3E2AB1236BB7FF522DF068017FACB8EEDFECB1F455D6A74A56F96AE1D084D` |
| 包名 / 版本 | `com.lanchat.app` / 1.1.1 (versionCode 3) |
| minSdk / targetSdk / compileSdk | 26 / 35 / 35 |
| 签名 | 项目固定发布密钥，APK Signature Scheme v1+v2+v3；证书 SHA-256 `7F43E8AC…5BFC` |
| 内置网页 | `assets/web/index.html`、`assets/web/style.css`、`assets/web/app.js` |
| Manifest | `ChatService` 声明 `foregroundServiceType=0x40000000`（specialUse）与 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` |

## 已知限制

- 支持图片，暂不支持文件与语音消息（1.1 聚焦稳定的文字与图片聊天）。
- 上传的图片保存在主机上，最多保留 4000 个文件（超出后删除最旧的），没有按聊天室配额。
- 不自动开启或关闭系统热点（由用户手动开启，App 提供跳转）。
- 昵称全局唯一：离线后同一昵称可被重新使用并继承历史身份。
- 没有账号体系与端到端加密，适用于可信的局域网环境；图片地址无需 token 即可访问，拿到链接即可查看。
- 未在真实多机热点环境中验证（见「测试与验证」说明）。

## 贡献

欢迎提 Issue 或 PR。提交前请确保 `./gradlew testDebugUnitTest` 全部通过。

## 许可证

本项目基于 [MIT License](LICENSE) 开源，© 2026 js-ch3n。
