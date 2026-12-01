# PGE — Android Pygame 模擬器（Hybrid Kotlin + p4a SDL2）

一款專為 Android 設計的 Pygame 遊戲載入與模擬器：以 **原生 Kotlin Material 3 介面** 管理遊戲庫、ZIP 匯入、PyPI 套件安裝與白名單檔案編輯，並透過 **python-for-android (p4a) SDL2 + CPython + Pygame 核心** 在獨立 `:game` 行程中執行遊戲，搭配可自訂的 **多點觸控虛擬手把覆蓋層**。

---

## 核心功能

1. **一鍵匯入 `.zip` Pygame 遊戲**
   - 透過 Android 系統檔案選擇器（SAF）匯入 `.zip`。
   - 內建 Zip-Slip 路徑穿越防護，並自動相容平鋪與單層資料夾包裹的壓縮檔。
   - 依據根目錄 `main.txt`、`packages.txt`、`editable.txt` 自動建立遊戲設定。
2. **雙軌第三方套件支援**
   - **預先編譯常用 C 擴充套件**：透過 `python-for-android` 預先將 `pygame`、`numpy`、`pillow`、`openssl`、`certifi` 編譯進 APK。
   - **執行期純 Python 套件自動安裝**：內建 Kotlin `PyPiPackageInstaller`，直接查詢 PyPI JSON API、解析遞迴相依套件、下載 `*-py3-none-any.whl` 並校驗 SHA-256 後安裝至每個遊戲獨立的 `site-packages/` 目錄（互不污染）。
3. **白名單玩家可修改檔案編輯器（`editable.txt`）**
   - 僅開放作者於 `editable.txt` 明確列出的檔案；若未提供 `editable.txt`，自動隱藏編輯功能並鎖定寫入。
   - 匯入時自動備份原始檔，支援玩家一鍵還原預設內容。
4. **多點觸控虛擬手把 + 原生觸控轉滑鼠**
   - 覆蓋於 SDL2 畫面之上，透過 `SDLActivity.onNativeKeyDown/Up` 注入真實按鍵事件，既有 PC 版 Pygame 遊戲無需改碼即可遊玩。
   - 支援同時按住方向鍵與動作鍵；點擊按鈕以外的區域會穿透給 SDL2 處理觸控／滑鼠事件。
   - 內建浮動工具列：切換顯示／隱藏、調整透明度、切換「方向鍵 + Z/X」「WASD」與「自訂按鍵對應」。
5. **獨立 `:game` 行程隔離 + 崩潰日誌查看**
   - 每次啟動遊戲都在獨立的 `:game` 行程執行全新 CPython + SDL2 實例，結束遊戲時乾淨釋放原生資源，不影響主介面。
   - 自動擷取 `stdout`、`stderr` 與 Python Traceback，可於主畫面直接檢視上次執行日誌。

---

## 專案結構

```text
PGE/
├── android/                             # Android Studio / Gradle Kotlin 原生專案
│   ├── app/                             # 主應用程式模組
│   │   └── src/main/java/com/pge/emulator/
│   │       ├── core/
│   │       │   ├── GameManifest.kt      # 資料模型（GameManifest / GameRecord）
│   │       │   ├── ManifestParser.kt    # 解析與安全驗證 main.txt / packages.txt / editable.txt
│   │       │   ├── GamePackageManager.kt# ZIP 安全解壓、備份原始檔、產生 pge_launch.json
│   │       │   └── PyPiPackageInstaller.kt # Android 原生 PyPI 純 Python Wheel 下載安裝器
│   │       ├── ui/
│   │       │   ├── MainActivity.kt      # Material 3 遊戲庫、匯入、套件安裝、日誌檢視
│   │       │   ├── GameAdapter.kt       # 遊戲卡片列表
│   │       │   └── FileEditorActivity.kt# editable.txt 白名單檔案編輯器與還原功能
│   │       └── player/
│   │           ├── GamePlayerActivity.kt   # 繼承 PythonActivity（:game 獨立行程）
│   │           ├── VirtualGamepadOverlay.kt# 多點觸控虛擬手把覆蓋層（JNI 注入 SDL2 按鍵）
│   │           └── GamepadConfig.kt        # 虛擬手把預設配置與自訂按鍵儲存
│   └── p4a-runtime/                     # p4a SDL2/CPython/Pygame 原生核心模組（內附開發 Stub）
├── runtime/
│   ├── pge_bootstrap/
│   │   ├── main.py                      # p4a 入口：讀取 pge_launch.json 並啟動目標遊戲
│   │   ├── pge_compat.py                # SDL2/Android 環境變數與 sys.path 設定
│   │   ├── pge_manifest.py              # Python 端清單解析與驗證（與 Kotlin 1:1 對齊）
│   │   └── pge_wheel_resolver.py        # Python 端純 Python Wheel 解析安裝器
│   └── build_runtime.sh                 # 呼叫 python-for-android 編譯並同步至 android/p4a-runtime/
├── tools/
│   ├── pge_pack.py                      # PC 端初始化 / 驗證 / 打包 .zip CLI 工具
│   └── pge_desktop_runner.py            # PC 端模擬測試 .zip 啟動器
├── examples/
│   ├── star_dodger/                     # 完整 Pygame 範例遊戲（含 3 個 .txt 設定檔）
│   └── star_dodger.zip                  # 已打包完成的範例 ZIP，可直接傳到手機測試
├── tests/
│   └── test_pge.py                      # 自動化單元測試（清單、ZIP、Wheel、啟動流程）
├── docs/
│   └── PACKAGING_GUIDE.md               # 詳細遊戲打包教學文件
└── .github/workflows/build-apk.yml      # GitHub Actions 雲端自動編譯完整 APK 工作流程
```

---

## 如何打包 Pygame 遊戲（快速摘要）

完整說明請參閱 [docs/PACKAGING_GUIDE.md](docs/PACKAGING_GUIDE.md)：

1. 在專案根目錄建立 `main.txt`，寫入主程式相對路徑（例如 `src/game.py`）。
2. 建立 `packages.txt`，每行填寫一個需要的套件（例如 `pygame`、`pyyaml`）。
3. （選填）建立 `editable.txt`，每行填寫允許玩家修改的檔案相對路徑（不想開放修改可省略）。
4. 執行 `python tools/pge_pack.py pack 你的遊戲資料夾 -o game.zip`（或手動壓縮成 `.zip`），傳到手機用 PGE 匯入即可！

---

## 如何建置 Android APK

### 方法一：GitHub Actions 雲端自動建置（最推薦，免裝 Linux/NDK）
1. 將本專案推送至您的 GitHub Repository。
2. 進入 **Actions → Build PGE Android APK → Run workflow**。
3. 建置完成後，直接在頁面底部下載 **PGE-Android-Debug-APK** 安裝至手機即可。

### 方法二：WSL2 (Ubuntu) / Linux 本機建置
```bash
# 1. 安裝 python-for-android 並編譯 SDL2 + CPython + Pygame + NumPy + Pillow 核心
pip install "cython<3.1" python-for-android
export ANDROIDSDK=/path/to/android-sdk
export ANDROIDNDK=/path/to/android-sdk/ndk/25.1.8937393
bash runtime/build_runtime.sh

# 2. 使用 Gradle / Android Studio 打包最終 APK
cd android
gradle assembleDebug
# 產出位置：android/app/build/outputs/apk/debug/app-debug.apk
```

### 方法三：僅於 Android Studio 預覽 UI（Stub 模式）
專案預設 `android/gradle.properties` 中 `pge.useRuntimeStubs=true`，即使在 Windows 上尚未執行 `build_runtime.sh`，也能直接用 Android Studio 開啟 `android/` 編譯並測試 Material 3 介面、ZIP 匯入、PyPI 套件下載、檔案編輯器與虛擬手把覆蓋層！執行 `runtime/build_runtime.sh` 後會自動切換為 `false` 並接入真正的 SDL2/Pygame 核心。
