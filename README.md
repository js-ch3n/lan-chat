# LAN Chat — Fully Offline LAN Multi-User Chat

**English** | [简体中文](README.zh-CN.md)

One Android phone turns on its personal hotspot and starts the built-in chat server from inside the app (host mode). Other phones, tablets, and computers on the same hotspot can join through a **browser** or through the **client mode of the same APK**. The system needs no internet access, no cloud service, and no third-party IM service; all data stays on the host phone.

```
┌──────────────────────┐        Wi-Fi hotspot (enabled by the user)
│  Host phone (Host)   │  ┌──► Browser  http://HOST_IP:8080
│  Ktor HTTP + WS      │──┼──► Android client (same APK)
│  Room / SQLite       │  └──► Other Android clients …
└──────────────────────┘
```

[![Release](https://img.shields.io/github/v/release/js-ch3n/lan-chat?display_name=tag&label=release)](https://github.com/js-ch3n/lan-chat/releases/latest)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1.20-7F52FF.svg)](https://kotlinlang.org)
[![minSdk](https://img.shields.io/badge/minSdk-26-3DDC84.svg)](https://developer.android.com/about/versions/oreo)
[![Tests](https://img.shields.io/badge/tests-58%20passed-success.svg)](#testing-and-verification)

## Download and Install

- **APK download**: `LANChat-debug.apk` from [Releases v1.1.1](https://github.com/js-ch3n/lan-chat/releases/tag/v1.1.1) (~22 MB, signed with the project release key, installs directly; upgrading from v1.0.0 / v1.1.0 needs one uninstall, see [Build the APK](#build-the-apk))
- Requirements: Android 8.0 (API 26) or newer
- Installation needs "Install unknown apps" permission; allowing notification permission is recommended the first time you start the host service
- You can also build it yourself from source: see [Build the APK](#build-the-apk)

## Screenshots

> Placeholder: put the images in `docs/screenshots/` (for example `home.png`, `host.png`, `web-chat.png`), then replace the table below with image links.

| Home | Host page (address + QR code) | Browser client |
|:---:|:---:|:---:|
| To be added | To be added | To be added |

## Feature Overview

| Area | Implemented |
|---|---|
| Host | Dynamic detection of the local IPv4 address (not hard-coded to `192.168.43.1`), multiple candidate IPs to choose from, manual IP entry, configurable port (default 8080), access URL + QR code (ZXing), copy / share the address, online user list, start / stop the service, runtime status and logs, shortcut to the system hotspot settings, foreground service + WakeLock to survive screen-off, join the chat as the host device itself |
| Browser client | Join with a nickname, room list / create room, real-time send and receive, sender nickname and time, online-user sidebar, system messages (join / leave), history with scroll-up paging, auto-scroll, disconnect notice, exponential-backoff auto reconnect, backfill of messages missed while offline, XSS-safe rendering, responsive on mobile and desktop, dark and light themes, **image messages** (pick / drag-and-drop / paste, client-side compression, upload progress, click to zoom), aurora background with frosted glass, prism edges, neumorphic buttons and ripple / flowing-border / scramble-decode / gooey details |
| Android client | Server address / nickname setup screen, room list (create / join), native chat screen, online-user panel, connection status bar, exponential-backoff reconnect, heartbeat detection, message deduplication, send-failure notice with retry, history paging, **send and view images** (auto-compressed to JPEG, long edge ≤ 1440 px) |
| Backend | `GET /health`, `POST /api/v1/session`, `GET/POST /api/v1/rooms`, `POST /api/v1/rooms/{id}/join`, `GET /api/v1/rooms/{id}/messages`, `GET /api/v1/users/online`, `POST /api/v1/uploads`, `GET /media/{name}`, WebSocket `/ws`; messages are written to the database before broadcast; idempotent deduplication by `clientMessageId`; token validation; nickname / message length / room permission checks; rate limiting; image uploads are identified by magic bytes (PNG / JPEG / GIF / WebP only — SVG and HTML are rejected) and stored under unguessable file names |
| Database | Room: `users`, `chat_rooms`, `room_members`, `messages` (history is kept across server restarts; there is a default public room; schema v2 adds `messages.image_url`, with a v1→v2 migration) |

## Tech Stack

| Area | Technology / version |
|---|---|
| Language | Kotlin 2.1.20 |
| UI | Jetpack Compose (BOM 2025.06.01) + Material 3 |
| HTTP / WebSocket server | Ktor 3.1.3 (CIO engine + WebSockets) |
| HTTP / WebSocket client | Ktor Client 3.1.3 (CIO) |
| Database | Room 2.7.2 (SQLite) |
| QR code | ZXing Core 3.5.3 |
| Serialization | kotlinx.serialization 1.8.1 |
| Async | Kotlin Coroutines 1.10.2 |
| Build | AGP 8.7.3 · Gradle 8.10.2 · JDK 17 |
| Minimum OS | Android 8.0 (API 26), compileSdk / targetSdk 35 |

All dependency versions are managed in `gradle/libs.versions.toml`. The web assets (`app/src/main/assets/web/`) are fully bundled in the APK — no CDN, online fonts, or external JS is used.

## Project Layout

```
LANChat/
├── app/
│   ├── build.gradle.kts
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── assets/web/            # Browser client (index.html / style.css / app.js)
│       │   ├── java/com/lanchat/app/
│       │   │   ├── LanChatApp.kt              # Application + dependency container
│       │   │   ├── MainActivity.kt
│       │   │   ├── client/                   # Native client: ViewModel, message store
│       │   │   ├── data/SettingsRepository   # DataStore settings
│       │   │   ├── database/                 # Room entities / DAOs / AppDatabase
│       │   │   ├── host/HostViewModel        # Host screen state
│       │   │   ├── model/                    # Protocol DTOs, validation
│       │   │   ├── network/                  # IP detection, address normalization, backoff, Ktor client
│       │   │   ├── server/                   # Ktor server, hub, repository, media store, foreground service
│       │   │   ├── ui/                       # Compose UI (home / host / client / theme)
│       │   │   └── util/                     # QR code generator, image compressor
│       │   └── res/
│       └── test/                             # Unit tests + integration tests
├── gradle/libs.versions.toml
├── gradlew / gradlew.bat / gradle/wrapper
├── build_apk.sh / build_apk.bat              # One-command build
├── README.md                                 # This file (English)
├── README.zh-CN.md                           # 简体中文
└── dist/LANChat-debug.apk                    # Build output
```

## Build the APK

### Prerequisites

- JDK 17 or newer (recommended: [Eclipse Temurin 17](https://adoptium.net/))
- Android SDK: `platform-tools`, `platforms;android-35`, `build-tools;35.0.0` (install Android Studio or use `sdkmanager`) with `ANDROID_HOME` set
  ```bash
  sdkmanager "platform-tools" "platforms;android-35" "build-tools;35.0.0"
  ```
- The first build needs network access to download Gradle and Maven dependencies; later builds can run offline

### One-command build

Windows:

```bat
build_apk.bat
```

Linux / Ubuntu / WSL / macOS:

```bash
./build_apk.sh
```

The script runs the following in order: check the Java version → check the Android SDK (writing `local.properties` if needed) → run the Gradle Wrapper's `assembleDebug` → verify the APK → copy it to `dist/LANChat-debug.apk`. If any step fails it exits with a non-zero code and prints the reason (for example a dependency download failure or a port already in use); it never fakes success.

### Standard Gradle build

```bash
./gradlew assembleDebug        # Output: app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest    # Run unit tests and integration tests
```

Release builds are signed with a **fixed project key** so that later versions install over earlier ones. The key lives outside the repository and is referenced by `keystore.properties` in the project root (both are git-ignored):

```properties
# keystore.properties (never commit this file)
storeFile=/absolute/path/to/lanchat-release.jks
storePassword=…
keyAlias=lanchat
keyPassword=…
```

When that file is present, **both** `debug` and `release` variants are signed with it; when it is absent the build falls back to Gradle's default debug key (`~/.android/debug.keystore`) so a fresh clone still builds. The keystore and its passwords must be backed up — losing them means no future version can update an installed app.

Certificate SHA-256: `7F:43:E8:AC:D2:48:74:C9:78:DF:06:82:2C:3C:82:FD:35:D6:27:6B:35:D3:5B:F3:35:0F:35:DF:31:77:5B:FC`

> **Upgrading from v1.0.0 / v1.1.0?** Those two releases were signed with machine-local debug keys, so Android refuses to update them (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`). Uninstall the old app once, install v1.1.1, and every later version will update normally.

## Install and Use

### Host (phone A)

1. Install `dist/LANChat-debug.apk`, open **LAN Chat**, and tap "Create a chat room".
2. Turn on the **personal hotspot** in the system settings (the app never toggles the hotspot without permission; the screen offers a shortcut there).
3. The host screen detects the IPv4 address of the hotspot / LAN interface automatically and shows the access URL, for example `http://192.168.43.1:8080/`. Hotspot subnets differ between vendors (for example `192.168.x.1`); pick one from the candidate list or type an IP manually. The port defaults to 8080 and can be changed.
4. Tap "Start server". On Android 13 and newer the app requests notification permission (required by the foreground service).
5. Other devices open that address in a browser, or scan the QR code on the screen.

### Browser client (any device)

Connect to the host hotspot → open `http://HOST_IP:8080/` in a browser → enter a nickname → join the room. No app installation is needed; Android Chrome, iOS Safari, Windows Chrome / Edge, and tablet browsers are supported.

### Android client (phones B / C)

Install the same APK → "Join a chat room" → enter the server address (for example `http://192.168.43.1:8080`; an IP alone also works) and a nickname → connect → choose a room → chat. The host can tap "Join the chat as this device" on the host screen to join directly.

### Multi-device LAN test procedure

1. Phone A turns on the hotspot and starts the service; confirm the host screen shows "Server running" and an access URL.
2. Phone B joins the hotspot, opens the address in a browser, and uses the nickname "Bob".
3. Phone C joins the hotspot, installs the APK, joins in client mode, and uses the nickname "Carol".
4. All three exchange messages: they should arrive instantly with the correct nickname and time; the online user count on the host screen updates as well.
5. Turn off phone B's Wi-Fi for a few seconds and reconnect: the page shows "Disconnected, reconnecting" and backfills the messages missed while offline once the connection is restored.
6. Stop and restart the service on phone A: the history is still there (SQLite persistence).
7. Turn off mobile data on all devices and repeat the tests; functionality is unaffected (the system never touches the internet).

## Protocol

### REST

| Method | Path | Description |
|---|---|---|
| GET | `/health` | Health check `{"status":"ok","version":"1.1.0","server_time":...}` |
| POST | `/api/v1/session` | `{"nickname":"Jason"}` → `{"token":"...","user_id":1,"nickname":"Jason"}` |
| GET | `/api/v1/rooms` | Room list (with `member_count` / `online_count`) |
| POST | `/api/v1/rooms` | `{"name":"Dev Team"}` creates a room |
| POST | `/api/v1/rooms/{id}/join` | Join a room; returns the last 50 messages and the members |
| GET | `/api/v1/rooms/{id}/messages` | `?afterId=` (backfill after a disconnect) / `?beforeId=` (scroll-up paging) / `?limit=` (≤200) |
| GET | `/api/v1/users/online` | Online users, optionally with `?roomId=` |
| POST | `/api/v1/uploads` | Raw image bytes in the body → `{"url":"/media/<id>.<ext>","size":12345}`; PNG / JPEG / GIF / WebP only, ≤8 MB |
| GET | `/media/{name}` | Serve an uploaded image (unauthenticated, cache-immutable, `nosniff`); the random file name is the capability |

All endpoints except `/health` and `/session` require the header `Authorization: Bearer <token>` (`?token=` is also accepted). `/media/*` is served without a token because it is loaded by `<img src>`; the 32-hex-character file name is unguessable and acts as the access key.

### WebSocket

Connect: `ws://HOST_IP:8080/ws?token=SESSION_TOKEN&roomId=1` (browsers cannot set custom headers, so the token travels as a query parameter; the server does not log requests containing a token). An invalid token receives an `error` frame and is closed with 4001.

Client → server:

```json
{"type":"message.send","payload":{"clientMessageId":"uuid","roomId":1,"content":"Hello everyone!"}}
{"type":"message.send","payload":{"clientMessageId":"uuid","roomId":1,"content":"","imageUrl":"/media/9f3a….jpg"}}
{"type":"room.join","payload":{"roomId":2}}
{"type":"ping"}
```

Server → client: `message.new`, `message.ack` (with `messageId` / `createdAt` / `duplicate`), `message.error`, `presence.online`, `presence.offline`, `presence.update` (full online list), `room.joined`, `pong`, `error`. Unknown `type` values are ignored so the protocol stays extensible.

Message handling order: validate → write to SQLite (`(room_id, client_message_id)` is unique, so re-sends are idempotent) → `message.ack` to the sender → broadcast `message.new` to the other room members.

## Android Platform Notes

- **Foreground service type**: `specialUse` (Android 14+ requires an explicit type, and a local LAN server is not one of the predefined types such as `dataSync`). Declares `FOREGROUND_SERVICE_SPECIAL_USE` and `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`, and starts via `ServiceCompat.startForeground` at runtime.
- **Notifications**: Android 13+ requests `POST_NOTIFICATIONS` at runtime; the channel is low importance and offers a "Stop server" action.
- **Cleartext traffic**: the LAN uses HTTP, allowed through `network_security_config`; no self-signed certificates are introduced.
- **Screen-off keep-alive**: foreground service + `PARTIAL_WAKE_LOCK`. Power-saving policies on some vendor ROMs may still kill background services; add this app to the battery-optimization allowlist.
- **Stopping the service**: close all WebSockets first, then `stop()` the Ktor engine to release the port.
- **Network changes**: the host screen re-enumerates network interfaces every 3 seconds to refresh the IP.

## Testing and Verification

```bash
./gradlew testDebugUnitTest      # 58 tests, all passing
```

| Test class | Count | Coverage |
|---|---|---|
| `ProtocolTest` | 10 | WebSocket envelope and payload encoding / decoding (including the canonical samples), tolerance of unknown types, error frames, `WsUser` / presence payloads |
| `ValidationTest` | 5 | Nickname, message content, room name, `clientMessageId`, token format |
| `BackoffTest` | 2 | Exponential-backoff growth and cap, jitter range |
| `NetworkUtilsTest` | 7 | Address normalization (including `ws://` rejection and invalid IPv4), WebSocket URL, interface scoring (hotspot > regular Wi-Fi > cellular excluded), IPv4 validation, local enumeration |
| `MessageStoreTest` | 7 | Client-side message merge / deduplication, pending→sent promotion, retry after failure, system messages, ordering and stable keys |
| `RateLimiterTest` / `SanitizeAssetPathTest` | 5 | Send rate limiting, static-asset path traversal protection, MIME types |
| `ChatServerEngineTest` | 3 | Port-in-use detection, a real CIO engine binding to `0.0.0.0`, HTTP reachability, port release after `stop`, fast failure when the port is taken |
| `ServerIntegrationTest` | 12 | Every REST endpoint + auth + permission checks, WebSocket send / receive / ack / broadcast / presence / room switching / invalid token / duplicate-message idempotency, rate limiting and error frames, reconnect with the same token replacing the old connection, message persistence after a restart with a file database, hub broadcast and session replacement |
| `RealServerE2ETest` | 1 | Real CIO server (real port) + real HTTP/WebSocket client: web assets, session, rooms, real-time messages, REST history |
| `ImageMessageTest` | 4 | Image upload → `/media/{name}` serving with the sniffed content type → image message ack + history → rejection of unknown `imageUrl` / non-image payloads → upload without a token |
| `MainActivitySmokeTest` | 2 | Robolectric + Compose: launching `MainActivity`, rendering the home screen, and opening the host and client setup screens all without crashing |

Notes:

- The integration tests use a **real Room/SQLite database** and the **Ktor test engine**; `RealServerE2ETest` uses a real network port.
- In restricted environments (home directory or system temp directory not writable), set `ROBOLECTRIC_DEPS_DIR` to a directory containing the downloaded `android-all` jar to run offline. The test temp directory is fixed to `.tmp/` inside the project to avoid Windows long-path problems.
- This repository was developed and built in an environment **without a real Android device or emulator**; all tests above run on the JVM. Real-device behavior such as hotspot connectivity, screen-off keep-alive, and vendor background restrictions has not been verified — check it with the "Multi-device LAN test procedure" above.

## Build Verification Results

| Item | Value |
|---|---|
| APK path | `dist/LANChat-debug.apk` (published in [Releases · v1.1.1](https://github.com/js-ch3n/lan-chat/releases/tag/v1.1.1)) |
| Size | 23,103,735 bytes (~22 MB) |
| SHA-256 | `54B3E2AB1236BB7FF522DF068017FACB8EEDFECB1F455D6A74A56F96AE1D084D` |
| Package / version | `com.lanchat.app` / 1.1.1 (versionCode 3) |
| minSdk / targetSdk / compileSdk | 26 / 35 / 35 |
| Signing | Project release key, APK Signature Scheme v1+v2+v3; certificate SHA-256 `7F43E8AC…5BFC` |
| Bundled web assets | `assets/web/index.html`, `assets/web/style.css`, `assets/web/app.js` |
| Manifest | `ChatService` declares `foregroundServiceType=0x40000000` (specialUse) and `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` |

## Known Limitations

- Images are supported; files and voice messages are not (v1.1 focuses on reliable text and picture chat).
- Uploaded images are kept on the host and capped at 4000 files (oldest deleted first); there is no per-room quota.
- The app does not turn the system hotspot on or off by itself (the user does it manually; the app offers a shortcut).
- Nicknames are globally unique: once offline, the same nickname can be taken again and inherits the previous identity's history.
- No account system and no end-to-end encryption; intended for trusted LAN environments. Uploaded images are reachable by URL without a token, so anyone who can guess or obtain a link can view it.
- Not verified on a real multi-device hotspot setup (see the notes under "Testing and Verification").

## Contributing

Issues and pull requests are welcome. Make sure `./gradlew testDebugUnitTest` passes before submitting.

## License

Released under the [MIT License](LICENSE), © 2026 js-ch3n.
