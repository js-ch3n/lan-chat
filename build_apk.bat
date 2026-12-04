@echo off
setlocal EnableExtensions EnableDelayedExpansion

rem ============================================================
rem  LAN Chat - one-click Debug APK build (Windows)
rem  Usage: build_apk.bat [extra gradlew arguments]
rem ============================================================
set "SCRIPT_DIR=%~dp0"
set "PROJECT_DIR=%SCRIPT_DIR%"
set "DIST_DIR=%PROJECT_DIR%dist"
set "APK_NAME=LANChat-debug.apk"
set "GRADLEW=%PROJECT_DIR%gradlew.bat"
set "SRC_APK=%PROJECT_DIR%app\build\outputs\apk\debug\app-debug.apk"

echo ============================================================
echo   LAN Chat - Build Debug APK
echo ============================================================
echo.

rem ---------- 1. Java ----------
set "JAVA_BIN="
if defined JAVA_HOME (
    if exist "%JAVA_HOME%\bin\java.exe" (
        set "JAVA_BIN=%JAVA_HOME%\bin\java.exe"
        set "PATH=%JAVA_HOME%\bin;%PATH%"
    )
)
if not defined JAVA_BIN (
    for %%j in (java.exe) do if not defined JAVA_BIN set "JAVA_BIN=%%~$PATH:j"
)
if not defined JAVA_BIN (
    echo [ERROR] Java not found. Install JDK 17+ and set JAVA_HOME or add java to PATH.
    echo         Recommended: Eclipse Temurin 17  https://adoptium.net/
    exit /b 1
)
echo [1/5] Java: %JAVA_BIN%
set "JV="
for /f "tokens=3" %%v in ('java -version 2^>^&1 ^| findstr /i "version"') do if not defined JV set "JV=%%~v"
if not defined JV (
    echo [ERROR] Unable to read the Java version.
    exit /b 1
)
set "JAVA_MAJOR="
for /f "delims=. tokens=1,2" %%a in ("!JV!") do (
    if "%%a"=="1" ( set "JAVA_MAJOR=%%b" ) else ( set "JAVA_MAJOR=%%a" )
)
echo       version !JV! ^(major !JAVA_MAJOR!^)
if !JAVA_MAJOR! LSS 17 (
    echo [ERROR] JDK 17 or newer is required ^(found !JV!^). Android Gradle Plugin 8.x does not support older JDKs.
    exit /b 1
)

rem ---------- 2. Android SDK ----------
set "SDK_DIR="
if defined ANDROID_HOME if exist "%ANDROID_HOME%\platforms" set "SDK_DIR=%ANDROID_HOME%"
if not defined SDK_DIR if defined ANDROID_SDK_ROOT if exist "%ANDROID_SDK_ROOT%\platforms" set "SDK_DIR=%ANDROID_SDK_ROOT%"
if not defined SDK_DIR if exist "%LOCALAPPDATA%\Android\Sdk\platforms" set "SDK_DIR=%LOCALAPPDATA%\Android\Sdk"
if not defined SDK_DIR (
    echo [ERROR] Android SDK not found. Install Android Studio or the command line tools and
    echo         set ANDROID_HOME ^(e.g. C:\Users\you\AppData\Local\Android\Sdk^).
    echo         Required packages: platform-tools, platforms;android-35, build-tools;35.0.0
    exit /b 1
)
if not exist "%SDK_DIR%\platforms\android-35" (
    echo [WARN] Missing platforms;android-35 - Gradle will try to download it ^(network required^).
)
if not exist "%SDK_DIR%\build-tools\35.0.0" (
    echo [WARN] Missing build-tools;35.0.0 - Gradle will try to download it ^(network required^).
)
echo [2/5] Android SDK: %SDK_DIR%
set "SDK_DIR_FS=!SDK_DIR:\=/!"
set "LOCAL_PROPS=%PROJECT_DIR%local.properties"
findstr /b /c:"sdk.dir=" "%LOCAL_PROPS%" >nul 2>nul
if errorlevel 1 (
    echo sdk.dir=!SDK_DIR_FS!>>"%LOCAL_PROPS%"
    echo       wrote local.properties
)

rem ---------- 3. Gradle Wrapper ----------
if not exist "%GRADLEW%" (
    echo [ERROR] gradlew.bat / gradle/wrapper is missing. The project is incomplete.
    exit /b 1
)
echo [3/5] Gradle Wrapper: %GRADLEW%

rem ---------- 4. Build ----------
echo [4/5] Running assembleDebug ...
echo.
pushd "%PROJECT_DIR%"
call "%GRADLEW%" assembleDebug --console=plain %*
set "BUILD_EXIT=%ERRORLEVEL%"
popd
echo.
if not "%BUILD_EXIT%"=="0" (
    echo [ERROR] Gradle build failed ^(exit code %BUILD_EXIT%^). See the log above.
    echo         If dependency download failed, check your network or configure a Gradle proxy
    echo         in %%USERPROFILE%%\.gradle\gradle.properties ^(systemProp.https.proxyHost / proxyPort^).
    exit /b %BUILD_EXIT%
)

rem ---------- 5. Copy APK ----------
if not exist "%SRC_APK%" (
    echo [ERROR] Build succeeded but %SRC_APK% is missing.
    exit /b 1
)
if not exist "%DIST_DIR%" mkdir "%DIST_DIR%"
copy /y "%SRC_APK%" "%DIST_DIR%\%APK_NAME%" >nul
if errorlevel 1 (
    echo [ERROR] Unable to copy the APK into %DIST_DIR%
    exit /b 1
)
for %%f in ("%DIST_DIR%\%APK_NAME%") do set "APK_SIZE=%%~zf"
echo [5/5] APK ready: %DIST_DIR%\%APK_NAME% ^(!APK_SIZE! bytes^)
echo.
echo Install: adb install -r "%DIST_DIR%\%APK_NAME%"
echo ============================================================
endlocal
exit /b 0
