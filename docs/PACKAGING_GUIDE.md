# PGE 遊戲打包指南（Packaging Guide）

只需在您的 Pygame 專案根目錄準備好三個 `.txt` 設定檔（其中後兩個為選填），打包成 `.zip` 傳到 Android 手機上，用 **PGE 模擬器** 匯入即可遊玩！

---

## 1. 專案目錄結構範例

```text
my_pygame_game/
├── main.txt               ← 必填：指定主程式的相對路徑
├── packages.txt           ← 選填：指定遊戲需要的額外 Python 套件
├── editable.txt           ← 選填：指定開放給玩家在手機上修改的檔案（不放則不開放修改）
├── src/
│   └── game.py
├── config/
│   ├── settings.json
│   └── welcome.txt
└── assets/
    ├── player.png
    └── bgm.ogg
```

> **提示**：不論您壓縮時是「直接壓縮裡面的檔案」（`main.txt` 在 ZIP 最外層），或是「對整個資料夾右鍵壓縮」（`my_pygame_game/main.txt`），PGE 模擬器匯入時都會自動偵測並正確展開！

---

## 2. 三個 `.txt` 設定檔詳細規範

三個設定檔皆採用 **UTF-8 編碼**，支援空白行與 `#` 開頭的註解行。

### ① `main.txt`（必填）— 指定主程式位置

填寫主程式 `.py` 相對於專案根目錄的路徑（使用 `/` 分隔）：

```text
# 遊戲主程式入口
src/game.py
```

- 僅會讀取第一個非空白、非註解的行。
- 必須為相對路徑且以 `.py` 結尾，不可使用絕對路徑或 `../`。
- 執行時，模擬器會自動將工作目錄（`os.getcwd()`）切換至專案根目錄，並將專案根目錄與主程式所在資料夾加入 `sys.path`。

---

### ② `packages.txt`（選填）— 指定需要的套件

每行填寫一個 Python 套件名稱（可選擇附上版本條件）：

```text
# 內建於 APK 的常用套件（會自動偵測並略過重複下載）
pygame
numpy
pillow

# 額外的純 Python 套件（手機端匯入後會自動從 PyPI 下載安裝至該遊戲獨立環境）
pyyaml>=6.0
colorama==0.4.6
```

#### 套件支援規則
| 套件類型 | 處理方式 | 範例 |
| :--- | :--- | :--- |
| **APK 預先內建（含 C 擴充）** | 直接使用，不需聯網安裝 | `pygame`、`numpy`、`pillow`、`certifi`、`pyjnius` |
| **純 Python 第三方套件** | 手機端自動查詢 PyPI 下載 `*-py3-none-any.whl`，驗證 SHA-256 並自動遞迴安裝相依套件至該遊戲專屬 `site-packages/` | `requests`、`pyyaml`、`colorama`、`toml`、`attrs` 等 |
| **其他未內建的 C/C++ 擴充套件** | Android 裝置上無法現場編譯原生 C 擴充，需加入 `runtime/build_runtime.sh` 的 `PGE_REQUIREMENTS` 重新編譯 APK | 例如 `scipy`、`pymunk`、`opencv` |

---

### ③ `editable.txt`（選填）— 玩家可修改的檔案

列出希望開放給玩家在手機 App 內建編輯器中修改的檔案（相對於專案根目錄，每行一個）：

```text
# 允許玩家自訂難度設定與歡迎文字
config/settings.json
config/welcome.txt
```

- **如果您不希望玩家修改任何檔案**：直接**不要建立 `editable.txt`**（或留空），App 中該遊戲的「修改檔案」按鈕將會自動隱藏，並從底層禁止任何寫入操作。
- **一鍵還原原始檔**：匯入 ZIP 時，PGE 會自動將 `editable.txt` 清單中的檔案備份至獨立目錄；玩家改壞設定時可隨時點選「還原原始檔」。

---

## 3. 使用 PC 打包工具快速驗證與壓縮

專案內建 `tools/pge_pack.py`，可以一鍵產生範本、驗證設定與打包 `.zip`：

```bash
# 1. 在既有 Pygame 專案中產生 main.txt / packages.txt / editable.txt 範本
python tools/pge_pack.py init path/to/your_game --entry src/main.py
# 若不開放玩家修改檔案，加上 --no-editable：
python tools/pge_pack.py init path/to/your_game --entry main.py --no-editable

# 2. 驗證資料夾或已打包的 .zip 是否符合所有規範
python tools/pge_pack.py validate path/to/your_game
python tools/pge_pack.py validate your_game.zip

# 3. 驗證並打包成乾淨的 .zip（自動排除 __pycache__、.git、.venv）
python tools/pge_pack.py pack path/to/your_game -o your_game.zip
```

## 4. 在 PC 上先模擬測試 `.zip`

傳到手機前，可以先用 `tools/pge_desktop_runner.py` 在電腦上以與手機完全相同的啟動流程測試：

```bash
python tools/pge_desktop_runner.py examples/star_dodger.zip
# 若 packages.txt 有額外純 Python 套件，可加上 --install-packages 測試自動下載安裝：
python tools/pge_desktop_runner.py your_game.zip --install-packages
```

## 5. 讓 Pygame 遊戲在手機上更好玩的建議

1. **畫面自適應**：使用 `pygame.display.Info()` 取得螢幕解析度，或使用固定邏輯解析度繪製到 `Surface` 後再 `pygame.transform.scale` 至螢幕。
2. **返回鍵處理**：PGE 會設定 `SDL_ANDROID_TRAP_BACK_BUTTON=1`，遊戲可監聽 `pygame.K_ESCAPE` 或 `pygame.K_AC_BACK` 作為返回／暫停鍵。
3. **操作方式**：
   - 遊戲內使用標準 `pygame.KEYDOWN` / `pygame.key.get_pressed()` 即可直接與 PGE 內建的**多點觸控虛擬手把**連動（支援方向鍵、WASD 與自訂按鍵）。
   - 遊戲內使用滑鼠事件（`MOUSEBUTTONDOWN` / `MOUSEMOTION`）即可直接支援觸控點擊與拖曳。
