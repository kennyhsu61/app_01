# Redis Key 設計（快取與風控）

Redis 不需要先建立資料表，以下 key 由後端自動建立並自動過期。
所有 key 都會加上 `config.yaml` 的 `redis.key_prefix`（預設 `gm:`）。
建議 Redis 6.0 以上，並設定 `requirepass` 或 ACL。

| Key | 型別 | 值 | TTL | 用途 |
|---|---|---|---|---|
| `sess:{session_id}` | String | user_id | 30 天（隨 refresh 延長） | 有效 Session。每個 API 都會檢查，登出即刪除 → Access Token 立即失效 |
| `pow:{challenge_id}` | String | JSON `{n,d,p,a}` nonce/難度/用途/帳號 | 120 秒 | 登入/註冊前的工作量證明挑戰，一次性使用 |
| `bioch:{challenge_id}` | String | JSON `{n,p,c,u,d}` | 120 秒 | 指紋登入/建立指紋時的簽章挑戰，一次性使用 |
| `rl:ch:ip:{ip}` | String(計數) | 次數 | 1 分 | 取得 PoW 挑戰頻率限制 |
| `rl:login:ip:{ip}` | String(計數) | 次數 | 1 分 | 密碼登入頻率限制 |
| `rl:reg:ip:{ip}` | String(計數) | 次數 | 1 小時 | 註冊頻率限制 |
| `rl:refresh:ip:{ip}` | String(計數) | 次數 | 1 分 | 換發 Token 頻率限制 |
| `rl:bioch:ip:{ip}` / `rl:biologin:ip:{ip}` | String(計數) | 次數 | 1 分 | 指紋登入頻率限制 |
| `rl:credch:user:{user_id}` | String(計數) | 次數 | 1 分 | 建立指紋挑戰頻率限制 |
| `fail:acct:{account}` | String(計數) | 失敗次數 | 60 分 | 帳號密碼錯誤次數（≥3 提高 PoW 難度，≥10 鎖定） |
| `fail:ip:{ip}` | String(計數) | 失敗次數 | 60 分 | IP 失敗次數（≥20 提高 PoW 難度） |
| `lock:acct:{account}` | String | 1 | 15 分 | 帳號暫時鎖定（只鎖密碼登入，指紋登入不受影響） |
| `fail:cred:{credential_id}` | String(計數) | 失敗次數 | 15 分 | 指紋簽章失敗次數 |
| `lock:cred:{credential_id}` | String | 1 | 15 分 | 指紋憑證暫時鎖定 |

## 建議的 redis.conf

```
requirepass  <強密碼>
maxmemory-policy volatile-ttl   # 只淘汰有 TTL 的 key
appendonly yes                  # Session 持久化，避免重啟後全部使用者被登出
bind 127.0.0.1 <內網IP>          # 不要對外網開放
```
