# TVBrowser 系統架構文件

## 1. 專案概覽

- **應用程式名稱**：TVBrowser
- **Application ID**：`com.samchiennet`（Kotlin `namespace` 為 `com.tvbrowser`）
- **目前版本**：`v1.2.2`（`versionCode = 5`）
- **目標平台**：Android TV（`minSdk = 26` / `targetSdk = 35` / `compileSdk = 35`，Java 17，Kotlin `2.0.21`）
- **設計目標**：專為低記憶體（如 1.38 GB RAM Android 11 電視）與遙控器 D-pad 操作最佳化的輕量級網頁與影音瀏覽器，採用標準 Android Views + ViewBinding（無 Compose / GeckoView 額外負擔）。

---

## 2. 核心功能與特色

1. **D-pad 虛擬鼠標與節流懸停 (`DpadCursorController` / `CursorOverlayView`)**
   - 支援遙控器方向鍵移動虛擬游標、觸發邊緣捲動、長按加速與模擬觸控點擊（`SOURCE_TOUCHSCREEN`）。
   - 支援游標模式（`CURSOR`）與焦點模式（`FOCUS`）切換；游標移動時對 `ACTION_HOVER_MOVE` 做節流（80ms），減少 WebView 主執行緒負擔。
   - 游標位於畫面頂部且頁面無法繼續上捲時，按上鍵可叫出上方工具列，並透過 `requestFocusFromTouch()` 解決 Touch Mode 下 D-pad 焦點切換問題。
2. **圖標化自動隱藏上方工具列 (`ToolbarOverlayView`)**
   - 8 個緊湊型圖標 `ImageButton`（返回、前進、重新整理、書籤、QR 手機傳網址、游標模式切換、Desktop/TV User-Agent 切換、全螢幕快捷鍵）搭配網址資訊列，5 秒無操作自動隱藏。
3. **手機掃碼傳網址 (`LocalHttpServer` / `QrCodeGenerator` / `QrInputDialog`)**
   - 在電視區域網路（LAN）內啟動輕量級 `ServerSocket` HTTP 伺服器，並以 ZXing 產生 QR Code，讓手機瀏覽器直接將網址或遙控指令傳送至電視。
4. **本地書籤管理 (`BookmarksManager` / `BookmarksDialog`)**
   - 以 `SharedPreferences` 儲存與管理常用網站書籤（預設為中立網站如 Google / Wikipedia）。
5. **本地加密密碼記憶與自動帶入 (`CredentialStore` / `PasswordAutofillScript`)**
   - **加密儲存**：使用 `AndroidKeyStore` AES-256-GCM 加密每個網站 `host` 的帳號密碼後存於本地 `SharedPreferences`（明文密碼絕不記錄於 log）。
   - **提交偵測與詢問**：透過 `PasswordBridge`（`@JavascriptInterface`）攔截表單提交、`Enter` 或登入按鈕點擊，並於 `MainActivity` 以 `webView.url` 推導權威 `host` 後彈出 D-pad 友善對話框詢問是否記住。
   - **SPA 相容自動帶入**：頁面載入完成後注入 `PasswordAutofillScript`，使用 `HTMLInputElement.prototype` 原生 value setter 觸發 `input`/`change` 事件以相容 React/Vue 表單，並透過短生命週期 `MutationObserver`（填寫完成或 15 秒後自動斷開）支援動態登入彈窗。
6. **廣告與 P2P 節流過濾 (`AdBlockGuard`)**
   - 在 `BrowserWebViewClient.shouldInterceptRequest` 與 `shouldOverrideUrlLoading` 攔截常見廣告/彈窗跳轉，並封鎖 `swarmcloud.net`、`cdnbye.com`、`p2pengine.net` 等會在 JS 記憶體中快取分段影片的 WebRTC P2P 引擎；同時在頁面注入 `RTCPeerConnection` stub 與 `hls.js` 緩衝上限設定。
7. **原生 Media3/ExoPlayer 硬體 `SurfaceView` 全螢幕播放 (`NativeVideoPlayerView`)**
   - 針對 Android TV 低記憶體與 WebView 逐幀合成（`ImageReader` / `RenderThread`）高耗能問題，優先擷取 `.m3u8` / `.mp4` 串流網址與請求標頭（`User-Agent`、`Referer`、`Origin`、`Cookie`）交由原生 `ExoPlayer` + `SurfaceView` 硬體直出播放。
   - 若未擷取到串流網址或原生播放失敗，自動退回 WebView `CustomView` 全螢幕模式。

---

## 3. 系統架構與模組分層

### 3.1 目錄與套件結構

```text
app/src/main/
├── AndroidManifest.xml                  # INTERNET, ACCESS_NETWORK_STATE, ACCESS_WIFI_STATE, WAKE_LOCK;
│                                        # allowBackup="false", largeHeap="true", windowSoftInputMode="stateAlwaysHidden|adjustPan"
├── java/com/tvbrowser/
│   ├── MainActivity.kt                  # 主容器與生命週期協調：WebView、NativeVideoPlayerView、Toolbar、Cursor、IME 抑制與 LMK 復原
│   ├── auth/
│   │   ├── CredentialStore.kt           # AndroidKeyStore AES-256-GCM 憑證儲存與可測試儲存介面
│   │   └── PasswordAutofillScript.kt    # PasswordBridge (@JavascriptInterface) 與表單擷取/自動帶入 JS 生成器
│   ├── browser/
│   │   ├── BrowserWebView.kt            # WebView 設定 (LAYER_TYPE_NONE, LOAD_DEFAULT, UA 切換, suppressIme)
│   │   ├── BrowserWebViewClient.kt      # AdBlockGuard, StreamSniffer, CapturedStream, onRenderProcessGone
│   │   └── VideoWebChromeClient.kt      # WebView CustomView 全螢幕、VideoRemoteControl JS 腳本與 OSD 控制
│   ├── cursor/
│   │   ├── CursorOverlayView.kt         # 虛擬鼠標繪製層
│   │   └── DpadCursorController.kt      # D-pad 游標物理移動、加速、邊緣捲動與點擊合成
│   ├── player/
│   │   └── NativeVideoPlayerView.kt     # Media3 ExoPlayer + SurfaceView + OkHttpDataSource + 靜態緩衝徽章 + OSD 整合
│   ├── remote/
│   │   ├── LocalHttpServer.kt           # 本機區域網路 HTTP 伺服器 (手機傳網址)
│   │   ├── QrCodeGenerator.kt           # ZXing QR Code Bitmap 生成
│   │   └── QrInputDialog.kt             # QR Code 掃碼輸入對話框
│   └── ui/
│       ├── BookmarksDialog.kt           # 書籤列表與新增對話框
│       ├── BookmarksManager.kt          # 書籤 SharedPreferences 管理
│       ├── FullscreenPlayerOverlayView.kt # 全螢幕播放 OSD（播放/暫停、快進退、倍速、進度條、4 秒自動隱藏）
│       ├── ToolbarOverlayView.kt        # 圖標化上方工具列與 5 秒自動隱藏
│       └── UrlInputDialog.kt            # 遙控器網址輸入對話框
└── res/
    ├── raw/modern_root_cas.pem          # 內建現代公開 Root CA（SSL.com TLS RSA Root CA 2022、GlobalSign ECC Root CA - R4、ISRG Root X1）
    └── xml/network_security_config.xml  # 信任系統 CA + @raw/modern_root_cas，供瀏覽器與 OkHttp 使用
```

### 3.2 關鍵資料流與容錯機制

1. **網頁瀏覽 → 串流擷取 → 原生全螢幕播放**
   - `BrowserWebViewClient.shouldInterceptRequest` 透過 `StreamSniffer.isPlayableStreamUrl` 過濾分段檔（`.ts` / `.m4s` / `.key`）與靜態資源，擷取 `.m3u8` / `.mp4` 網址及 `User-Agent`、`Referer`、`Origin`、`Cookie` 為 `CapturedStream`。
   - 使用者點擊工具列全螢幕按鈕或網頁觸發全螢幕時，`MainActivity` 先檢查 `latestStream`（若為空則執行 `VideoRemoteControl.buildFindStreamUrlFallbackScript()` 搜尋 `<video>.currentSrc` 與 `performance.getEntriesByType('resource')`）。
   - 進入 `launchNativePlayer()` 時：
     - 清除 `webView` 焦點、設定 `webView.suppressIme = true` 並隱藏軟鍵盤與 `webView`（`View.GONE`），防止網頁 `<input>` 在全螢幕或 OSD 自動隱藏時彈出輸入法。
     - 暫停 `webView.onPause()` / `pauseTimers()`，並將 renderer 優先權降至 `RENDERER_PRIORITY_WAIVED` 釋放記憶體給 `ExoPlayer`。
     - `NativeVideoPlayerView` 以 `DefaultTrackSelector`（上限 `1920x1080` / `5 Mbps`）、`DefaultLoadControl`（12s–30s 緩衝、上限 24 MB）與 `OkHttpDataSource`（含 `ConnectionPool` 與重試）在硬體 `SurfaceView` 上播放；緩衝提示改用延遲 800ms 的靜態 `TextView` 徽章，避免 `ProgressBar` 動畫佔用 `RenderThread`。

2. **低記憶體（LMK）與 Renderer Crash 隔離復原**
   - 在 1.38 GB RAM 電視上，`RENDERER_PRIORITY_WAIVED` 的 WebView `sandboxed_process0` 可能在全螢幕期間被系統 LMK 回收而觸發 `onRenderProcessGone`。
   - `MainActivity.recoverFromRendererCrash()` 會檢查 `nativePlayerView?.isPlayingActive()`：
     - 若原生播放器正在播放：**不中斷 `ExoPlayer` 與全螢幕畫面**，僅安全移除並銷毀已死的 `WebView`（標記 `isWebViewDetached = true` 與 `pendingRendererRecovery = true`），待使用者退出全螢幕進入 `exitNativePlayer()` 時再透過 `recreateWebView()` 重建 `WebView` 並載入最後網址。
     - 若在一般瀏覽模式：直接重建 `WebView` 並於 10 秒內連續閃退時改載入安全首頁，避免無限閃退迴圈。

3. **網路安全與 Android 11 Root CA 補強**
   - Android 11 電視系統內建 CA 庫較舊（缺少 2022 年後新簽發的 Root CA 如 `SSL.com TLS RSA Root CA 2022`）。
   - `app/src/main/res/xml/network_security_config.xml` 在 `<base-config>` 中同時指定 `<certificates src="system" />` 與 `<certificates src="@raw/modern_root_cas" />`，讓 `WebView` 與 `OkHttpClient` 皆能在維持嚴格憑證驗證（無 `trustAll` 或 `handler.proceed()` 繞過）下正常連線。

---

## 4. 建置、單元測試與 Play Store 發佈簽章

### 4.1 單元測試 (`app/src/test/java/com/tvbrowser/`)
涵蓋核心純 Kotlin / JVM 邏輯（共 11 個測試檔案）：
- `auth/`：`CredentialStoreTest.kt`、`PasswordAutofillScriptTest.kt`
- `browser/`：`AdBlockGuardTest.kt`、`StreamSnifferTest.kt`、`UrlNormalizerTest.kt`、`VideoRemoteControlTest.kt`
- `cursor/`：`CursorPhysicsTest.kt`
- `remote/`：`LocalHttpServerTest.kt`、`QrCodeGeneratorTest.kt`
- `ui/`：`BookmarksManagerTest.kt`、`FullscreenPlayerOverlayTest.kt`

### 4.2 常用 Gradle 指令
```powershell
# 執行所有 Debug/Release 單元測試並建置簽章版 AAB 與 APK（啟用 R8 混淆與資源縮減）
.\gradlew.bat test bundleRelease assembleRelease --no-daemon
```
輸出產物：
- Android App Bundle：`app/build/outputs/bundle/release/app-release.aab`
- Release APK：`app/build/outputs/apk/release/app-release.apk`

### 4.3 發佈簽章設定與機密隔離
- `app/build.gradle.kts` 在 `keystorePropertiesFile.exists()` 時讀取專案根目錄的 `keystore.properties` 設定 `signingConfigs.release`。
- **機密檔案隔離**：`release.jks`、`*.keystore`、`keystore.properties` 已明確列於 `.gitignore`，**不會被 Git 追蹤或提交**；`AndroidManifest.xml` 已設定 `android:allowBackup="false"` 以保護本機 `AndroidKeyStore` 加密憑證。
