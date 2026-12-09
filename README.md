# 智慧 IT 服務工單系統

企業內部 IT 支援平台。員工開單描述問題，系統自動分類、分派；工程師處理工單直到結案；主管透過儀表板檢視 SLA 達成率。

## 架構

| 服務 | 說明 | 連接埠 |
|---|---|---|
| ticket-service | 工單生命週期、狀態機、SLA 計時 | 8081 |
| kb-service | 知識庫文章管理 | 8082 |
| notification-service | 消費工單狀態轉移事件，寫入通知歷程（見「異步通知」） | 8083 |
| ai-assist-service | AI 工單分類、對話式轉派（沒有資料庫） | 8084 |
| dashboard-service | 主管儀表板：SLA 達成率、工程師負載（消費工單事件建立讀取模型） | 8085 |
| MySQL 8.0 | 關聯式資料庫（ticket_db、kb_db、keycloak_db、notification_db、dashboard_db） | 3306 |
| RabbitMQ 4.4 | 訊息佇列（含管理介面） | 5672（AMQP）、15672（管理介面） |
| Chroma 1.5 | 向量資料庫（知識庫向量索引） | 8000 |
| Keycloak 26.8 | 身分提供者（登入、發放 Token、角色管理） | 8080 |

## 快速啟動

1. 建立本機環境變數檔（`.env` 已列入 `.gitignore`，不會進入版本控制）：

   ```bash
   cp .env.example .env
   ```

2. 編輯 `.env`，填入以下必填變數（只放本機使用的密碼，不要 commit）：

   | 變數 | 用途 |
   |---|---|
   | `MYSQL_ROOT_PASSWORD` | MySQL root 密碼 |
   | `DB_APP_PASSWORD` | MySQL 業務服務帳號 `app` 的密碼 |
   | `KEYCLOAK_DB_PASSWORD` | MySQL 的 Keycloak 專屬帳號 `keycloak` 的密碼 |
   | `NOTIFICATION_DB_PASSWORD` | MySQL 的 notification-service 專屬帳號 `notification` 的密碼（只授權 `notification_db`） |
   | `DASHBOARD_DB_PASSWORD` | MySQL 的 dashboard-service 專屬帳號 `dashboard` 的密碼（只授權 `dashboard_db`） |
   | `RABBITMQ_PASSWORD` | RabbitMQ 使用者 `app` 的密碼（ticket-service、notification-service 連線也使用此值） |
   | `KEYCLOAK_ADMIN_PASSWORD` | Keycloak 初始管理員 `admin` 的密碼 |
   | `KEYCLOAK_TEST_EMPLOYEE_PASSWORD` | 測試帳號 `test-employee`（`EMPLOYEE`）的密碼 |
   | `KEYCLOAK_TEST_ENGINEER_PASSWORD` | 測試帳號 `test-engineer`（`ENGINEER`）的密碼 |
   | `KEYCLOAK_TEST_ADMIN_PASSWORD` | 測試帳號 `test-admin`（`ADMIN`）的密碼 |
   | `GITHUB_CLIENT_ID` | GitHub OAuth App 的 Client ID（見「第三方登入」） |
   | `GITHUB_CLIENT_SECRET` | GitHub OAuth App 的 Client Secret |
   | `GOOGLE_CLIENT_ID` | Google OAuth 用戶端的 Client ID |
   | `GOOGLE_CLIENT_SECRET` | Google OAuth 用戶端的用戶端密鑰 |
   | `TICKET_SERVICE_CLIENT_SECRET` | Keycloak client `ticket-service` 的 secret，ticket-service 呼叫 AI 分類用（見「服務帳號與 AI 分類」）。自行產生一段夠長的隨機英數字 |

   - 任何一個變數缺少或為空，`docker compose up` 會直接報錯並停止。
   - 只想執行系統、不使用第三方登入時，上面四個 `GITHUB_*`、`GOOGLE_*` 變數填任意非空的假值即可啟動（第三方登入按鈕仍會顯示，但無法登入成功）。注意 realm 匯入時就會代入這些假值，之後只在 `.env` 改成真值不會生效，處理方式見「第三方登入」的「建立 OAuth 用戶端」與「已匯入過 realm 的環境：重新匯入」。
   - 密碼請只用英數字；含單引號或反斜線會破壞資料庫初始化 SQL。
   - 這些密碼只在第一次初始化時套用（MySQL 帳號、RabbitMQ 使用者、Keycloak 管理員與測試帳號）；之後修改 `.env` 不會改到既有密碼。

   以下變數選填，只有 AI 功能使用，沒填也能啟動：

   | 變數 | 用途 |
   |---|---|
   | `OPENAI_API_KEY` | ai-assist-service 與 kb-service（文章向量的 embedding）呼叫 OpenAI 的金鑰。不要寫進其他檔案或 commit |
   | `OPENAI_CHAT_MODEL` | chat 模型名稱，預設 `gpt-4o-mini`（只有 ai-assist-service 使用） |

   - 未設定或設為空字串時，ai-assist-service 以不具意義的佔位金鑰啟動，健康檢查正常；AI 功能在呼叫時才失敗：分類與對話式操作回 503 `AI_UNAVAILABLE`，建單照常成功並採用請求的值。
   - kb-service 同樣以佔位金鑰啟動。未設定時文章異動的索引失敗（記 ERROR，文章 API 照常成功），`POST /api/kb/search` 回 503 `KB_SEARCH_UNAVAILABLE`。
   - 這種情況下服務仍會向 OpenAI 發出請求（含工單內容或使用者訊息），由對方以金鑰無效拒絕。
   - 修改後執行 `docker compose up -d` 才會生效。

3. 啟動所有服務：

   ```bash
   docker compose up --build
   ```

首次啟動需要下載與建置映像檔，約需 5–10 分鐘（視網路速度）；Keycloak 第一次啟動會在 MySQL 建立資料表，約需 3–5 分鐘才會顯示 `healthy`（期間為 `health: starting`，屬正常現象）。可用 `docker compose ps` 確認所有容器都顯示 `healthy`。啟動完成後：

- ticket-service 健康檢查：http://localhost:8081/actuator/health
- kb-service 健康檢查：http://localhost:8082/actuator/health
- notification-service 健康檢查：http://localhost:8083/actuator/health
- ai-assist-service 健康檢查：http://localhost:8084/actuator/health
- dashboard-service 健康檢查：http://localhost:8085/actuator/health
- RabbitMQ 管理介面：http://localhost:15672（帳號 `app`，密碼見 `.env` 的 `RABBITMQ_PASSWORD`）
- Keycloak 管理主控台：http://localhost:8080/admin（帳號 `admin`，密碼見 `.env` 的 `KEYCLOAK_ADMIN_PASSWORD`）
- Chroma 心跳檢查：http://localhost:8000/api/v2/heartbeat

### 加入 Keycloak 之前就啟動過的環境

`mysql-data` Volume 已存在時，MySQL 不會重跑 `init-db/` 腳本，`keycloak_db` 與 `keycloak` 帳號不會自動建立。請先在 `.env` 補上新變數，再依序執行：

```bash
docker compose up -d mysql
# 等 mysql 顯示 healthy（docker compose ps）後，手動執行一次初始化腳本
docker compose exec mysql bash /docker-entrypoint-initdb.d/01-create-databases.sh
docker compose up -d
```

腳本使用 `IF NOT EXISTS`，重複執行不會影響既有的資料庫與帳號。在 Windows 的 Git Bash 執行時，容器內路徑會被自動改寫成 Windows 路徑而失敗，請在該行前加上 `MSYS_NO_PATHCONV=1`，或改用 PowerShell 執行。

### 加入 notification-service 之前就啟動過的環境

`mysql-data` Volume 已存在時不會重跑 `init-db/`，`notification_db` 與 `notification` 帳號不會自動建立。先在 `.env` 補上 `NOTIFICATION_DB_PASSWORD`，再依上一節的步驟手動執行一次 `01-create-databases.sh`，然後 `docker compose up -d --build`。

### 加入 dashboard-service 之前就啟動過的環境

`mysql-data` Volume 已存在時不會重跑 `init-db/`，`dashboard_db` 與 `dashboard` 帳號不會自動建立。先在 `.env` 補上 `DASHBOARD_DB_PASSWORD`（否則 `docker compose` 會報錯停止），再依「加入 Keycloak 之前就啟動過的環境」的步驟手動執行一次 `01-create-databases.sh`，然後 `docker compose up -d --build`。

## 異步通知

工單狀態轉移成功後，ticket-service 發布一則事件到 RabbitMQ，notification-service 消費後寫入通知歷程（`notification_db` 的 `notification_histories`）。通知不阻塞轉移的主交易（architecture.md 4）。

- **發布時機**：轉移的資料庫交易**提交成功之後**才發布；回滾（例如併發衝突、資料不一致）不發布。發布失敗（例如 RabbitMQ 連不上）只在 ticket-service 記一筆 `ERROR`，轉移照常成功、不回滾，該筆通知不會補送。連不上 RabbitMQ 時最多多等 3 秒（`spring.rabbitmq.connection-timeout`）。
- **事件內容**（JSON，不含 Token 或其他敏感資料）：`eventId`（UUID）、`ticketId`、`fromStatus`、`toStatus`、`changedBy`、`changedAt`（Asia/Taipei 當地時間）、`requestId`。訊息同時帶 `X-Request-Id` header。
- **佇列拓樸**（宣告式，主佇列與死信佇列皆 durable）：

  | 名稱 | 類型 | 說明 |
  |---|---|---|
  | `ticket.events` | topic exchange | ticket-service 發布；routing key `ticket.status.changed`（exchange 由兩個服務都宣告，內容相同） |
  | `notification.ticket-status-changed` | queue | notification-service 的主佇列，由 notification-service 宣告；設有 `x-dead-letter-exchange` |
  | `ticket.events.dlx` | direct exchange | 死信 exchange，routing key `notification.ticket-status-changed.dead` |
  | `notification.ticket-status-changed.dlq` | queue | 死信佇列：保存消費失敗的訊息 |

- **消費失敗的處理**：
  1. 處理失敗（例如資料庫暫時無法使用）時，消費者在本地重試 3 次，間隔遞增（1s、2s、4s），共最多處理 4 次。
  2. 仍失敗就不放回原佇列，改送死信佇列。原訊息內容不變，另加 header：`x-failure-reason`（失敗原因，本系統自訂文字）、`x-failure-type`（例外類別名稱）、`x-failed-at`（Asia/Taipei 時間）。不放例外原文與堆疊，避免夾帶敏感資料。若送往死信 exchange 失敗，改以 reject（不放回）交由 broker 轉入死信佇列（仍不遺失，只缺失敗原因 header）。
  3. 訊息無法解析（不是合法 JSON、缺少必要欄位）是毒訊息，不重試，第一次失敗就進死信佇列。
  4. 死信佇列的訊息**不會自動重放**；用 RabbitMQ 管理介面查看，處理原因後由人工決定是否重新發布。
  - 重試次數與間隔可由環境變數 / 設定調整：`notification.retry.max-retries`（預設 3）、`initial-interval`（預設 `1s`）、`multiplier`（預設 `2.0`）、`max-interval`（預設 `10s`）。
- **冪等**：以 `eventId` 判斷，同一個事件重複投遞只寫入一筆通知歷程（資料表對 `event_id` 有唯一鍵）。
- **request id**：消費時把事件內的 `requestId`（沒有則取訊息 header，再沒有就產生新的）放入 log 的 MDC，該則訊息處理期間每行 log 都帶同一個 id，可用 `find-log.ps1` 查詢（見「日誌」）。
- **已知限制**：ticket-service 不宣告 notification-service 的佇列（只宣告 exchange 與自己消費用的佇列）；notification-service 第一次啟動並宣告佇列之前發布的事件，因為沒有佇列可綁定而被 RabbitMQ 丟棄。未啟用 publisher confirm，無法偵測 broker 收到後遺失的情況。

## 身分驗證

ticket-service、kb-service 與 ai-assist-service 以 OAuth2 Resource Server 驗證 Keycloak 發出的 JWT（簽章、issuer、有效期限），不使用 session，也不自行發 Token。只接受 access token（Token 內容的 `typ` 須為 `Bearer`），ID Token 會回 401。

- 除 `/actuator/health` 外，所有請求都要帶 `Authorization: Bearer <access token>`；沒帶或無效回 401（`{"code":"UNAUTHORIZED","message":...}`）。
- ticket-service 以 Token 的 `preferred_username` 作為操作者，缺少此值的 Token 視為無效。
- ticket-service 的狀態轉移 API 依角色與工單關係檢查權限（見下方「角色權限」）。kb-service 的知識庫文章 API（`/api/articles`）依角色檢查權限：查詢三種業務角色皆可，新增與修改限 `ENGINEER`、`ADMIN`，刪除限 `ADMIN`。
- ai-assist-service 的 `POST /api/assistant/chat` 須帶一個業務角色，沒有或兩個以上都回 403；`/internal/**` 只接受 `SERVICE` 角色。
- 服務啟動與健康檢查不需要 Keycloak。驗證金鑰在第一次收到 Token 時才向 Keycloak 取得；取不到時帶 Token 的請求回 500，並寫一筆 `ERROR` 紀錄。
- 含分號、編碼換行等可疑字元的網址會被 Spring Security 以 400 拒絕。

### 角色權限

目前套用在 `PUT /api/tickets/{id}/transition`（完整對照表見 `docs/architecture.md` 4.1）。角色取自 access token 的 `realm_access.roles`。

每個帳號只給一個業務角色（`EMPLOYEE`、`ENGINEER`、`ADMIN`）：

- Token 同時帶兩個以上業務角色時視為帳號設定錯誤，業務 API 一律回 403 `FORBIDDEN`，且在查詢任何資料之前就拒絕。Keycloak 內建角色（`offline_access`、`uma_authorization`、`default-roles-*` 等）不計入。
- 沒有任何業務角色時不因此拒絕，與角色無關的權限（開單人結案）仍適用。

工單的身分判定：

- **開單人**：Token 的 `sub` 等於工單的 `requester_id`，與角色無關。
- **負責工程師**：具 `ENGINEER` 角色，且 Token 的 `engineer_id`（正整數）等於工單的 `assignee_id`。

| 轉移 | 誰能執行 |
|---|---|
| `ASSIGNED`、`PENDING`、`RESOLVED` 之間（含重開） | 只有負責工程師 |
| `RESOLVED` → `CLOSED` | 只有開單人（不限角色） |
| `OPEN` → `ASSIGNED` | 系統動作，任何使用者經 API 呼叫都回 403 |

依下列順序檢查，回應第一個不符合的結果（請求內容格式錯誤的 400 在這之前）：

1. Token 帶兩個以上業務角色：403 `FORBIDDEN`。
2. 找不到工單：404 `TICKET_NOT_FOUND`。
3. 呼叫者不是開單人，也不是負責工程師：403 `FORBIDDEN`（訊息不透露工單狀態、開單人或負責人）。
4. 轉移不合法：409 `INVALID_STATUS_TRANSITION`。
5. 轉移合法但身分不符上表：403 `FORBIDDEN`。
6. 其他檢查，例如超過重開期限回 409 `REOPEN_WINDOW_EXPIRED`。

### realm 設定

`docker compose up` 時，Keycloak 以 `--import-realm` 匯入 [`keycloak/smart-ticket-realm.json`](keycloak/smart-ticket-realm.json)，內容如下。不開放以帳號密碼自行註冊；GitHub、Google 首次登入會自動建立帳號（見「第三方登入」）。

| 項目 | 說明 |
|---|---|
| 角色 | 業務角色 `EMPLOYEE`、`ENGINEER`、`ADMIN`，每個帳號只給一個；另有只指派給服務帳號的 `SERVICE`（不是業務角色） |
| `ticket-service` | confidential client，只啟用 service account（client credentials），不允許瀏覽器登入與帳號密碼換 Token；secret 由 `.env` 的 `TICKET_SERVICE_CLIENT_SECRET` 代入 |
| 測試帳號 | `test-employee`、`test-engineer`、`test-admin`，密碼由 `.env` 的 `KEYCLOAK_TEST_*_PASSWORD` 代入 |
| 測試帳號的使用者 ID | 固定值（即 Token 的 `sub`）：`test-employee` 為 `11111111-1111-4111-8111-111111111111`、`test-engineer` 為 `22222222-2222-4222-8222-222222222222`、`test-admin` 為 `33333333-3333-4333-8333-333333333333`。ticket-service 的 5 筆測試工單以 `test-employee` 為開單人 |
| `smart-ticket-web` | 主要 client（public），只允許 Authorization Code + PKCE（S256）；redirect URI 為 `http://localhost:3000/callback` 與 `http://127.0.0.1:3000/callback`（目前尚無前端） |
| `smart-ticket-dev-cli` | **僅限本機開發**的 public client，只允許以帳號密碼直接換 Token（direct access grants），不可用於對外環境 |
| `engineer_id` | 使用者屬性，只有管理員能查看與修改，放在 access token 的 `engineer_id` claim（數值）；`test-engineer` 為 `1` |
| `admin-cli` | Keycloak 內建 client，本 realm 已關閉帳號密碼直接換 Token（`master` realm 的管理員登入不受影響） |
| 第三方登入 | Identity Provider `github`、`google`，首次登入自動建立帳號並授予 `EMPLOYEE` |

Keycloak 的 8080 埠只綁定 `127.0.0.1`，只有本機能連（開發模式走 HTTP）；其他機器無法連到登入頁與管理主控台。兩服務經容器網路連線，不受影響。

- realm 已存在時**整份略過匯入**：之後修改設定檔，或 `.env` 的測試帳號密碼、第三方登入金鑰，都不會生效，須在管理主控台修改，或依下方步驟重新匯入。
- 新增工程師時，在管理主控台指派 `ENGINEER` 角色並填入 `engineer_id`（正整數）。Keycloak 只檢查格式，**不檢查是否重複**，須由管理員確保不重複。
- Token 的 issuer 固定為 `http://localhost:8080/realms/smart-ticket`（`docker-compose.yml` 的 `KC_HOSTNAME`）。服務端可用環境變數覆寫：`KEYCLOAK_ISSUER_URI`（須與 Token 的 `iss` 完全相同）、`KEYCLOAK_JWK_SET_URI`（服務取得驗證金鑰的網址；compose 內走容器網路 `http://keycloak:8080/...`）。本機直接執行服務時，預設值即指向 `localhost:8080`。

### 服務帳號與 AI 分類

建單時，ticket-service 在資料庫交易之外呼叫 ai-assist-service 的 `POST /internal/triage` 做 AI 分類，使用 client `ticket-service` 以 Client Credentials 取得的 Token（角色 `SERVICE`），並帶同一個 `X-Request-Id`。

- 成功時工單的 `category`、`priority`、`suggestedTeam` 採用 AI 結果；失敗時採用建單請求的 `priority`、`category`，建單照常成功。
- 失敗時 ticket-service 記一行 log，只有失敗類型：取不到 Token 或回 401／403 屬設定錯誤，記 `ERROR`；其他記 `WARN`。
- 最壞情況下建單多等約 13 秒（取 Token 3 秒加分類 10 秒）。
- compose 環境中 ticket-service 呼叫 `http://ai-assist-service:8080`。沒有設定 `OPENAI_API_KEY`、ai-assist-service 停止或模型呼叫失敗時，建單採用請求的值並記 `WARN`（client 尚未設定好時則是 `ERROR`）。
- ai-assist-service 呼叫模型不重試；HTTP 連線逾時 5 秒、讀取逾時 20 秒，整體逾時分類 8 秒、對話 20 秒。

| 環境變數 | 必填 | 預設值 | 說明 |
|---|---|---|---|
| `TICKET_SERVICE_CLIENT_SECRET` | 是（compose 缺值時無法啟動） | 無 | client `ticket-service` 的 secret；Keycloak 匯入 realm 與 ticket-service 使用同一個值 |
| `KEYCLOAK_TOKEN_URI` | 否 | `http://localhost:8080/realms/smart-ticket/protocol/openid-connect/token` | ticket-service 取 Token 的位址；compose 已固定傳入容器網路位址，不需寫進 `.env` |
| `AI_ASSIST_URL` | 否 | `http://localhost:8084` | ai-assist-service 位址；compose 已固定傳入 `http://ai-assist-service:8080`，不需寫進 `.env` |

#### 既有 realm 手動新增 `ticket-service`

realm 已匯入過的環境不會自動套用新的 client 與角色。先在 `.env` 補上 `TICKET_SERVICE_CLIENT_SECRET`，執行 `docker compose up -d --build`，再於管理主控台 http://localhost:8080/admin 操作（先確認左上方的 realm 是 `smart-ticket`）：

1. 「Realm roles」→「Create role」，名稱 `SERVICE`。
2. 「Clients」→「Create client」：Client type 選 OpenID Connect，Client ID 填 `ticket-service`。下一步開啟「Client authentication」，「Authentication flow」只勾「Service accounts roles」，取消「Standard flow」與「Direct access grants」，其餘保持未勾選後儲存。Client scopes 沿用預設（須保有 `basic`、`profile`、`roles`）。
3. 進入該 client 的「Service accounts roles」→「Assign role」，指派 realm 角色 `SERVICE`。不要把 `SERVICE` 指派給其他帳號、群組或預設角色。
   - 「Assign role」視窗可能預設只列 client 角色，需切換成 realm roles 才看得到 `SERVICE`（此點未在 UI 實測）。
   - 剛指派角色時，ticket-service 已快取的舊 Token 最多約 5 分鐘後才換新；想立即生效可重啟 ticket-service。
4. secret 須與 `.env` 的 `TICKET_SERVICE_CLIENT_SECRET` 相同。管理主控台的「Credentials」分頁只能由 Keycloak 產生 secret：按「Regenerate」後把新值填回 `.env`，再執行 `docker compose up -d` 讓 ticket-service 讀到。不要把 secret 貼到其他檔案、log 或 commit。

也可以依下一節刪除 realm 後重新匯入，匯入時會直接套用 `.env` 的值（注意會刪除手動建立的內容）。

### 已匯入過 realm 的環境：重新匯入

加入固定使用者 ID 之前匯入的 realm，測試帳號的 ID 是 Keycloak 隨機產生的，與測試工單的 `requester_id` 對不上（例如 `test-employee` 無法結案自己的測試工單）。`docker-compose.yml` 將 `./keycloak` 唯讀掛載到容器的匯入目錄，並以 `start-dev --import-realm` 啟動：每次啟動都會讀取設定檔，但只在 `smart-ticket` realm 不存在時匯入。因此要先刪除 realm。realm 資料存在 MySQL 的 `keycloak_db`，不需要刪除任何 Volume，也**不要**使用 `docker compose down -v`。

> **注意：** 刪除 realm 會一併刪除其中**所有手動建立或修改的內容**，包括自行新增的帳號、第三方登入自動建立的帳號、角色指派、`engineer_id`、修改過的密碼、client 與手動調整過的第三方登入等設定，且無法復原。需要保留的內容請先自行記下，匯入後重新設定。先前建立、`requester_id` 指向舊帳號 ID 的工單，也不會自動改成新 ID。

1. 確認 `.env` 內三個 `KEYCLOAK_TEST_*_PASSWORD`、四個第三方登入變數（`GITHUB_*`、`GOOGLE_*`）與 `TICKET_SERVICE_CLIENT_SECRET` 已填好（重新匯入時套用目前的值）。
2. 開啟管理主控台 http://localhost:8080/admin ，以 `admin` 登入。
3. 在左上方的 realm 選單切換到 `smart-ticket`。**確認選到的不是 `master`。**
4. 進入「Realm settings」，由右上角的「Action」選單選「Delete」並確認。
5. 重建 Keycloak 容器以觸發匯入（同時讀入目前的 `.env`；只重建容器，不影響 Volume）：

   ```bash
   docker compose up -d --force-recreate keycloak
   ```

6. 等 `docker compose ps` 顯示 keycloak 為 `healthy` 後，重新取得 Token（舊 Token 不要再使用）。

ticket-service 也需更新到含 `requester_id` 欄位的版本（`docker compose up -d --build`）。啟動時會自動新增欄位，並替測試工單（id 1–5）中尚無開單人的列補上 `test-employee` 的 ID。其他在加欄位前就存在的工單，`requester_id` 會是空字串，沒有任何帳號被視為開單人。

### 第三方登入（GitHub、Google）

第三方登入由 Keycloak 的 Identity Provider 處理，兩個業務服務不直接串接 GitHub、Google。

#### 驗證狀態

- **實際登入**：以一次性 Keycloak 容器（內建資料庫、`.env` 中的真實金鑰）用 Google 與 GitHub 登入成功，帳號自動建立並連結，業務角色只有 `EMPLOYEE`。當時的 mapper 類型是用管理 API 改成正確值的，不是由修正後的 realm 設定檔匯入；兩個平台是在不同次的容器各自驗證角色。
- **匯入檢查**：之後以修正後的 realm 設定檔做全新匯入（假金鑰），確認兩個 Identity Provider 啟用、佔位字串有代換、sync mode 為 `IMPORT`（Identity Provider）加 `INHERIT`（mapper）、兩個 mapper 類型存在、`default-roles-smart-ticket` 的內容不含業務角色。這次沒有實際登入。
- **現有開發環境**：以修正後的設定檔重新匯入後，GitHub 實際登入成功；再以相同 Email 的 Google 帳號登入，經帳號連結（見「同一 Email 的帳號」）成功。結果是同一個帳號同時連結 GitHub 與 Google，沒有多建帳號，業務角色只有 `EMPLOYEE`。
- **尚未實測**：移除 `EMPLOYEE` 後再次登入是否維持、連結到 `ENGINEER`／`ADMIN` 帳號時的角色、以第三方登入取得的 Token 呼叫 API。

#### 建立 OAuth 用戶端

兩個平台都需自行建立 OAuth 用戶端，回呼網址須與下表完全相同：

| 平台 | 建立位置 | 要填的回呼網址 |
|---|---|---|
| GitHub | Settings → Developer settings → OAuth Apps，填在「Authorization callback URL」 | `http://localhost:8080/realms/smart-ticket/broker/github/endpoint` |
| Google | Google Cloud Console 建立「網頁應用程式」類型的 OAuth 用戶端，填在「已授權的重新導向 URI」 | `http://localhost:8080/realms/smart-ticket/broker/google/endpoint` |

- GitHub OAuth App 另需填「Homepage URL」，本機使用可填 `http://localhost:8080`。
- Google 的 OAuth 同意畫面在「測試中」狀態時，只有加入「測試使用者」清單的帳號能登入，請先把要用來登入的 Google 帳號加進去。
- 將取得的值填入 `.env` 的 `GITHUB_CLIENT_ID`、`GITHUB_CLIENT_SECRET`、`GOOGLE_CLIENT_ID`、`GOOGLE_CLIENT_SECRET`。不要寫進其他檔案或 commit。
- 這些值只在匯入 realm 時代入。**匯入後再改 `.env` 的金鑰不會生效**，須在管理主控台的「Identity providers」修改，或依上方「已匯入過 realm 的環境：重新匯入」處理。

#### 登入測試

1. 開啟帳號主控台 http://localhost:8080/realms/smart-ticket/account/ 。已用其他帳號（含管理員）登入同一個瀏覽器時，請改用無痕視窗。
2. 在登入頁按「GitHub」或「Google」，完成該平台的授權。首次登入時 Keycloak 若要求補齊個人資料，依畫面填寫。
3. 以 `admin` 登入管理主控台，切換到 `smart-ticket` realm，在「Users」確認帳號已自動建立，且「Role mapping」中的業務角色只有 `EMPLOYEE`。

第三方登入建立的帳號沒有設定 Keycloak 密碼，不能用下方「本機開發時取得 Token」的帳號密碼方式取得 Token。以第三方登入取得的 Token 呼叫本系統 API 尚未實測。

#### 角色與升級

- GitHub、Google 首次登入建立帳號時只授予業務角色 `EMPLOYEE`。
- 能開啟本機登入頁的人，用**任何 GitHub 帳號**都能自助建立帳號並取得 `EMPLOYEE`，沒有名單限制。Google 在同意畫面為「測試中」狀態時，只限「測試使用者」清單中的帳號。
- 兩個 Identity Provider 的 sync mode 為 `IMPORT`（角色 mapper 沿用此設定），角色只在首次建立帳號時授予。依 Keycloak 26.8.2 原始碼，之後登入不會把已移除的 `EMPLOYEE` 加回去；此行為尚未實機驗證，升級後請讓該帳號再登入一次並確認角色。**不要**把 sync mode 改成 `Force`，否則每次登入都會重新授予 `EMPLOYEE`。
- 對第三方登入建立或連結的帳號指派 `ENGINEER`、`ADMIN` 前，先在管理主控台查看該帳號的「Identity provider links」，核對連結的是本人的第三方帳號。**不能只看姓名或 Email** 判斷是不是本人。
- `ENGINEER`、`ADMIN` 須在管理主控台手動指派（「Users」→ 選擇帳號 →「Role mapping」），**指派時必須同時移除 `EMPLOYEE`**。同時帶兩個以上業務角色時，業務 API 一律回 403。
- 指派 `ENGINEER` 時另需填入使用者屬性 `engineer_id`（不可重複的正整數，見上方「realm 設定」）。
- 角色或屬性修改後，需重新取得 Token 才會反映。

#### 同一 Email 的帳號

第三方帳號的 Email 與既有帳號（含另一個平台建立的帳號）相同時，沿用 Keycloak 預設的 `first broker login` 流程。本機環境未設定 SMTP。實測過的情況（先用 GitHub 建立帳號，再用相同 Email 的 Google 登入）：

1. 出現「Account already exists」，確認既有帳號是本人的，選「Add to existing account」。
2. 出現「Authenticate to link your account with Google」。第三方登入建立的帳號沒有 Keycloak 密碼，不用填帳號密碼欄，按下方的「GitHub」按鈕驗證身分。
3. 完成後兩個第三方帳號連到同一個帳號。

其他組合（例如既有帳號是用密碼登入的帳號）尚未實測。

只要發生帳號連結，連結後請在該帳號的「Role mapping」檢查業務角色是否仍只有一個。

#### 既有 realm 的處理

加入第三方登入之前就匯入過 `smart-ticket` realm 的環境，不會自動套用這些設定。先在 `.env` 補上四個變數（否則 `docker compose` 會報錯停止），再擇一處理：

- **重新匯入**：依上方「已匯入過 realm 的環境：重新匯入」操作。注意刪除 realm 會刪掉所有手動建立或修改的內容，含第三方登入自動建立的帳號。
- **在管理主控台手動設定**（保留既有內容）：切換到 `smart-ticket` realm，在「Identity providers」分別新增 GitHub 與 Google，alias 維持 `github`、`google`（回呼網址依 alias 產生），填入 Client ID 與 Secret。兩者都要設定：「Trust Email」關閉、「Store Tokens」關閉、「First login flow」使用 `first broker login`、「Sync mode」設為「Import」；Google 的「Scopes」填 `openid email profile`。再到各自的「Mappers」新增類型為「Hardcoded Role」的 mapper，角色選 `EMPLOYEE`，sync mode 沿用「Inherit」。其他設定值可對照 realm 設定檔。

### 本機開發時取得 Token

以下使用僅限本機開發的 `smart-ticket-dev-cli`。在 PowerShell 執行（會跳出視窗輸入密碼，密碼不會留在指令歷史）：

```powershell
$cred = Get-Credential -UserName test-engineer -Message "輸入測試帳號密碼"
$token = (Invoke-RestMethod -Method Post `
  -Uri http://localhost:8080/realms/smart-ticket/protocol/openid-connect/token `
  -Body @{ grant_type = 'password'; client_id = 'smart-ticket-dev-cli'
           username = $cred.UserName; password = $cred.GetNetworkCredential().Password }).access_token

# 呼叫 API：測試工單 1 為 ASSIGNED，負責工程師 ID 1 即 test-engineer
Invoke-RestMethod -Method Put -Uri "http://localhost:8081/api/tickets/1/transition" `
  -Headers @{ Authorization = "Bearer $token" } -ContentType 'application/json' `
  -Body '{"toStatus":"PENDING"}'
```

上面的範例只在工單 1 仍為 `ASSIGNED` 時成功；執行後工單進入 `PENDING`，可再以 `ASSIGNED` 轉回。各轉移需要的身分見「角色權限」。

Token 有效期限很短（Keycloak 預設 5 分鐘），過期後重新取得。不要把 Token 貼到文件、issue 或 log。

### 啟用身分驗證之前就啟動過的環境

先在 `.env` 補上三個 `KEYCLOAK_TEST_*_PASSWORD` 與四個第三方登入變數（`GITHUB_*`、`GOOGLE_*`），再執行 `docker compose up -d --build`。Keycloak 容器重建後，`smart-ticket` realm 尚不存在就會自動匯入。

## API 文件與測試覆蓋率

**Swagger UI：**

| 服務 | Swagger UI | OpenAPI 文件 |
|---|---|---|
| ticket-service | http://localhost:8081/swagger-ui.html | http://localhost:8081/v3/api-docs |
| kb-service | http://localhost:8082/swagger-ui.html | http://localhost:8082/v3/api-docs |
| ai-assist-service | http://localhost:8084/swagger-ui.html | http://localhost:8084/v3/api-docs |

- Swagger UI 與 `/v3/api-docs` 不需要 Token。業務 API 仍需要 Token：在 Swagger UI 右上角 Authorize 貼上 Keycloak 的 access token（`Bearer` scheme）後再呼叫。
- `/internal/**`（ai-assist-service 的 `/internal/triage`）只限服務帳號，一般使用者的 Token 會被拒絕。

**JaCoCo 覆蓋率：**

- `mvn -q test` 會在各模組產生報告，位置為 `<模組>/target/site/jacoco/index.html`。
- `mvn -q verify` 會檢查每個模組的行覆蓋率門檻（60%），未達標則建置失敗。只排除 `*Application` 啟動類別。

## 日誌

適用於 ticket-service、kb-service、notification-service、ai-assist-service 與 dashboard-service（notification-service 沒有業務 HTTP API，request id 來自消費的事件，見「異步通知」）。log 除了輸出到 console（`docker compose logs`），也寫成檔案並保存在 Docker Volume，容器重建後仍保留。

### 用 request id 查詢

每個回應的 `X-Request-Id` header 就是該次請求的 request id。在專案根目錄用 PowerShell 執行（Windows PowerShell 5.1 可用）：

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\find-log.ps1 <request id>
```

- 同時搜尋五個服務的一般層與重要層（含已輪替的舊檔），列出完整紀錄與堆疊，並標示服務、層級與檔名。重要紀錄兩層各有一份，會列出兩次。
- request id 須完全相同（區分大小寫；查 `abc` 不會列出 `abc-1`）。
- 服務容器停止時也能查詢。腳本會用服務的映像檔啟動唯讀、不連網路、用完即移除的臨時容器讀取 Volume，所以需要 Docker 正在執行，且映像檔仍存在（`docker compose build` 可重建）。
- 結束代碼：`0` 找到紀錄；`1` 全部讀取成功但查無紀錄；`2` 參數錯誤，或 Docker 未啟動、Volume／檔案讀取失敗等，此時結果不完整，不能當作查無紀錄。
- 容器內 log 的時間是 UTC（時間結尾為 `Z`），台灣時間要加 8 小時。

### 分層保存規則

| 層級 | 檔名 | 內容 | 保留天數 | 大小上限（每個服務） |
|---|---|---|---|---|
| 一般 | `general.log` | 所有 log | 30 天 | 500 MB |
| 重要 | `important.log` | 所有 `ERROR`（含 500 與資料不一致）、401、403 | 180 天 | 200 MB |

- 重要紀錄兩個檔案都寫。分層只看 log 層級與程式內的標記，不比對訊息文字。
- 每天輪替一次，單一檔案寫滿時也會輪替（單檔大小為上限的十分之一，最多 10 MB）。舊檔名稱如 `general.2026-12-01.0.log`。
- 超過保留天數，或總大小（含使用中的檔案）超過上限時，刪除最舊的檔案。服務啟動時、每次輪替時與之後每小時各清理一次。已刪除的紀錄查不到。
- 使用中的檔案如果超過保留天數都沒有新紀錄，服務啟動時或每小時檢查時會清空重開。
- 每個服務固定寫在 log 根目錄下以服務名為名的子目錄（`ticket-service/`、`kb-service/`、`notification-service/`、`ai-assist-service/`、`dashboard-service/`），共用根目錄也不會寫到或清掉彼此的檔案。

### 設定

| 環境變數 | 預設值 | 說明 |
|---|---|---|
| `LOG_GENERAL_MAX_SIZE` | `500MB` | 每個服務一般層的大小上限（`KB`、`MB`、`GB`，至少 `10KB`） |
| `LOG_IMPORTANT_MAX_SIZE` | `200MB` | 每個服務重要層的大小上限 |
| `LOG_DIR` | 系統暫存目錄下的 `smart-ticket-logs` | log 根目錄，檔案寫在 `<LOG_DIR>/<服務名稱>/`。未設定、空字串或全空白都使用預設值。Docker 內由 `docker-compose.yml` 固定為 `/var/log/smart-ticket` |

- `LOG_DIR` 請使用專門放本系統 log 的目錄：服務會刪除各服務子目錄內過期或超量的 `general*.log`、`important*.log`，不要在裡面放其他需要保留的檔案。
- 測試時服務的 log 固定寫到各模組的 `target/test-logs` 底下，不受 `LOG_DIR` 影響（由 `src/test/resources/config/application.properties` 指定）；清理規則的測試另用 JUnit 建立的獨立暫存目錄。測試不會寫入或清理上述預設目錄。
- Docker Compose：兩個大小設定同時套用到五個服務（上限仍各自計算），可寫在 `.env` 或啟動前設定在 shell，修改後執行 `docker compose up -d` 才會生效。
- 保留天數固定，沒有設定項。大小設定格式錯誤或小於 `10KB` 時，服務會啟動失敗。
- 五個 Volume 的名稱固定為 `smart-ticket-ticket-logs`、`smart-ticket-kb-logs`、`smart-ticket-notification-logs`、`smart-ticket-ai-assist-logs`、`smart-ticket-dashboard-logs`。

### 已知限制

- 保留與大小清理都以整個檔案為單位：紀錄可能比保留天數多留不到一天；超過大小上限時一次刪掉整個最舊的檔案。
- 檔案寫滿後，下一筆紀錄寫入時才輪替，清理在背景執行，因此總大小可能短暫超出上限（通常約一筆紀錄的大小）。
- 定時清理每小時一次，過期紀錄最多可能多留約一小時。服務停止期間不會清理，這時仍可能查到已過期的紀錄。
- log 目錄無法建立或沒有寫入權限時，服務照常啟動，只輸出到 console，並在啟動輸出顯示「無法寫入 log 檔」的警告。執行中寫入失敗（例如磁碟已滿）也不會讓服務停止。
- 同一個服務的多個實例不能共用同一個 log 根目錄。
- 查詢腳本只查 Docker Volume；本機直接執行服務的 log 請直接開啟 `<LOG_DIR>/<服務名稱>/` 下的檔案。加入本功能前的 log 沒有寫入檔案，查不到。
- HTTP header 無法解析時（例如 header 過大），框架在產生 request id 前寫出的那行 log 沒有 id。

## 停止與清除

```bash
# 停止服務（保留資料與 log）
docker compose down

# 停止服務並清除資料（log Volume 也會一併刪除）
docker compose down -v
```

## 專案結構

```
├── pom.xml                  # Maven 父 POM
├── docker-compose.yml       # 一鍵啟動
├── init-db/                 # MySQL 初始化腳本
├── keycloak/                # Keycloak realm 設定（啟動時自動匯入）
├── scripts/                 # 工具腳本（find-log.ps1：以 request id 查 log）
├── ticket-service/          # 工單服務
│   ├── Dockerfile
│   ├── pom.xml
│   └── src/
├── kb-service/              # 知識庫服務
│   ├── Dockerfile
│   ├── pom.xml
│   └── src/
├── notification-service/    # 異步通知服務（消費工單事件）
│   ├── Dockerfile
│   ├── pom.xml
│   └── src/
├── ai-assist-service/       # AI 輔助服務（工單分類、對話式轉派）
│   ├── Dockerfile
│   ├── pom.xml
│   └── src/
├── dashboard-service/       # 主管儀表板（SLA 達成率、工程師負載；消費工單事件）
│   ├── Dockerfile
│   ├── pom.xml
│   └── src/
└── docs/                    # 規格文件（architecture.md 等）
```

## 技術棧

- Java 17 + Spring Boot 3.3.5
- Spring Data JPA + MySQL 8.0
- Spring Boot Actuator（健康檢查）
- Spring Security OAuth2 Resource Server（驗證 Keycloak 的 JWT）
- Spring Security OAuth2 Client（ticket-service 以 Client Credentials 取得服務身分 Token）
- Spring AMQP（RabbitMQ 事件發布與消費、重試與死信佇列）
- Spring AI 1.0（OpenAI，ai-assist-service）
- Docker + Docker Compose（multi-stage build）
- Lombok

## 規則式自動分派設定（ticket-service）

設定於 `ticket-service/src/main/resources/config/application.yml` 的 `ticket.assignment`（範例為假的組別與 ID，實際名單由維護者填入；修改後須重啟 ticket-service 才生效，不使用資料表）：

- `default-team`：預設組別；工單 `category` 為 null 或不在對應表時使用，轉移歷程 `reason` 會註明使用預設組別。未設定時這類工單維持 `OPEN` 並記 `WARN`。
- `teams`：組別 → 工程師 `engineer_id` 清單。
- `category-teams`：`category` → 組別對應表。

建單的同一個交易內，在決定的組別中挑未結案（`ASSIGNED`、`PENDING`）工單數最少的工程師，平手挑 `engineer_id` 最小者，再以 `SYSTEM` 執行 Open → Assigned。組別內沒有工程師時工單維持 `OPEN`，只記一行 `WARN`。
