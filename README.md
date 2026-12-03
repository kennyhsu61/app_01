# 遊戲會員 APP（指紋登入）＋ Go 後端

```
APP_01/
├─ dist/                         ← 打包好的 APK
│   ├─ GameMember-1.0.0-debug.apk     測試用（允許 http，連 API_BASE_URL_DEBUG）
│   └─ GameMember-1.0.0-release.apk   正式用（只允許 https，連 API_BASE_URL_RELEASE）
├─ backend/                      ← Go API 伺服器
│   ├─ config.example.yaml       ★ 設定範本：複製為 config.yaml 後填入 MySQL / Redis / JWT / 遊戲平台金鑰
│   │                               （config.yaml 含機密，不納入版本控制）
│   ├─ sql/schema.sql            ★ MySQL 資料表
│   ├─ docs/redis-keys.md        ★ Redis key 設計
│   ├─ cmd/server/main.go
│   └─ internal/{config,storage,security,server}
├─ android/                      ← Kotlin 原生 APP（Jetpack Compose）
│   ├─ gradle.properties         ★ API 位址
│   ├─ keystore/release.jks      release 簽章金鑰（請妥善備份，遺失將無法更新 APP）
│   └─ keystore.properties       簽章密碼（勿提交到 Git）
└─ _toolchain/                   建置用 JDK17 / Android SDK / Gradle（可刪除）
```

## 一、啟動後端

1. 在 MySQL 執行 `backend/sql/schema.sql`（會建立 `game_member` 資料庫、5 張表與「當沖戰士」遊戲資料）
2. 修改 `backend/config.yaml`：`mysql.*`、`redis.*`，以及 **`security.jwt_secret`（必改，未改無法啟動）**
3. 執行：
   ```bash
   cd backend
   go run ./cmd/server -config config.yaml
   # 或使用已編譯好的 bin/game-api.exe（Windows）/ bin/game-api-linux（Linux）
   ```
4. 檢查：`curl http://localhost:8080/healthz` → `{"code":0,"message":"ok","data":{"status":"ok"}}`

## 二、APP 連線設定

編輯 `android/gradle.properties`：

```
API_BASE_URL_DEBUG=http://192.168.1.100:8080/    # 實機測試填電腦的區網 IP；模擬器用 10.0.2.2
API_BASE_URL_RELEASE=https://api.你的網域.com/
```

重新打包：
```powershell
$env:JAVA_HOME="<APP_01>\_toolchain\jdk\jdk-17.0.21+9"
$env:ANDROID_HOME="<APP_01>\_toolchain\sdk"
cd android
.\gradlew.bat assembleDebug assembleRelease
# 輸出：android/app/build/outputs/apk/{debug,release}/
```
（若已安裝 Android Studio，直接開啟 `android/` 資料夾也可建置）

## 三、API 一覽（JSON，統一格式 `{"code":0,"message":"ok","data":{}}`）

| 方法 | 路徑 | 需登入 | 說明 |
|---|---|---|---|
| POST | `/api/v1/auth/pow-challenge` | | 取得防機器人 PoW 挑戰 `{purpose:"login"/"register", account}` |
| POST | `/api/v1/auth/register` | | 註冊 `{account,password,device_id,pow_id,pow_solution}` |
| POST | `/api/v1/auth/login` | | 帳密登入（同上欄位） |
| POST | `/api/v1/auth/biometric/challenge` | | 指紋登入挑戰 `{credential_id,device_id}` |
| POST | `/api/v1/auth/biometric/login` | | 指紋登入 `{credential_id,challenge_id,signature,device_id}` |
| POST | `/api/v1/auth/refresh` | | 換發 Token `{refresh_token,device_id}` |
| POST | `/api/v1/auth/logout` | ✔ | 登出（Session 立即失效） |
| GET | `/api/v1/me` | ✔ | 會員資料 |
| GET | `/api/v1/biometric/credentials` | ✔ | 指紋清單 `{max:3, items:[...]}` |
| POST | `/api/v1/biometric/credentials/challenge` | ✔ | 建立指紋挑戰 `{device_id}` |
| POST | `/api/v1/biometric/credentials` | ✔ | 建立指紋 `{name,public_key,challenge_id,signature,device_id}` |
| DELETE | `/api/v1/biometric/credentials/{id}` | ✔ | 刪除指紋 |
| GET | `/api/v1/games` | ✔ | 遊戲清單 |

主要錯誤碼：40101 帳密錯誤、40102 Token 過期、40301 帳號鎖定、40010 PoW 失敗、40020 指紋已達上限、40401 指紋憑證失效、42900 請求過於頻繁。

## 四、新增遊戲

不需改版 APP，直接新增資料：
```sql
INSERT INTO games (code, name, url, icon_url, sort_order) VALUES ('newgame', '新遊戲', 'https://...', 'https://.../icon.png', 2);
```

## 五、登入安全機制

| 威脅 | 防護 |
|---|---|
| 密碼外洩 | Argon2id（64MB 記憶體困難雜湊）＋ 隨機 salt；密碼規則 8~64 碼英數混合 |
| 機器人暴力破解 / 撞庫 | ① 每次登入/註冊前須解 **PoW 工作量證明**（綁帳號、一次性、2 分鐘過期）② IP 頻率限制 ③ 帳號失敗 3 次 → PoW 難度 ×16 ④ 失敗 10 次 → 鎖 15 分鐘 |
| 帳號探測 | 錯誤訊息統一為「帳號或密碼錯誤」；帳號不存在時仍計算假雜湊，回應時間一致 |
| 指紋冒用 | 私鑰存在手機安全硬體（TEE/StrongBox），每次簽章都要通過強度指紋驗證；手機新增指紋時金鑰自動失效；伺服器只存公鑰；挑戰一次性並綁定裝置 |
| Token 被竊 | Access Token 15 分鐘；Refresh Token 每次使用即輪換，舊 Token 重複使用 → 判定外洩並撤銷 Session；Token 綁 device_id；APP 端以 AES-256-GCM 加密儲存，禁止雲端備份 |
| 登出後 Token 仍可用 | 每個請求都檢查 Redis Session，登出立即失效 |
| 中間人攻擊 | Release 版強制 HTTPS（請在正式環境加上 TLS 憑證） |
| 資源耗盡 | 限制同時 Argon2 計算數、請求大小 16KB、Header/讀寫逾時 |

### 正式上線前建議再加強
1. **Google Play Integrity API**：驗證請求來自未被竄改的正版 APP 與真實手機（最能阻擋模擬器/腳本），可加在 `pow-challenge` 前。
2. **API 改為 HTTPS**，並可在 APP 加上憑證綁定（Certificate Pinning）。
3. Release 開啟 `isMinifyEnabled = true` 混淆程式碼（已附 `proguard-rules.pro`）。
4. 後端前面放 Nginx / WAF，並把 `trust_proxy_headers` 設為 true。
5. 遊戲網址目前是 http，建議改成 https。
