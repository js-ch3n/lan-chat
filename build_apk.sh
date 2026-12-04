#!/usr/bin/env bash
# ============================================================
#  LAN Chat - 一键构建 Debug APK (Linux / Ubuntu / WSL / macOS)
#  用法: ./build_apk.sh [额外的 gradlew 参数]
# ============================================================
set -u

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$SCRIPT_DIR"
DIST_DIR="$PROJECT_DIR/dist"
APK_NAME="LANChat-debug.apk"
SRC_APK="$PROJECT_DIR/app/build/outputs/apk/debug/app-debug.apk"

log()  { printf '%s\n' "$*"; }
die()  { printf '[ERROR] %s\n' "$*" >&2; exit 1; }

echo "============================================================"
echo "  LAN Chat - Build Debug APK"
echo "============================================================"
echo

# ---------- 1. 检查 Java ----------
JAVA_BIN=""
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
    JAVA_BIN="$JAVA_HOME/bin/java"
    export PATH="$JAVA_HOME/bin:$PATH"
fi
if [ -z "$JAVA_BIN" ]; then
    JAVA_BIN="$(command -v java 2>/dev/null || true)"
fi
[ -n "$JAVA_BIN" ] || die "未找到 Java。请安装 JDK 17 或更高版本，并设置 JAVA_HOME 或将 java 加入 PATH。推荐: Eclipse Temurin 17  https://adoptium.net/"
JV="$("$JAVA_BIN" -version 2>&1 | awk -F'"' '/version/ {print $2; exit}')"
[ -n "$JV" ] || die "无法获取 Java 版本。"
JAVA_MAJOR="${JV%%.*}"
if [ "$JAVA_MAJOR" = "1" ]; then JAVA_MAJOR="$(echo "$JV" | cut -d. -f2)"; fi
log "[1/5] Java: $JAVA_BIN (版本 $JV)"
[ "$JAVA_MAJOR" -ge 17 ] 2>/dev/null || die "需要 JDK 17 或更高版本（当前 $JV）。Android Gradle Plugin 8.x 不支持更低的 JDK。"

# ---------- 2. 检查 Android SDK ----------
SDK_DIR=""
if [ -n "${ANDROID_HOME:-}" ] && [ -d "$ANDROID_HOME/platforms" ]; then SDK_DIR="$ANDROID_HOME"; fi
if [ -z "$SDK_DIR" ] && [ -n "${ANDROID_SDK_ROOT:-}" ] && [ -d "$ANDROID_SDK_ROOT/platforms" ]; then SDK_DIR="$ANDROID_SDK_ROOT"; fi
if [ -z "$SDK_DIR" ] && [ -d "$HOME/Android/Sdk/platforms" ]; then SDK_DIR="$HOME/Android/Sdk"; fi
if [ -z "$SDK_DIR" ] && [ -d "$HOME/Library/Android/sdk/platforms" ]; then SDK_DIR="$HOME/Library/Android/sdk"; fi
[ -n "$SDK_DIR" ] || die "未找到 Android SDK。请安装 Android Studio 或命令行工具，并设置 ANDROID_HOME。需要 platform-tools、platforms;android-35、build-tools;35.0.0。"
[ -d "$SDK_DIR/platforms/android-35" ] || log "[WARN] SDK 中缺少 platforms;android-35，Gradle 将尝试自动下载（需要网络）。"
[ -d "$SDK_DIR/build-tools/35.0.0" ] || log "[WARN] SDK 中缺少 build-tools;35.0.0，Gradle 将尝试自动下载（需要网络）。"
log "[2/5] Android SDK: $SDK_DIR"
LOCAL_PROPS="$PROJECT_DIR/local.properties"
if ! grep -q '^sdk.dir=' "$LOCAL_PROPS" 2>/dev/null; then
    echo "sdk.dir=$SDK_DIR" >> "$LOCAL_PROPS"
    log "      已写入 local.properties"
fi

# ---------- 3. 检查 Gradle Wrapper ----------
[ -f "$PROJECT_DIR/gradlew" ] || die "缺少 gradlew / gradle/wrapper。请确认项目完整。"
chmod +x "$PROJECT_DIR/gradlew" 2>/dev/null || true
log "[3/5] Gradle Wrapper: $PROJECT_DIR/gradlew"

# ---------- 4. 构建 ----------
log "[4/5] 执行 assembleDebug ..."
echo
cd "$PROJECT_DIR" || die "无法进入项目目录"
./gradlew assembleDebug --console=plain "$@"
BUILD_EXIT=$?
echo
[ "$BUILD_EXIT" -eq 0 ] || die "Gradle 构建失败（退出码 $BUILD_EXIT）。请查看上方日志。若为依赖下载失败，请检查网络或配置 Gradle 代理（~/.gradle/gradle.properties 中的 systemProp.https.proxyHost）。"

# ---------- 5. 检查并复制 APK ----------
[ -f "$SRC_APK" ] || die "构建报告成功，但未找到 $SRC_APK"
mkdir -p "$DIST_DIR" || die "无法创建 $DIST_DIR"
cp -f "$SRC_APK" "$DIST_DIR/$APK_NAME" || die "无法复制 APK 到 $DIST_DIR"
APK_SIZE="$(wc -c < "$DIST_DIR/$APK_NAME" | tr -d ' ')"
log "[5/5] APK 已生成: $DIST_DIR/$APK_NAME ($APK_SIZE 字节)"
echo
log "安装: adb install -r \"$DIST_DIR/$APK_NAME\""
echo "============================================================"
exit 0
