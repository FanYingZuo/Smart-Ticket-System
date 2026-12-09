# 架構決策文件 — 智慧 IT 服務工單系統

> 狀態：v1 定稿（里程碑一：架構與骨架）；2026-12-07 補齊里程碑二、三的實作規格：服務間驗證、AI 分類接入建單、RAG、儀表板、事件總表、品質與交付；2026-12-10 增補 v2 三節：實作心得與踩雷（第 11 節）、資料一致性策略（第 12 節）、已知弱點與改進方向（第 13 節）
> 最後更新：2026-12-10
> 定位：作為可交付的作品集專案，架構與邏輯需經得起別人檢視與提問

## 1. 系統情境

企業內部 IT 支援平台。員工開單描述問題，系統自動判斷分類、優先級與應派送的小組；工程師處理工單直到結案；主管透過儀表板檢視 SLA 達成率與工程師負載。AI 參與兩個環節：工單的結構化分類與解法建議（Spring AI），以及有限選項的決策判斷（Jev）：建單後標記例外情況（主管介入、資安事件）並打分，問答時判斷檢索結果是否足以回答。

## 2. 服務拆分

| 服務 | 職責 | 資料邊界 |
|---|---|---|
| ticket-service | 工單生命週期、狀態機、SLA 計時、停表歷程、臨時停班登記、規則式分派、工單查詢、7 天自動結案 | 工單主表、狀態轉移歷程表、停表歷程表、臨時停班表 |
| kb-service | 知識庫文章、向量索引（文章與已結案工單）、知識庫搜尋 API | KB 文章表、Chroma 向量庫（已結案工單只存檢索用的副本，見 5.1） |
| ai-assist-service | 工單自動分類（Structured Output，由建單流程呼叫）、RAG 問答、Function Calling、Jev 例外標記與工單打分、Jev 問答把關 | 無獨立資料表；呼叫 kb-service 搜尋 API 與 ticket-service 轉派 API；Jev 結果經 RabbitMQ 交由 ticket-service 寫入（見 5.2） |
| dashboard-service | CQRS 查詢端：SLA 達成率、工程師負載 | 自己的讀取模型 `dashboard_db.ticket_sla_views`，由事件同步（見 8.4、9.5） |
| notification-service | 異步通知 | 通知歷程表 `notification_db.notification_histories`（見 8.3） |
| Keycloak（身分提供者） | 使用者登入、發放 Access Token、角色管理、第三方登入（GitHub、Google）、服務帳號（Client Credentials，見 4.1） | 使用者帳號與 realm 設定由 Keycloak 管理，不與業務服務共用資料表；儲存位置見第 7 節 |

**拆分理由：** 每個服務對應一個獨立的業務能力與資料邊界，服務間不共用 schema、不直接讀對方資料庫。ai-assist-service 獨立於 ticket-service，因為外部 AI 呼叫（延遲、失敗、重試）是不同的關注點，不該耦合進工單的交易邏輯——工單的狀態轉移必須能在 AI 服務整個掛掉的情況下依然正常運作。

### 2.1 服務、連接埠與資料庫帳號（2026-12-07 整理）

| 服務 | 主機連接埠 | 資料庫 | 資料庫帳號 |
|---|---|---|---|
| ticket-service | 8081 | `ticket_db` | `app` |
| kb-service | 8082 | `kb_db` | `app` |
| notification-service | 8083 | `notification_db` | `notification` |
| ai-assist-service | 8084 | 無 | — |
| dashboard-service | 8085 | `dashboard_db` | `dashboard`（密碼 `DASHBOARD_DB_PASSWORD`） |
| MySQL 8.0 | 3306 | 上列各庫與 `keycloak_db` | 各庫的帳號見本表 |
| RabbitMQ | 5672（AMQP）、15672（管理介面） | — | `app` |
| Chroma | 8000 | 向量庫（`chroma-data` Volume） | — |
| Keycloak | 8080（只綁 127.0.0.1） | `keycloak_db` | `keycloak` |

- 各業務服務在容器內都聽 8080，由 docker-compose 對應到上表的主機連接埠。各服務都提供不需 Token 的 `/actuator/health`，也作為 docker-compose 的 healthcheck。
- 每個服務都有 multi-stage Dockerfile，並列在 docker-compose 中，`docker compose up` 一鍵啟動（第 10 節）。
- 新的資料庫與專屬帳號在 `init-db/01-create-databases.sh` 建立。`mysql-data` Volume 已存在時腳本不會重跑，須依 README 手動執行一次。
- ai-assist-service 本機直接執行時預設聽 8084（`AI_ASSIST_PORT`），容器內由 compose 設為 8080（9.4）。
- 已知弱點：ticket-service 與 kb-service 共用 `app` 帳號，這個帳號對兩個資料庫都有權限（既有設計）。第 2 節「不直接讀對方資料庫」目前只靠程式遵守。已列入第 13 節「已知弱點與改進方向」的 13.2。

## 3. 核心業務規則

### 3.1 優先級與 SLA 時限

| 優先級 | 回應時限 | 解決時限 | 典型情境 |
|---|---|---|---|
| P1 緊急 | 15 分鐘 | 4 小時 | 全公司無法登入 |
| P2 高 | 1 小時 | 1 個工作天 | 單一部門系統異常 |
| P3 一般 | 1 個工作天 | 5 個工作天 | 軟體安裝申請 |

**時限換算：**
- 1 個工作天 = 9 工作小時（540 工作分鐘），5 個工作天 = 2700 工作分鐘；工作時間定義見 3.3 的工作日曆。
- 解決時限一律按工作時間累加（P1 為 240 工作分鐘），P3 的回應時限（1 個工作天）也按工作時間累加；建單落在工作時段外時，從下一個工作時段開始起算。
- P1、P2 的回應時限（15 分鐘、1 小時）按日曆時間計算，假日與下班時間照算。

### 3.2 狀態機（5 個狀態）

| 狀態 | SLA 計時 | 誰能轉出 | 允許的下一步 |
|---|---|---|---|
| Open | 回應與解決計時都在跑 | 系統（自動指派） | Assigned |
| Assigned | 解決計時跑，回應計時停止 | 負責工程師 | Pending、Resolved |
| Pending | 停表，不算在 SLA 內 | 負責工程師 | Assigned、Resolved |
| Resolved | 停止計時，達成與否定案 | 轉 Assigned：負責工程師；轉 Closed：開單人，或系統自動（7 天） | Closed、Assigned（7 天內重開） |
| Closed | 不再變更 | 無 | 無（只能開新單） |

非法轉移（如 Closed → Assigned、Open → Resolved）必須擋下，丟出自訂 Business Exception 並回傳明確錯誤碼（見 9.3）；每次轉移寫入歷程表。

**重開期限（Resolved → Assigned）：** 從歷程表中最近一次轉為 Resolved 的時間起算 168 小時（日曆時間，含週末）。剛好 168 小時仍可重開，超過即拒絕。

**重開的 SLA：** 不重算。保留原 `resolution_due_at`，清空 `resolved_at` 與 `resolution_breached`，再次進入 Resolved 時重新判定；停在 Resolved 的時間照算在解決時限內。回應時限的欄位不受重開影響。因此上表 Resolved 的「達成與否定案」在重開前僅為暫時定案。

**7 天自動結案（2026-12-07 定案）：**
- **觸發**：ticket-service 內的排程，每 10 分鐘執行一次（`ticket.auto-close.interval`，可設定）。不新增 API。
- **對象**：`status = RESOLVED`，且最近一次轉為 Resolved 的時間距今超過 168 小時（嚴格大於）。剛好 168 小時仍可重開（同重開期限），因此不關閉。
- **執行**：
  - 依 Resolved 時間由舊到新，逐張以獨立交易沿用狀態機的轉移流程執行 Resolved → Closed。
  - `changed_by` 為 `SYSTEM`，`reason` 為「Resolved 超過 7 天自動結案」。
  - 照常發布 `ticket.status.changed` 與 `ticket.closed`（9.6）。
- **失敗與併發**：
  - 單張失敗（含併發衝突）只記 ERROR 並繼續下一張，下次排程再試。
  - 與使用者重開同時發生時，由樂觀鎖決定先後，不會兩者都成功。
- **測試**：時間由 `Clock` 注入，不需真的等待 7 天。

### 3.3 SLA 計時規則

- 兩個獨立計時器：回應時限（Open → Assigned）與解決時限（Open → Resolved），各自在建單時寫入 due time。
- 進出 Pending 時停表，累計 `pausedMinutes`；每次進出寫一筆歷程（進入時間、離開時間、原因）。停表分鐘以工作時間分鐘計算，只計入落在工作時段內的部分，與解決時限的基準一致。
- 是否 breached：以「實際耗時 − 停表時間」判定，兩者使用同一基準（見 8.1 SLA 欄位說明）。耗時剛好等於時限仍算達成，超過才算逾期。
- 解決時限以工作時間計算（週一至五 09:00–18:00），至少要跳過週末。

**工作日曆：**
- 時區固定為 Asia/Taipei；工單上的所有時間欄位以 Asia/Taipei 的當地時間儲存與判斷。
- 工作時段為週一至五 09:00–18:00，每日 9 小時連續計算，不扣午休。
- 日曆資料分兩個來源，以公司是否停班為準，全系統共用一份，不分縣市：
  - **年度行事曆（設定檔）**：在 ticket-service 的設定檔維護休假日（國定假日等事先公告的整天休假）與補班日（落在週末但照常上班，按 09:00–18:00 計算）兩份日期清單，每年依人事行政總處公告更新一次。修改後須重啟 ticket-service 才生效。
  - **臨時停班（資料庫）**：颱風假等臨時公告的停班，由管理者透過 API 登記到 `work_closures` 表（見 8.1、9.1），不須重啟，登記後立即生效。可登記全天或部分時段（例如 13:00 起停班），以起訖時間表示。
- 工作時間 = 週一至五 09:00–18:00 與補班日，扣除休假日，再扣除未取消的臨時停班時段。多筆臨時停班時段重疊時取聯集，不重複扣除。
- 臨時停班只影響以工作時間計算的時限與停表分鐘；P1、P2 的回應時限按日曆時間，不受影響。
- 日曆以 `java.time` 自行實作，不新增外部依賴。
- 臨時停班常在建單之後才公告，也可能在事後補登。為使補登的時段仍能生效，逾期與否在事件發生時（進入 Assigned、進入 Resolved）以當下的日曆重新計算，不直接比對建單時寫入的 due time；due time 僅作為預估到期時間顯示，日曆變更後不回頭更新。已定案的結果不因之後的登記或取消而回溯修正。

### 3.4 分派方式：系統自動指派

工單建立後，不經人工指派，由系統自動完成分派：

1. 建單時由 AI（Spring AI Structured Output）判斷工單的 `category`、`priority`、`suggestedTeam`。AI 失敗或逾時時，退回開單者填的 `priority` 與 `category`，建單不受影響（流程見 5.1「工單分類接入建單」）。
2. 系統依下方規則式分派決定組別，並在組別內依工程師目前未結案工單數挑人指派。
3. 建單交易提交後，Jev 非同步判斷例外情況（是否需要主管介入、是否疑似資安事件）並打分，結果只寫入標記與分數，不改變分派（見 5.2、5.3）。
4. 轉派須留歷程，且不得重算 SLA。

**Jev 不參與選組（2026-12-04 定案）：** 選組由 category 與規則式分派負責（`suggestedTeam` 只供顯示，2026-12-07 釐清，見 8.1），Jev 不重新判斷「該分給哪組」，也不自動改派，避免與 Spring AI 的分類重工（見 6.3）。需要改組時由負責工程師或 `ADMIN` 轉派（4.1）。由 Jev 在白名單內建議改派列為日後可擴充項目，目前不做。

**規則式分派細節（2026-12-02 定案；即目前的分派方式，不依賴 Jev）：**
- **設定檔維護**：在 ticket-service 設定檔維護各組別的工程師名單（`engineer_id` 清單）、category → 組別的對應表，以及一個預設組別；修改後須重啟生效。不新增資料表，也不呼叫 Keycloak。
- **組別決定**：依 `category` 查對應表；`category` 為 null 或不在對應表內時，使用預設組別，轉移歷程的 `reason` 註明使用預設組別。
- **執行時機**：建單的同一個交易內同步執行，只查本地資料，不呼叫外部服務。
- **挑人**：在決定的組別內，挑「未結案工單數」最少的工程師；未結案指 `ASSIGNED` 與 `PENDING`，不含 `RESOLVED`、`CLOSED`。數量相同時挑 `engineer_id` 最小者。
- **寫入**：寫入 `assigned_team`、`assignee_id`，執行 Open → Assigned（`changed_by` 為 `SYSTEM`），並寫入 `responded_at` 與回應逾期判定（見 8.1）。
- **組別內沒有工程師**：工單維持 Open，記錄一行 `WARN` log。
- **啟動時補分派（2026-12-02 定案）**：ticket-service 收到 `ApplicationReadyEvent` 時執行一次，掃描 `status = OPEN` 的工單，依 `created_at` 由舊到新逐張沿用同一套分派，每張獨立交易；單張失敗只記 `ERROR` 並繼續下一張，不擋住啟動；仍無工程師則維持 Open 並記 `WARN`。名單只在重啟時更新，因此等同「名單更新後觸發」，不新增 API 或權限。`responded_at` 寫實際指派時間，卡在 Open 的時間算在 SLA 內，不另外扣除。已知限制：須等重啟才補分派；補分派時若剛好有新單建立，可能讀到同一份計數而派給同一人（與一般併發建單相同，不加鎖）。

這個設計把工作拆成三層，彼此不重疊：分類交給 Spring AI（課程要求的 Structured Output），選組與挑人交給規則式分派（結果可預測、可測試），例外判斷與打分交給 Jev（是非題與打分題）。Jev 掛掉時只少了標記與分數，建單與分派照常運作。

## 4. 微服務模式與理由

| 模式 | 用在哪裡 | 為何選用 |
|---|---|---|
| CQRS 讀寫分離 | dashboard-service（讀取模型見 8.4，事件見 9.6） | SLA 統計查詢不應直接 join 工單表；寫入端（開單、轉派）與查詢端（統計）效能需求不同，查詢端可接受最終一致 |
| RabbitMQ 異步 | notification-service、dashboard-service 的事件同步；ai-assist-service 的 Jev 判斷（建單事件與結果回傳，見 5.2）；kb-service 收錄已結案工單（見 5.1）；總表見 9.6 | 通知、統計更新、索引與外部 AI 呼叫不應阻塞工單建立與狀態轉移的主交易 |
| 交易提交後發布事件 | ticket-service 發布的所有事件 | 事件不可描述未提交的資料。發布失敗只記 ERROR、不回滾業務交易；代價是可能漏事件，各消費端的補正方式見 9.6 |
| 服務間驗證：Client Credentials 與轉傳使用者 Token | ticket-service 呼叫 ai-assist-service 分類用 Client Credentials；ai-assist-service 呼叫 kb-service、ticket-service 時轉傳使用者 Token（見 4.1） | 系統發起的呼叫沒有使用者權限語意，用服務身分；代使用者執行的呼叫保留使用者身分，由資料擁有者判斷權限 |
| 部署 | Docker Compose | multi-stage Dockerfile，`docker compose up` 一鍵啟動完整環境 |

## 4.1 身分驗證與授權（Keycloak）

- **定位**：Keycloak 作為 OIDC 身分提供者（Identity Provider），負責使用者登入、發放 Access Token、管理角色。
- **驗證方式**：各業務服務（ticket-service、kb-service 等）以 OAuth2 Resource Server 方式驗證 Keycloak 發出的 JWT，不自行儲存使用者密碼，也不自行發 Token。
- **第三方登入**：經 Keycloak 的 Identity Provider 串接 GitHub 與 Google（兩者皆支援）。應用程式不直接實作第三方 OAuth 流程。
- **角色與權限**：三個角色 `EMPLOYEE`、`ENGINEER`、`ADMIN`（兼主管），見下方「角色與權限對照」。
- **服務間原則**：授權判斷以 Token 內的角色為準，業務服務不直接查詢 Keycloak 的資料庫。

**服務帳號與服務間呼叫（2026-12-07 定案）：**
- **原則**：系統發起、沒有使用者權限語意的呼叫，用 Client Credentials 取得服務身分的 Token。代使用者執行的呼叫，轉傳使用者的 access token，由資料擁有者依使用者判斷權限。RabbitMQ 訊息不帶 Token（5.2）。

  | 呼叫 | 身分 | 理由 |
  |---|---|---|
  | ticket-service → ai-assist-service `POST /internal/triage` | Client Credentials（client `ticket-service`） | 分類是建單流程中的系統動作；端點不開放使用者直接呼叫，避免濫用模型額度 |
  | ai-assist-service → kb-service `POST /api/kb/search` | 轉傳使用者 Token | kb-service 依使用者角色做 Metadata Filtering（5.1） |
  | ai-assist-service → ticket-service `PUT /api/tickets/{id}/assign` | 轉傳使用者 Token（2026-12-03 已實作） | 轉派權限依使用者判斷（見下方對照表） |

- **Keycloak 設定**：
  - 新增 confidential client `ticket-service`，只啟用 service account（client credentials grant），不允許瀏覽器登入，也不允許以帳號密碼換 Token。
  - secret 走環境變數 `TICKET_SERVICE_CLIENT_SECRET`，匯入 realm 時以佔位字串代入（做法同 GitHub secret），不得寫進檔案。
  - 新增 realm 角色 `SERVICE`，只指派給服務帳號。`SERVICE` 不是業務角色，不計入「兩個以上業務角色」的檢查。
  - 服務帳號的 Token 必須通過各服務現有的 JwtDecoder 檢查，內容須包含：
    - `typ=Bearer`。
    - `preferred_username`，值為 `service-account-ticket-service`。
    - `realm_access.roles` 含 `SERVICE`。

    因此該 client 的 default client scopes 須包含 `basic`、`profile`、`roles`。realm 檔不指定時沿用 realm 預設；若指定，就不可漏掉這三個。
- **取得 Token**：
  - ticket-service 以 `spring-boot-starter-oauth2-client` 取得並快取 Token，過期前自動更新。
  - 取 Token 的請求須設逾時，連線與讀取各 3 秒（`ticket.triage.token-timeout`）。框架預設的 token client 沒有逾時，Keycloak 卡住時建單會一直等。
  - Token 有快取，平常只多一次分類呼叫；最壞情況下，建單多等「取 Token 3 秒加分類 10 秒」。
  - token 端點的位址由環境變數 `KEYCLOAK_TOKEN_URI` 設定（2026-12-07 定案）。本機預設 `http://localhost:8080/realms/smart-ticket/protocol/openid-connect/token`；compose 傳入下一行的容器位址，不需寫進 `.env`。
  - 容器內向 `http://keycloak:8080/realms/smart-ticket/protocol/openid-connect/token` 取得。Token 的 issuer 仍是 `KC_HOSTNAME`（`http://localhost:8080/realms/smart-ticket`），接收端照常驗證簽章、issuer 與有效期限。
- **接收端**：`/internal/**` 只接受帶 `SERVICE` 角色的 Token。缺 Token 或 Token 無效回 401，角色不符回 403。
- **已匯入 realm 的環境**：realm 只在不存在時匯入，新的 client、角色與服務帳號的角色指派不會自動套用，須依 README 在管理主控台手動新增。
- **已知限制**：業務 API 沒有特別阻擋服務帳號的 Token。服務帳號沒有業務角色，依下方規則處理（例如查詢工單時視同 `EMPLOYEE`，但它沒有開過單，所以查不到任何工單）。client secret 只提供給 ticket-service，以及 Keycloak 匯入 realm 時使用。

**角色指派：**
- 每個帳號只給一個業務角色，權限不自動繼承。
- Token 同時帶兩個以上業務角色（`EMPLOYEE`、`ENGINEER`、`ADMIN`）時視為帳號設定錯誤，業務 API 一律回 403 `FORBIDDEN`；此檢查在查詢任何資料之前。Keycloak 內建的其他角色不計入。
- 沒有任何業務角色時不因此拒絕：「與角色無關」的權限（開單人結案）仍適用。
- GitHub、Google 首次登入只給 `EMPLOYEE`；`ENGINEER`、`ADMIN` 須在 Keycloak 手動指派。

**角色與權限對照：**

| 操作 | EMPLOYEE | ENGINEER | ADMIN |
|---|---|---|---|
| 建立工單 | 可 | 可 | 可 |
| 查詢工單、轉移歷程、停表歷程 | 只限自己開的 | 全部 | 全部 |
| Assigned、Pending、Resolved 之間的轉移（含重開） | 不可 | 只限自己負責的 | 不可 |
| 轉派到另一組（限 Assigned、Pending） | 不可 | 只限自己負責的 | 可 |
| Resolved → Closed | 只限自己開的 | 只限自己開的 | 只限自己開的 |
| 查看 Jev 分數與標記（主管介入、資安事件） | 不可 | 可 | 可 |
| KB 文章查詢 | 可 | 可 | 可 |
| KB 文章新增、修改 | 不可 | 可 | 可 |
| KB 文章刪除 | 不可 | 不可 | 可 |
| 知識庫搜尋（`POST /api/kb/search`，5.1） | 只搜文章 | 文章與已結案工單 | 文章與已結案工單 |
| 知識庫補索引（`POST /api/kb/reindex`） | 不可 | 不可 | 可 |
| AI 問答（`POST /api/assistant/ask`） | 可（來源只有文章） | 可 | 可；另可帶 `useRag=false` 做對照 |
| AI 對話式操作（`POST /api/assistant/chat`） | 可（轉派是否允許由 ticket-service 依本表判斷） | 可 | 可 |
| 臨時停班登記、查詢、取消 | 不可 | 不可 | 可 |
| 儀表板 | 不可 | 不可 | 可 |

- 「開單人」指 Token 的 `sub` 等於工單的 `requester_id`，與角色無關。
- 「負責工程師」指 `ENGINEER` 的 Token 內 `engineer_id` 等於工單的 `assignee_id`。`engineer_id` 是在 Keycloak 設定的使用者屬性，為不可重複的正整數；Token 缺少此值時不能做限負責工程師的轉移。
- Open → Assigned 是系統動作，任何使用者角色都不能經 API 執行，自動分派完成前也一樣。
- 7 天自動關閉由系統執行，不屬於任何使用者角色。
- `/actuator/health` 不需要 Token；Swagger UI 與 `/v3/api-docs` 也不需要（第 10 節）。
- 沒有業務角色的 Token（2026-12-07 定案）：
  - 查詢工單時視同 `EMPLOYEE`，只能查自己開的工單（開單人與角色無關）。
  - 以下端點須帶一個業務角色，沒有時回 403：
    - 知識庫的文章與搜尋。文章 API 2026-12-04 已如此實作。
    - AI 問答（`/api/assistant/ask`）。
    - AI 對話式操作（`/api/assistant/chat`）。2026-12-07 定案收緊：原實作沒有業務角色也不拒絕，服務帳號的 Token 也能呼叫。在「AI 分類接入建單與服務間驗證」任務一併修改。
- 主管介入的對象是 `ADMIN`，可查看工單與轉派組別，不能做狀態轉移。主管介入與資安事件只做標記（2026-12-04 定案）：`ADMIN` 透過工單清單依標記篩選查看，不主動發通知；通知列為日後可擴充項目。

**狀態轉移 API 的檢查順序：** 同一請求符合多種錯誤時，回應第一個不符合的項目（請求內容的 400 驗證在這之前）。
1. Token 帶兩個以上業務角色：403 `FORBIDDEN`。
2. 找不到工單：404 `TICKET_NOT_FOUND`。
3. 呼叫者不是開單人，也不是負責工程師：403 `FORBIDDEN`，訊息不透露工單狀態、開單人或負責人。
4. 轉移不合法：409 `INVALID_STATUS_TRANSITION`。
5. 轉移合法但身分不符上表：403 `FORBIDDEN`。
6. 其他檢查（重開期限、併發衝突、資料一致性等）。

## 4.2 Request ID 與日誌安全

- **Header**：`X-Request-Id`。請求帶入合法值就沿用，沒帶或不合法就由服務產生。合法值為 1–64 個字元，只允許英數字、`-`、`_`，避免任意內容污染 log。
- **回應**：每個回應（含錯誤回應）的 header 都帶同一個 `X-Request-Id`。
- **日誌**：維持文字格式，處理該請求期間的每一行 log 都印出 request id。
- **查錯目標**：發生錯誤時，只憑回應中的 request id 就能查到紀錄並看懂發生什麼事，不需要另外知道時間、服務或操作內容。
- **錯誤回應必有 log**：ticket-service、kb-service 每個 HTTP 狀態 400 以上的回應都要有一行錯誤紀錄，包括框架處理的錯誤（例如路徑不存在、405、415）與不經 `@RestControllerAdvice` 的回應（例如驗證層的 401、403）。4xx 用 `WARN`，5xx 用 `ERROR`。
  - 這一行包含：請求方法、路徑、HTTP 狀態、錯誤碼（沒有 9.3 錯誤碼時省略）、原因。例：`WARN [abc-123] PUT /api/tickets/5/transition -> 409 INVALID_STATUS_TRANSITION：不允許的狀態轉移：CLOSED -> ASSIGNED`
  - 原因只寫本系統自己定義的訊息；框架例外的原文可能夾帶輸入值，不直接寫入。
  - 驗證失敗記欄位名稱與違反的規則，不記使用者填的值。
  - 500 另外記例外類型與完整堆疊。
- **分層保存**：log 另外寫成檔案，放在 Docker Volume，容器重建後仍保留。以固定規則分兩層，不以分數或 AI 判斷。

  | 層級 | 內容 | 保留天數 | 大小上限（預設，可設定） |
  |---|---|---|---|
  | 一般 | 所有 log | 30 天 | 每個服務 500 MB |
  | 重要 | 所有 `ERROR`（含 500 與資料不一致）、401、403、Jev 降級事件（ai-assist-service 以 WARN 加重要標記寫入） | 180 天 | 每個服務 200 MB |

  - 重要紀錄兩個檔案都寫。超過一般層保留期限後只剩重要紀錄，因此每一筆須單獨看得懂（符合上述錯誤紀錄的內容）。
  - 兩個檔案分開限制大小，超過保留天數或大小上限即刪除最舊的紀錄；超出範圍的紀錄查不到。
  - 以 Spring Boot 內建的 Logback 實作，不新增服務或外部依賴。
- **查詢方式**：提供一個可在 Windows PowerShell 執行的指令，輸入 request id，即搜尋各服務的一般與重要紀錄（含已輪替的舊檔；涵蓋 ticket、kb、notification、ai-assist、dashboard 五個服務，新服務上線時加入，見下方「範圍」），列出相關紀錄與完整堆疊，並在 README 說明。
- **已知限制**：HTTP header 無法解析時（例如 header 過大），框架在產生 request id 前寫出的那行 log 沒有 id。
- **範圍**：
  - 最先在 ticket-service、kb-service 實作；notification-service 已比照，request id 取自事件。
  - ai-assist-service、dashboard-service 也有 HTTP API，同樣適用本節全部規則（2026-12-07 定案）：錯誤回應必有 log、分層保存、查詢腳本。log Volume 比照現有命名：`smart-ticket-ai-assist-logs`、`smart-ticket-dashboard-logs`，查詢腳本須納入。
  - 服務間 HTTP 呼叫與 RabbitMQ 訊息都傳遞同一個 request id（`X-Request-Id` header）。
- **敏感資料不進 log**：密碼、Access Token／JWT、`Authorization` header、API Key 不得寫入任何 log；需要記錄請求內容時，敏感欄位必須遮罩。錯誤紀錄不記請求內容、網址的查詢參數與 header；500 的例外訊息與堆疊也不得含敏感資料。

## 5. AI 整合設計

### 5.1 Spring AI

- **Structured Output**：`TicketTriage` 物件（category、priority、suggestedTeam、estimatedHours），用 `BeanOutputConverter` 轉換。欄位說明的註解見下方「模型與已實作的部分」：已改用 Jackson 註解。
- **PromptTemplate**：工單描述轉換為分類 prompt。
- **RAG**：相似歷史工單 + KB 文章混合檢索，回答附來源文章 ID，向量持久化於 Chroma。
- **Function Calling**：對話式操作，例如「把 #1234 轉給網路組」→ 呼叫 `assignTicket`，需參數驗證與可呼叫範圍白名單。

**模型與已實作的部分（2026-12-03 實作，2026-12-07 補記）：**
- 模型供應商為 OpenAI，金鑰只走環境變數 `OPENAI_API_KEY`。chat 模型預設 `gpt-4o-mini`（可由 `OPENAI_CHAT_MODEL` 調整），temperature 0。
- 模型呼叫不重試，`spring.ai.retry.max-attempts` 設為 1；HTTP 連線逾時 5 秒、讀取逾時 20 秒。分類與對話的整體逾時不變。2026-12-08 定案，在「ai-assist-service 容器化與日誌」任務實作。
- `TicketTriage` 的欄位說明改用 Jackson 的 `@JsonClassDescription`、`@JsonPropertyDescription`。原因：Spring 的 `@Description` 不能用在 record 欄位；Spring AI 產生 JSON Schema 時認得 Jackson 的註解，效果相同。
- 分類結果的檢查：
  - priority 須為 P1–P3。
  - category、suggestedTeam 須在白名單內（`ai.triage.categories`、`ai.triage.teams`）。白名單須與 ticket-service 的 `ticket.assignment` 設定一致，目前靠人工同步。
  - category 白名單新增 `OTHER`（2026-12-07 定案，在「AI 分類接入建單」任務實作）：
    - 用途：AI 判斷不屬於任何專責組別時回 `OTHER`，避免被硬塞進 NETWORK 或 SOFTWARE。
    - ticket-service 的 category 對應表不加 `OTHER`，依 3.4 使用預設組別 general，轉移歷程註明使用預設組別。
    - 範例設定：`ai.triage.categories: [NETWORK, SOFTWARE, OTHER]`。
  - estimatedHours 須大於 0，且不超過上限（預設 200）。
  - 失敗類型為 `TIMEOUT`、`CALL_ERROR`、`PARSE_ERROR`、`INVALID_RESPONSE`，不丟例外。log 不含工單內容與模型原文。
- Function Calling（`POST /api/assistant/chat`，body `message` 必填、≤2000）：
  - 函式白名單只有 `assignTicket`。工單編號須出現在使用者訊息中，組別須在白名單內，每個請求最多呼叫一次。
  - 以使用者的 Token 與同一個 request id 呼叫 ticket-service 轉派 API。回應為 `{reply, action}`，`action` 是實際嘗試的轉派結果。
  - 模型失敗且未執行任何操作時回 503 `AI_UNAVAILABLE`。
  - `action.code` 的值（成功時為 null）：
    - `INVALID_ARGUMENT`：模型給的參數不合法（工單編號沒出現在訊息中、組別不在白名單等），未呼叫 ticket-service。
    - 其他：ticket-service 回 4xx 且內容為 9.3 格式時，錯誤碼原樣轉傳。
    - `TICKET_SERVICE_UNAVAILABLE`：其餘失敗，包括逾時、連不上、5xx、非 200 的成功狀態、無法解析的 4xx。表示結果不明。
  - 對話不保留上下文。
  - 權限：原實作只擋兩個以上業務角色。2026-12-07 定案改為須帶一個業務角色（4.1）。
- 未設定 `OPENAI_API_KEY` 時，服務仍須能啟動（2026-12-07 定案，**尚未實作**）：
  - 目前金鑰預設為空字串，Spring AI 啟動時的檢查會失敗；測試能跑是因為測試設定了假金鑰。
  - 由「ai-assist-service 容器化與日誌」任務修正：設定檔的預設值改用非空的佔位字串，模型呼叫時才失敗，走上述錯誤處理（第 10 節）。

**工單分類接入建單（2026-12-07 定案）：**
1. ticket-service 驗證建單請求與權限（9.1）。
2. 在建單交易之外呼叫 ai-assist-service `POST /internal/triage`，帶 Client Credentials 取得的 Token（4.1）與同一個 request id：
   - body `{title, description}`，限制同建單欄位。
   - 成功回 200 `{category, priority, suggestedTeam, estimatedHours}`；分類失敗回 503 `AI_UNAVAILABLE`。
   - 逾時：ticket-service 的呼叫逾時為 10 秒（`ticket.triage.timeout`，可設定）。ai-assist-service 的模型逾時 `ai.triage.timeout` 改為 8 秒，必須小於呼叫端逾時。
   - 位址：`ticket.triage.url`，環境變數 `AI_ASSIST_URL`，預設 `http://localhost:8084`；compose 內為 `http://ai-assist-service:8080`。
   - 總開關：`ticket.triage.enabled`，預設 `true`；`false` 時不呼叫，直接走失敗時的處理但不記 WARN，供測試使用。
3. 成功時，`category`、`priority`、`suggested_team` 採用 AI 結果，請求帶的 `category` 不採用。ticket-service 會再檢查一次：
   - priority 不是 P1–P3：整筆視為分類失敗。
   - category 缺少、空白或超過 255 字：整筆視為分類失敗（2026-12-07 定案）。
   - suggestedTeam 不是已設定的組別：存 NULL。
   - category 不在對應表（例如 `OTHER`）：依 3.4 使用預設組別。
4. 失敗時，priority、category 用請求帶的值，`suggested_team` 為 NULL。失敗包括逾時、非 200 回應、取不到 Token、ai-assist-service 未啟動：
   - 記一行 WARN，只記失敗類型，不記工單內容。
   - 取不到 Token，或 ai-assist-service 回 401／403，屬於設定錯誤，改記 ERROR。
   - 建單一律不因分類失敗而失敗。
5. 開交易：存單、計算 SLA、規則式分派、提交。提交後發布 `ticket.created`（5.2）。

- 不可在交易內呼叫外部服務：避免一次 AI 呼叫長時間占住資料庫連線與鎖（6.5）。
- `estimatedHours` 只在 ai-assist-service 檢查範圍，不存檔（8.1 沒有這個欄位）。
- 建單請求的欄位不變（9.1）。`priority` 仍為必填，作為 AI 失敗時的備援。

**RAG 細節（2026-12-04 定案）：**
- **分工**：kb-service 負責 embedding、寫入與檢索 Chroma，並提供搜尋 API；ai-assist-service 呼叫該 API 取得檢索結果後產生回答，不直接讀寫 Chroma。
- **Embedding 模型**：OpenAI `text-embedding-3-small`，金鑰沿用環境變數 `OPENAI_API_KEY`。
- **問答端點**：ai-assist-service `POST /api/assistant/ask`，`EMPLOYEE`、`ENGINEER`、`ADMIN` 皆可使用。
- **索引同步**：文章新增、修改、刪除時同步索引。索引失敗時文章的變更照常完成，記錄 log，並提供補索引機制。
- **來源引用**：回答附的來源 ID 一律取自檢索結果，不採用模型自行產生的 ID；檢索不到相關內容時，明確回答找不到。
- **「找不到」的判定**：由 Jev 判斷檢索結果是否足以回答（見 5.4）；Jev 不可用時退回相關度門檻。
- **實作順序**：先做 KB 文章（文章 CRUD API → 索引與檢索 API → 問答與來源引用），相似歷史工單另行實作。
- **歷史工單的權限**：只有 `ENGINEER`、`ADMIN` 的回答可引用歷史工單。

**RAG 索引與檢索（Chroma RAG (b)，kb-service，2026-12-07 定案）：**
- **套件**：Spring AI 1.0.0 的 Chroma VectorStore（`spring-ai-starter-vector-store-chroma`，呼叫 Chroma v2 API），以及 OpenAI embedding。kb-service 只用 embedding，不使用 chat 模型。
- **相容性**：
  - 實作第一步，先對 Chroma 1.5.9 實測新增、查詢、依條件刪除。
  - 不相容時依序改為：(1) 升級到 Spring AI 1.0.x 的最新修補版；(2) 以 Spring AI 的 `VectorStore` 介面自寫實作，直接呼叫 Chroma v2 REST API。
  - 不更換 Chroma 版本，也不新增其他向量庫。實測結果記入 docs/log.md。
- **Collection**：單一 collection `smart_ticket_kb`，距離為 cosine，score = 1 − cosine distance，越大越相關。Chroma 預設距離是 L2，必須確認建立時設為 cosine（6.5）。tenant、database 用設定檔中的固定值。
- **向量與 metadata**：向量 id 為 `{sourceType}-{sourceId}-{chunkIndex}`（例：`ARTICLE-12-0`）。

  | metadata | 說明 |
  |---|---|
  | `sourceType` | `ARTICLE` 或 `TICKET`（TICKET 見下方「相似歷史工單」） |
  | `sourceId` | 文章 id 或工單 id（數值） |
  | `title` | 文章或工單的標題 |
  | `category` | 分類。沒有分類時省略此欄位，因為 Spring AI 的 Document metadata 不接受 null |
  | `chunkIndex` | 段落序號，從 0 起算 |

- **切段**：Spring AI `TokenTextSplitter`，每段預設 800 token（`kb.index.chunk-size` 可調）。每段前加一行「標題：…」再做 embedding。
- **同步時機**：
  - 文章新增、修改、刪除的資料庫交易提交後，在同一個請求內更新索引。
  - 修改與刪除時，先刪除該文章的全部向量（條件為 `sourceType == 'ARTICLE'` 且 `sourceId` 相符）；修改再寫入新的段落。
- **失敗處理**：
  - embedding 或 Chroma 失敗時，文章 API 照常回成功，另記一筆 ERROR（文章 id、操作、失敗類型；不記內容），寫入重要層。以補索引修復。
  - 刪除文章時若索引刪除失敗，殘留的向量在搜尋時濾掉（見下方）。
- **補索引**：`POST /api/kb/reindex`（限 `ADMIN`）。
  - 刪除全部 `ARTICLE` 向量，再依資料庫重建全部文章。
  - 同步執行，回 200 `{indexedArticles, failedArticles}`。
  - 同一時間只執行一個，第二個請求等前一個完成。
  - `TICKET` 向量不受影響。
- **啟動不依賴 Chroma**：
  - docker-compose 中 kb-service 不 `depends_on` chroma。Chroma 不可用時，文章 API 與健康檢查照常運作。
  - Spring AI 的 Chroma 向量庫元件預設在啟動時就連 Chroma，檢查 tenant、database、collection，連不上會讓 kb-service 啟動失敗。因此須延後到第一次使用時才連線與初始化：
    - 初始化時 collection 不存在就自動建立（`initialize-schema` 為 true，cosine）。
    - 初始化失敗時，依當下功能的失敗處理（索引記 ERROR、搜尋回 503），下次使用再試。
  - 測試不連 Chroma（見下方「測試」）。
- **啟動時補索引**：
  - 向量庫中沒有任何 `ARTICLE` 向量時，自動補索引一次，在背景執行、不擋啟動。
  - Chroma 尚未就緒時，每 10 秒重試一次，最多 5 分鐘；仍失敗就記 ERROR，之後由 `ADMIN` 以補索引修復。
  - 已有向量就不重建；向量持久化於 `chroma-data` Volume。
- **種子資料**：`data.sql` 改為 `articles` 表為空時才插入，避免刪除的種子文章在重啟後復活。種子文章由上述啟動補索引寫入向量庫。
- **搜尋 API**：`POST /api/kb/search`
  - 權限：須帶一個業務角色；多個業務角色或沒有業務角色回 403。
  - body：`query`（必填，去頭尾空白後 1–1000 字）、`topK`（選填，預設 4，範圍 1–10）。
  - Metadata Filtering 在 kb-service 依呼叫者 Token 的角色執行，請求不能指定：`EMPLOYEE` 只搜 `sourceType == 'ARTICLE'`；`ENGINEER`、`ADMIN` 搜文章與工單。
  - 回應 200：`{results: [{sourceType, sourceId, title, content, score}]}`，依 score 由高到低。`content` 是命中的段落文字。kb-service 不套用相關度門檻，門檻由問答端決定。
  - 命中的 `ARTICLE` 若資料庫已無該文章（索引刪除失敗留下的），回傳前濾掉並記 WARN（文章 id）。
  - embedding 或 Chroma 不可用時回 503 `KB_SEARCH_UNAVAILABLE`。
  - log 不記 query 與命中內容。
- **設定**：
  - `OPENAI_API_KEY`：未設定時 kb-service 照常啟動，索引與搜尋失敗並記錄。設定檔的預設值用非空的佔位字串（第 10 節）。
  - Chroma 位址：`kb.chroma.url`，環境變數 `CHROMA_URL`，預設 `http://localhost:8000`；compose 內為 `http://chroma:8000`。
- **測試**：EmbeddingModel 與 VectorStore 以假物件或本機假伺服器替代，不需要金鑰，也不需要真實 Chroma。可另加 `*IT`，無金鑰時跳過。
- **實作定案（2026-12-08）**：
  - 相容性實測結果（Chroma 1.5.9，實作時在暫時容器上實測）：Spring AI 1.0.0 原生 Chroma 向量庫不相容。upsert 與依條件刪除的路徑以 collection 名稱代替 UUID（Chroma 回 400，`Collection ID is not a valid UUIDv4`），建立 collection 只給名稱時距離為 L2。升級到 Spring AI 1.0.3 仍不能解決。因此採用上方第 (2) 項：以 `VectorStore` 介面自寫實作，直接呼叫 Chroma v2 REST，建立 collection 時設 `hnsw:space = cosine`。Spring AI 的 `ChromaFilterExpressionConverter` 仍用於把 Filter 轉為 where 條件。
  - 補索引時向量庫無法刪除既有向量：回 200，`indexedArticles = 0`、`failedArticles = 文章總數`，並記 ERROR。
  - 搜尋先查向量、之後才濾掉已刪文章，回傳筆數可能少於 topK，接受此限制。
  - 補索引進行中的文章即時異動，可能被補索引讀到的舊快照覆蓋，列為已知限制，由 `ADMIN` 再次執行補索引修復。
  - kb-service 呼叫 OpenAI embedding：連線逾時 5 秒、讀取逾時 20 秒，與 ai-assist-service 的模型呼叫一致。
  - 切段的最小長度改為 1（Spring AI 預設為 5），避免過短的文章被靜默丟棄、搜尋不到。「標題：…」行只用於 embedding 輸入，儲存與回傳的 content 不含此行。

**RAG 問答（Chroma RAG (c)，ai-assist-service，2026-12-07 定案）：**
- `POST /api/assistant/ask`，body：
  - `question`：必填，去頭尾空白後 1–1000 字。
  - `useRag`：選填，預設 `true`。`false` 只限 `ADMIN`，其他角色帶 `false` 回 403。
- 權限：須帶一個業務角色（4.1）。
- 流程：
  1. 以使用者的 Token 與同一個 request id 呼叫 kb-service `POST /api/kb/search`。`topK` 預設 4（`ai.rag.top-k`），逾時 5 秒。
  2. 沒有任何結果時：`answered=false`、`judgedBy=NO_RESULTS`，不呼叫模型。
  3. 判斷是否足以回答。Jev (c) 上線前用相關度門檻：`ai.rag.similarity-threshold`，預設 0.4。
     - 保留 score ≥ 門檻的結果。
     - 全部都不到門檻時：`answered=false`、`judgedBy=THRESHOLD`，不呼叫模型。
     - Jev (c) 上線後改依 5.4。
  4. 足以回答時，把保留的結果（編號、標題、內容）放進 prompt，逾時 20 秒。prompt 要求模型：
     - 只根據提供的內容，用繁體中文回答。
     - 內容不足時明說找不到。
     - 不得自行編造來源。
- 回應 200：`{answered, answer, sources: [{sourceType, sourceId, title, score}], judgedBy}`
  - `sources` 一律取自交給模型的檢索結果：依 score 排序，同一來源只列一次。不採用模型輸出中的 id。
  - `answered=false` 時，`answer` 為固定文字「知識庫中找不到相關內容，建議建立工單由工程師協助。」（設定檔可改），`sources` 為空陣列。
  - `judgedBy` 的值：`JEV`、`THRESHOLD`、`NO_RESULTS`、`DISABLED`。
- `useRag=false`（給 rag-eval 對照用）：不檢索，模型直接回答；`sources` 為空，`judgedBy=DISABLED`。
- 錯誤：
  - kb-service 逾時、連不上或回 5xx：503 `KB_SERVICE_UNAVAILABLE`。
  - kb-service 回 401／403：以相同的狀態與錯誤碼回應。
  - kb-service 回其他 4xx（2026-12-08 定案，比照 5.1「對話式操作」中 ticket-service 回 4xx 的做法）：回應符合 9.3 格式的，狀態與錯誤碼原樣轉傳；無法解析或不符格式的，回 503 `KB_SERVICE_UNAVAILABLE`。
  - 模型失敗或逾時：503 `AI_UNAVAILABLE`。
- log 不記問題、回答與檢索內容。
- 測試：kb-service 與模型都用本機假伺服器替代。

**相似歷史工單（Chroma RAG (d)，2026-12-07 定案）：**
- **收錄範圍**：只收 `CLOSED` 的工單。結案後內容不再變，不需處理重開。
- **來源**：
  - ticket-service 在轉為 CLOSED 的交易提交後，發布 `ticket.closed`（9.6）。
  - kb-service 以佇列 `kb.ticket-closed` 消費，寫入同一個 collection（`sourceType=TICKET`，`sourceId` 為工單 id）。
  - 內容是標題、描述與解法摘要。解法摘要取該工單最後一次轉為 RESOLVED 時的轉移 `reason`，可為 null。
  - **段落格式（2026-12-09 定案）**：標題只放在 metadata 與「標題：…」前綴（比照文章，儲存的 content 不含標題行）。儲存的 content 為 `description` 接換行，再接「解法：」加 `resolution`；`resolution` 為 null 時省略「解法：」段。
  - **兩者皆為 null（2026-12-09 定案）**：不寫入新段落，只刪除該工單既有的 `TICKET` 向量。
- **冪等**：先刪除該工單的全部向量再寫入，重複收到事件結果相同。
- **失敗處理**：比照既有消費端：重試 3 次（1s、2s、4s）後進死信；毒訊息直接進死信。embedding 或 Chroma 失敗屬於可重試的失敗。
- **毒訊息（2026-12-09 定案，嚴格檢查）**：`title` 缺漏或非字串、`eventId` 缺漏或非 UUID、`ticketId` 非整數，皆視為毒訊息，直接進死信（比照 `JevResultHandler`）。
- **RabbitMQ 連線**：kb-service 比照 ticket-service，不 `depends_on` rabbitmq，在背景重新連線。
- **權限**：Metadata Filtering 見上方搜尋 API。問答來源標示 `sourceType`，工單顯示為「工單 #id」。
- **資料邊界**：kb-service 只保存檢索用的副本（向量與段落文字），不保存工單本身，也不讀 ticket_db。
- **已知限制**：
  - RAG (d) 上線前已結案的工單不會收錄，也不補收。
  - 佇列由消費端宣告，kb-service 宣告佇列之前發布的 `ticket.closed` 會被丟棄。

### 5.2 Jev — 例外標記（2026-12-04 定案）

- **定位**：工單系統的決策節點，只做有限選項的判斷，不生成文字，也不選組、不改派、不轉移狀態（見 3.4）。共三個用途：建單後的例外標記（本節）、工單打分（5.3）、問答把關（5.4）。
- **例外標記的題目**：
  - `needs_escalation`（`noul`）：是否需要主管立即介入
  - `security_incident`（`noul`）：是否疑似資安事件（例如帳號遭盜用、釣魚郵件、惡意程式）
- **判定門檻**：`noul` 機率 ≥ 0.7 存 `true`，< 0.7 存 `false`；門檻寫在 ai-assist-service 設定檔，可調整。
- **呼叫方式**：`POST https://api.typesafe.ai/v1/systemone`，Header `Authorization: Bearer <API_KEY>`、`Content-Type: application/json`。金鑰只走環境變數 `JEV_API_KEY`。例外標記的兩題與 5.3 的三題放在同一個請求，每張工單呼叫一次。
- **流程（非同步，不卡住建單，見 6.3）：**
  1. ticket-service 建單交易提交後，在現有 exchange 發布「工單已建立」事件（routing key 為 `ticket.created`），內容為工單 id、title、description、priority、category 與 request id。發布方式沿用狀態轉移事件：提交後才發、發布失敗只記 `ERROR`，不讓建單失敗。分派結果（含組別內沒有工程師而維持 Open）不影響是否發布。
  2. ai-assist-service 以自己的佇列消費此事件，呼叫 Jev，做型別與範圍檢查（見 6.3）。
  3. ai-assist-service 將結果發成一則「Jev 判斷結果」訊息（routing key 為 `ticket.jev.result`）：工單 id、兩個標記、三個分數，判斷失敗的項目為 `null`。
  4. ticket-service 消費結果訊息，寫入 `tickets` 的標記與分數欄位（8.1）。
- **寫入規則**：結果寫入只更新 Jev 欄位，不經狀態機、不寫轉移歷程、不遞增 `version`，避免與使用者的狀態轉移互相造成樂觀鎖衝突。找不到工單時丟棄訊息並記 `WARN`。重複收到同一張工單的結果時直接覆寫（結果相同，冪等）。
- **服務間身分**：兩段都經 RabbitMQ，ai-assist-service 不需要呼叫 ticket-service 的 HTTP API，因此 Jev 不需要服務帳號或新角色。建單分類使用的服務帳號另見 4.1。訊息帶 `X-Request-Id` header，沿用建單請求的 request id（4.2）。
- **訊息格式（2026-12-04 定案）**：JSON 欄位名稱使用 camelCase，與 9.1 的回應欄位一致。分數以 1～5 刻度送出：Jev 原值為 0～4，加 1 換算（2026-12-10 定案，取代 2026-12-09「不做換算」）；原值超出 0～4 或缺漏者為 `null`。ticket-service 收到超出 1.00～5.00 的分數時，該項存 `NULL` 並記 `WARN`，其餘欄位照常寫入。
- **事件 id 與欄位（2026-12-04 定案）**：兩種訊息比照狀態轉移事件，各帶自己的 `eventId`（UUID），同時設為 AMQP `messageId`；兩者以 `X-Request-Id` header 串接。
  - 「工單已建立」：`eventId`、`ticketId`、`title`、`description`、`priority`、`category`、`requestId`。
  - 「Jev 判斷結果」：`eventId`、`ticketId`、`needsEscalation`、`securityIncident`、`difficultyScore`、`urgencyScore`、`impactScore`；判斷失敗的項目為 `null`。
- **佇列（2026-12-04 定案，沿用 notification-service 的命名）**：各消費端宣告自己的佇列、綁定與死信佇列，發布端只宣告 exchange；死信 exchange 共用 `ticket.events.dlx`（direct）。

  | 消費端 | routing key | 佇列 | 死信 routing key | 死信佇列 |
  |---|---|---|---|---|
  | ai-assist-service | `ticket.created` | `ai-assist.ticket-created` | `ai-assist.ticket-created.dead` | `ai-assist.ticket-created.dlq` |
  | ticket-service | `ticket.jev.result` | `ticket.jev-result` | `ticket.jev-result.dead` | `ticket.jev-result.dlq` |

- **失敗處理**：
  - Jev 逾時、回傳錯誤或某題缺漏、型別不符、超出範圍：該項存 `null`（`null` 表示「未判斷」，不等於「否」），記一筆 Jev 降級事件（4.2 重要層），結果訊息照常送出；不重試 Jev，也不用規則推算。
  - 訊息消費失敗（例如資料庫錯誤）：沿用現有的死信佇列策略。
  - 已知限制：「工單已建立」事件發布失敗時，該工單不會有標記與分數（清單排序排在最後），不另做補判斷。
- **日誌**：事件與結果訊息含工單內容，log 只記工單 id、事件 id 與失敗類型，不記 title、description 與 Jev 回傳原文（4.2）。
- **實作方式（Jev (b)，2026-12-07 定案）：**
  - Jev (b)(c) 依下方的「Request 結構」「Response 結構」實作（格式已於 2026-12-10 以真實呼叫確認）。組請求與解析回應集中在 `JevConverter`、`JevQuestion`，格式變動時只改這兩個類別與本節。
  - 設定：
    - `JEV_API_KEY`：未設定時不呼叫 Jev，五項都送 `null`，並記降級事件（失敗類型 `NOT_CONFIGURED`）。
    - `ai.jev.url`：預設 `https://api.typesafe.ai/v1/systemone`。
    - `ai.jev.timeout`：Jev (b) 預設 10 秒。
    - `ai.jev.threshold`：0.7。
    - 模型名稱 `jev-latest`，寫在設定檔。
  - 解析規則：
    - `noul` 須為 0～1 的數值。
    - `score` 題：Jev 回傳的刻度由 0 起算（5 個等級為 0～4），原值須為 0～4 的數值；加 1 換算為 1～5，再四捨五入為兩位小數後送出（2026-12-10 定案）。ticket-service 以 1～5 的規則再檢查一次（docs/log.md #33）。
    - 題目缺漏、型別不符、超出範圍：該項為 `null`，並記一筆降級事件（題目與失敗類型）。
  - 降級事件：ai-assist-service 以 WARN 加重要標記寫入重要層（4.2）。內容只有工單 id、事件 id、題目與失敗類型。
  - 消費：
    - Jev 呼叫失敗不算訊息消費失敗，照樣送出含 `null` 的結果。
    - 發布結果失敗時依重試策略重試；重試會再呼叫一次 Jev，成本可忽略。
    - 結果訊息用新的 `eventId`（UUID，同時設為 messageId）；`X-Request-Id` 沿用「工單已建立」事件的 request id。
    - ai-assist-service 比照 ticket-service，不 `depends_on` rabbitmq，在背景重新連線。
  - 測試：Jev 以本機假伺服器替代，不需要金鑰。
- **Request 結構（`noul`、`score` 的格式已於 2026-12-10 以真實呼叫確認；`score` 題必須帶 `criteria` 陣列，依序為 5.3 的 1～5 級說明，缺少時 Jev 對整個請求回 422）：**
  ```json
  {
    "model": "jev-latest",
    "state": { "title": "工單標題", "description": "工單描述文字", "priority": "P2", "category": "NETWORK" },
    "questions": {
      "needs_escalation":  { "type": "noul", "instructions": "是否需要主管立即介入" },
      "security_incident": { "type": "noul", "instructions": "是否疑似資安事件（帳號遭盜用、釣魚、惡意程式等）" },
      "difficulty": { "type": "score", "instructions": "處理難度", "criteria": ["照標準步驟即可完成", "需要簡單排查", "需要分析多個可能原因", "需要跨系統或跨組合作", "原因不明或需要外部廠商支援"] },
      "urgency":    { "type": "score", "instructions": "緊急程度", "criteria": ["可以之後再處理", "稍有不便，工作可繼續", "部分工作受阻", "重要工作受阻，替代方法有限", "工作完全停擺，不能等"] },
      "impact":     { "type": "score", "instructions": "影響範圍", "criteria": ["只影響一人，有替代方法", "一人的工作受阻", "一個小組受影響", "一個部門受影響", "多個部門或全公司受影響"] }
    }
  }
  ```
- **Response 結構（`score` 由 0 起算，另有 `confidence`、`legend`、`probabilities` 等欄位，程式不使用）：**
  ```json
  {
    "answers": {
      "needs_escalation":  { "type": "noul", "noul": 0.12 },
      "security_incident": { "type": "noul", "noul": 0.81 },
      "difficulty": { "type": "score", "score": 1.95 },
      "urgency":    { "type": "score", "score": 3 },
      "impact":     { "type": "score", "score": 0.4 }
    },
    "usage": { "input_tokens": 260 }
  }
  ```
- **成本考量**：輸入計費（約 $0.042 / 百萬 token），輸出免費；單張工單的呼叫成本可忽略不計，適合高頻呼叫。
- **外部傳送**：工單的 title、description 會送到 TypeSafe AI；與 Spring AI 分類送到 OpenAI 相同，屬已知的資料外送。

### 5.3 Jev — 工單打分

對每張工單打三個分數：處理難度、緊急程度、影響範圍。使用 Jev 的 `Score` 題型，各分 5 級：

| 分數 | 處理難度 | 緊急程度 | 影響範圍 |
|---|---|---|---|
| 1 | 照標準步驟即可完成 | 可以之後再處理 | 只影響一人，有替代方法 |
| 2 | 需要簡單排查 | 稍有不便，工作可繼續 | 一人的工作受阻 |
| 3 | 需要分析多個可能原因 | 部分工作受阻 | 一個小組受影響 |
| 4 | 需要跨系統或跨組合作 | 重要工作受阻，替代方法有限 | 一個部門受影響 |
| 5 | 原因不明或需要外部廠商支援 | 工作完全停擺，不能等 | 多個部門或全公司受影響 |

- **呼叫方式**：三題與 5.2 例外標記的兩題放在同一個請求。由 ai-assist-service 呼叫 Jev，結果經 RabbitMQ 交由 ticket-service 寫入工單（流程與寫入規則見 5.2、8.1）。
- **分數格式**：儲存為 1.00～5.00，可帶小數。2026-12-10 實測 `Score` 題型：Jev 回傳刻度由 0 起算（5 級為 0～4），因此加 1 換算為 1～5（取代 2026-12-09「不做換算」的定案，只適用於 ai-assist-service 解析 Jev 回應時）；Jev 原值超出 0～4 者存 `null`。
- **實測（2026-12-10）**：10 筆自擬的模擬工單直接呼叫 Jev（全部 200）。以門檻 0.7 判定，主管介入與資安事件各 10/10 符合預期。分數與預期值的平均絕對誤差：影響範圍 0.21、緊急程度 0.36、處理難度 0.44；誤差在 0.5 以內者依序為 8、7、7 筆，最大誤差為處理難度 1.69。單次呼叫延遲中位數 0.24 秒、最大 0.39 秒，因此門檻 0.7 與逾時 10 秒不變。預期值由本專案自訂、樣本小，僅供初步參考。
- **用途**：只供顯示與工單清單排序，沒有分數的工單排在最後。分數不影響優先級、SLA、分派與通知；緊急程度不取代 P1～P3，影響範圍不取代主管介入判斷。
- **可見範圍**：只有 `ENGINEER`、`ADMIN` 看得到分數（見 4.1）。
- **失敗處理**：Jev 逾時、回傳錯誤，或某個分數缺漏、超出範圍時，該分數存 `NULL` 並記錄事件；不用規則推算分數，也不影響建單與分派。

### 5.4 Jev — 問答把關（2026-12-04 定案）

- **定位**：在 `POST /api/assistant/ask`（5.1）中，由 Jev 判斷檢索結果是否足以回答使用者的問題，取代單純的相關度門檻，減少模型在資料不足時硬答。
- **題目**：`answerable`（`noul`）：「以下檢索到的內容是否足以回答這個問題」。`state` 帶使用者問題與檢索結果（文章 id、標題、內容片段）。
- **流程**：
  1. ai-assist-service 呼叫 kb-service 搜尋 API 取得檢索結果；沒有任何結果時直接回答找不到，不呼叫 Jev。
  2. 呼叫 Jev：`answerable` ≥ 0.7（與 5.2 共用門檻設定）才交給模型產生回答並附來源；< 0.7 回答找不到。
     - Jev 判斷的對象就是全部 Top-K 檢索結果（2026-12-07 定案）。
     - 判斷可以回答時，交給模型、列為來源的也是這同一組，不再套相關度門檻。
     - 相關度門檻只在 Jev 失敗時使用（見下方「降級」）。
  3. 型別與範圍檢查同 6.3。
- **降級**：Jev 逾時或失敗時，退回相關度門檻判斷（預設 0.4，見 5.1「RAG 問答」），問答照常運作，並記一筆 Jev 降級事件。回應的 `judgedBy` 為 `THRESHOLD`；Jev 判斷成功時為 `JEV`。
- **逾時與內容（2026-12-07 定案）**：Jev 呼叫逾時 5 秒（`ai.jev.ask-timeout`）。`state` 中每筆檢索結果的內容最多 500 字。格式同 5.2（2026-12-10 已以真實呼叫確認可用）。
- **同步呼叫**：問答本身就是使用者等待回覆的請求，Jev 在請求內同步呼叫，須設明確逾時。
- **外部傳送**：使用者問題與檢索到的文章內容會送到 TypeSafe AI。歷史工單（RAG (d)）納入檢索後，只有 `ENGINEER`、`ADMIN` 的問答會把歷史工單內容送給 Jev（與 5.1 權限一致）。

## 6. 邏輯盲點與容易出錯的地方

這一節記錄設計時已經意識到、但容易在實作中漏掉或做錯的地方，供日後實作與代碼審查時對照。

### 6.1 SLA 計時

- **停表期間的 due time 不會跟著平移**：若只在工單上疊加 `pausedMinutes`，沒有獨立的停表歷程表，會無法回答「這張單到底停了幾次、各停多久」，稽核時說不清楚。必須有獨立的 Pending 歷程表，每次進出各一筆記錄。
- **工作日曆的邊界情況**：週五下班前（例如 17:59）開的 P2 工單，解決時限是「1 個工作天」，必須從下一個工作時段起算，不能簡單地加 24 小時，否則會把週末算進去。依 3.1 的換算，週五當天計入 1 分鐘，剩下 539 分鐘從下週一 09:00 起算，到期時間為下週一 17:59。
- **臨時停班晚於建單公告**：颱風假通常前一晚才公告，建單時寫入的 due time 是用舊日曆算的。若逾期判定直接比對 due time，補登的停班日不會生效；因此判定時須以當下的日曆重算（見 3.3 工作日曆）。已知限制：年度行事曆與臨時停班都須人工維護，漏登或晚於工單解決才補登的時段不會回溯修正已定案的結果。
- **不採用「手動開關計時」**：曾考慮由人員每天上班時開啟、下班時關閉計時，但被考核的人可自行控制時鐘，忘記操作時預設行為也會錯誤，且無法事先算出到期時間。因此改為預設依日曆自動計時，只有例外（臨時停班）需要人工登記。
- **重開工單（Resolved → Assigned，7 天內）是否重算 SLA**：已定案（2026-11-29）不重算，規則見 3.2。理由：問題沒解決，時鐘就不該停，也避免靠提早按 Resolved 提高達成率。已知限制：使用者較晚回報時，停在 Resolved 的時間仍算在 SLA 內；原本判定達成的工單可能在重開後變成逾期，日後 dashboard-service 的統計須能更新舊結果。

### 6.2 狀態機

- **併發轉移**：兩個人（或系統事件）同時嘗試轉移同一張工單的狀態，若沒有樂觀鎖或版本控制，可能產生不一致的歷程紀錄。Entity 應該加 `@Version` 欄位。
- **非法轉移的判斷要在 Service 層做，不能只靠前端擋**：API 本身必須驗證，否則直接呼叫 API 就能繞過。

### 6.3 AI 與 Jev 整合

- **Jev 不驗證語意正確性，只給機率**：機率高不代表判斷一定對，不能無條件相信回傳結果。已定案（2026-12-04）以固定門檻 0.7 判定，且 Jev 的結果只用於標記、打分與問答把關，不自動執行選組、改派、狀態轉移等不可逆的動作；不另設人工複核佇列。
- **Jev 回傳的值若不在原本定義的範圍裡（理論上不會發生，但程式仍要防禦）**：解析 response 時要做型別與範圍檢查（`noul` 須為 0～1、`score` 須在定義的刻度內、題目缺漏視為失敗），不能直接 cast 使用。
- **Structured Output 與 Jev 的分工若沒有清楚切開，容易重工**：如果 Spring AI 已經判斷了 `suggestedTeam`，Jev 又重新判斷一次「該分給哪組」，邏輯上是重複的。已定案（2026-12-04）Jev 不參與選組，只做例外判斷與打分（見 3.4、5.2）。
- **「未判斷」不等於「否」**：Jev 失敗時標記存 `NULL`。顯示與篩選時要區分 `NULL` 與 `false`，否則 Jev 掛掉期間所有工單看起來都「不需要主管介入」。
- **AI 服務（Spring AI 或 Jev）逾時或掛掉時，工單建立流程不能被卡住**：分類與分派邏輯應該用非同步或加上明確的 timeout + fallback，不能讓 AI 呼叫成為整個開單流程的單點故障。已定案（2026-12-07）：
  - 分類在交易外同步呼叫，逾時 10 秒，失敗時退回請求的值（5.1）。
  - Jev 經 RabbitMQ 非同步執行（5.2）。

### 6.4 CQRS 與異步

- **事件順序問題**：如果 dashboard-service 用訊息佇列同步資料，必須處理「訊息晚到」或「亂序到達」的情況，否則統計數字可能短暫不準。這點在 Demo 或面試時很適合主動提出來討論。已定案（2026-12-07）：
  - 事件帶工單快照（統計所需的欄位，不含 title、description）與版本號，dashboard 只接受比已存版本新的事件。
  - 漏掉的事件由下一則事件的快照補正（8.4、9.6）。
- **消費失敗的訊息要去哪裡**：沒有死信佇列（DLQ）或重試機制的話，失敗訊息會憑空消失，這是最常被抽問「資料不一致時會發生什麼」的地方。

### 6.5 實作時容易漏掉的地方（2026-12-07 盤點）

- **交易內不可呼叫外部服務**：AI 分類、embedding、Chroma 都在資料庫交易之外呼叫。索引在文章交易提交後才更新，避免外部呼叫占住連線與鎖，也避免交易回滾了、索引卻已寫入（5.1）。
- **事件中的版本號必須是提交後的值**：交易內的 `@Version` 要到 flush 才遞增。在交易內直接讀版本組事件會拿到舊值，dashboard 的亂序判斷就會失準。同一張工單的事件版本嚴格遞增；Jev 寫入不遞增版本，也不發事件（9.6）。
- **`tickets.created_at` 是 SLA 的計算基準**：由建單服務指定，和 due time 用同一個時間點。不改用 `@CreatedDate`，否則會被覆寫成另一個時間點。只有 `updated_at` 改由 JPA Auditing 維護（第 10 節）。
- **種子資料不經過 API**：`data.sql` 插入的文章不會觸發索引，靠啟動時的補索引寫入向量庫（5.1）。
- **Chroma 預設距離是 L2**：collection 必須以 cosine 建立，相關度門檻 0.4 才有意義。Spring AI 建立 collection 時會帶 `hnsw:space` 設定，實作時須確認實際值。
- **不可見的欄位要「不出現」，不是回 null**：`EMPLOYEE` 的工單回應不出現 Jev 的五個欄位。對 `ENGINEER`、`ADMIN` 而言，Jev 欄位為 null 表示「未判斷」（6.3）。
- **NULL 排序**：依分數排序時，不論升降冪，NULL 一律排最後。
  - 測試用 H2，正式環境用 MySQL：H2 支援 `NULLS LAST`，MySQL 沒有這個語法。不能依賴 `NULLS LAST`，否則 H2 上通過的測試證明不了 MySQL 的行為。
  - 改用可攜的寫法：先依「欄位是否為 NULL」排序（例如 `CASE WHEN 欄位 IS NULL THEN 1 ELSE 0 END`），再依欄位本身排序。這樣兩種資料庫產生的 SQL 相同，以 H2 測試證明即可（2026-12-07 定案）。
- **新的 Keycloak client 與角色**：已匯入 realm 的環境不會自動套用，須依 README 手動新增（4.1）。
- **新的資料庫與帳號**：`mysql-data` Volume 已存在時 init-db 不會重跑，`dashboard_db` 須依 README 手動建立（2.1）。
- **新的環境變數**：
  - `.env.example` 受權限設定限制，agent 無法讀取與修改。新增的變數由使用者手動加入假值，總管在回報中列出要加的行。
  - docker-compose 對必填密碼使用 `:?`，任何一個缺值，整個 compose 都無法啟動。
  - `OPENAI_API_KEY`、`JEV_API_KEY` 不是必填；缺值時服務照常啟動，AI 功能降級（第 10 節）。
- **佇列由消費端宣告**：消費端上線前發布的事件會被 RabbitMQ 丟棄。`ticket.created` 在 Jev (b) 之前、`ticket.closed` 在 RAG (d) 之前都是如此（9.6）。
- **消費端要忽略未知欄位**：事件新增欄位時（例如狀態轉移事件加上快照），既有消費者不能因此把訊息當成毒訊息（9.6）。

## 7. 待確認 / 待驗證事項

- [x] Jev 的 API 金鑰取得與實際可用性，需要實測確認：2026-12-10 已實測（見 5.3）
- [ ] 在工單資料上的分派準確率與延遲，需自行量測記錄
- [x] RabbitMQ 消費失敗處理策略：已定案（2026-12-02）重試 3 次後進死信佇列，已於 notification-service 實作（見 docs/log.md 2026-12-02 紀錄 #24）
- [x] 工作日曆計算：已定案（2026-11-30）以 `java.time` 手刻，跳過週末；年度休假日與補班日以設定檔維護，臨時停班以 `work_closures` 表與管理 API 登記（見 3.3）
- [x] 重開工單是否重算 SLA：已定案（2026-11-29）不重算，再次 Resolved 時重新判定（見 3.2、6.1）
- [x] 停表分鐘（`paused_minutes`）：已定案（2026-11-30）以工作時間分鐘換算，與解決時限基準一致（見 3.3、8.1）
- [ ] 休假日與補班日清單的實際日期（如 2027 年行事曆）須依人事行政總處公告填入，並由維護者確認
- [x] Keycloak 的儲存位置：已定案（2026-11-29）為與 MySQL 共用實例，另建 `keycloak_db` 與專屬資料庫帳號 `keycloak`；業務服務帳號 `app` 不授權此庫，`keycloak_db` 的資料表由 Keycloak 自行建立與管理
- [x] 第三方登入：已定案（2026-11-29）GitHub 與 Google 兩者皆做
- [ ] 需使用者自行建立 GitHub OAuth App 與 Google OAuth 用戶端，取得各自的 Client ID 與 Secret（【人工】）
- [x] 角色清單與各角色權限對照：已定案（2026-11-30）為 `EMPLOYEE`、`ENGINEER`、`ADMIN` 三角色（見 4.1）
- [x] Jev 打分的準確率，以及 `Score` 題型的實際請求與回應格式：2026-12-10 已實測（見 5.2、5.3）
- [x] 規則式分派時組別內沒有工程師的補分派：已定案（2026-12-02）於 ticket-service 啟動時掃描 OPEN 工單補分派（見 3.4）
- [x] 5.2 與 6.3 對 Jev 是否重新選組的描述不一致：已定案（2026-12-04）Jev 不參與選組，只做例外標記（主管介入、資安事件）、打分與問答把關，門檻 0.7，經 RabbitMQ 非同步觸發與寫回（見 3.4、5.2、5.4、6.3）
- [x] Jev `noul` 題型的實際請求與回應格式、請求逾時秒數：2026-12-10 已實測，格式見 5.2，逾時維持 10 秒與 5 秒（問答把關的延遲未另外量測）
- [x] Chroma 1.5.9 與 Spring AI 1.0.0 的相容性：2026-12-08 已實測，原生 Chroma 向量庫不相容（upsert 與刪除路徑、距離為 L2），改採自寫 `VectorStore` 呼叫 v2 REST，結果見 5.1「實作定案」
- [x] RAG 索引與檢索：已定案（2026-12-07）。搜尋 API 為 `POST /api/kb/search`，補索引為 `POST /api/kb/reindex`（限 ADMIN）加上啟動時補索引；刪除文章時索引刪除失敗，殘留向量於搜尋時濾掉（見 5.1）
- [x] RAG 問答：已定案（2026-12-07）請求與回應格式，相關度門檻 0.4、Top-K 4，rag-eval 時依實測調整（見 5.1）
- [x] 相似歷史工單檢索：已定案（2026-12-07）只收 CLOSED 工單，經 `ticket.closed` 事件送內容；EMPLOYEE 只搜文章（見 5.1、9.6）
- [x] 服務間驗證：已定案（2026-12-07）系統發起的呼叫用 Client Credentials，代使用者的呼叫轉傳 Token（見 4.1）
- [x] AI 分類接入建單：已定案（2026-12-07）在交易外同步呼叫，失敗或逾時退回請求的值（見 5.1）
- [x] dashboard-service 的讀取模型、事件與指標：已定案（2026-12-07）（見 8.4、9.5、9.6）
- [x] OpenAI 真實呼叫（分類、embedding、問答）的實測，需 `OPENAI_API_KEY`（【人工】；自動化測試一律用假伺服器）：2026-12-10 已實測（見 `docs/rag-eval.md` 與 docs/log.md #53）

## 8. ER 關聯圖

### 8.1 ticket-service（ticket_db）

```
tickets
├── id              BIGINT PK AUTO_INCREMENT
├── title           VARCHAR(255) NOT NULL
├── description     TEXT
├── category        VARCHAR(255)
├── priority        ENUM('P1','P2','P3') NOT NULL
├── status          ENUM('OPEN','ASSIGNED','PENDING','RESOLVED','CLOSED') NOT NULL
├── suggested_team  VARCHAR(255)          -- AI 建議的組別
├── assigned_team   VARCHAR(255)          -- 實際指派的組別
├── assignee_id     BIGINT NULL           -- 負責工程師 ID，對應 Token 的 engineer_id（見 4.1）
├── requester_id    VARCHAR(36) NOT NULL  -- 開單人，Keycloak 使用者 ID（Token 的 sub）
├── difficulty_score DECIMAL(3,2) NULL    -- Jev 打分：處理難度 1.00～5.00（見 5.3）
├── urgency_score   DECIMAL(3,2) NULL     -- Jev 打分：緊急程度 1.00～5.00
├── impact_score    DECIMAL(3,2) NULL     -- Jev 打分：影響範圍 1.00～5.00
├── needs_escalation  BOOLEAN NULL        -- Jev 標記：需要主管介入；NULL 表示未判斷（見 5.2）
├── security_incident BOOLEAN NULL        -- Jev 標記：疑似資安事件；NULL 表示未判斷
├── response_due_at DATETIME              -- 回應時限到期時間
├── resolution_due_at DATETIME            -- 解決時限到期時間
├── responded_at    DATETIME NULL         -- 實際回應時間（首次進入 Assigned）；NULL 表示尚未回應
├── resolved_at     DATETIME NULL         -- 實際解決時間（進入 Resolved）；NULL 表示尚未解決
├── paused_minutes  BIGINT NOT NULL DEFAULT 0 -- 累計停表分鐘數（來源見「SLA 欄位說明」）
├── response_breached  BOOLEAN            -- 回應是否逾期
├── resolution_breached BOOLEAN           -- 解決是否逾期
├── created_at      DATETIME NOT NULL     -- 建單時間，SLA 計算基準，由建單服務指定（不用 @CreatedDate，見 6.5）
├── updated_at      DATETIME              -- JPA Auditing（@LastModifiedDate，Asia/Taipei），見第 10 節
└── version         BIGINT                -- @Version 樂觀鎖

status_transitions                        -- 狀態轉移歷程
├── id              BIGINT PK AUTO_INCREMENT
├── ticket_id       BIGINT FK → tickets.id
├── from_status     ENUM NOT NULL
├── to_status       ENUM NOT NULL
├── changed_by      VARCHAR(255) NOT NULL  -- 操作者（工程師帳號或 SYSTEM）
├── changed_at      DATETIME NOT NULL
└── reason          VARCHAR(255)

pause_histories                           -- 停表歷程
├── id              BIGINT PK AUTO_INCREMENT
├── ticket_id       BIGINT FK → tickets.id
├── entered_at      DATETIME NOT NULL     -- 進入 Pending 的時間
├── exited_at       DATETIME NULL         -- NULL 表示目前仍在 Pending
└── reason          VARCHAR(255)

work_closures                             -- 臨時停班（颱風假等），見 3.3
├── id              BIGINT PK AUTO_INCREMENT
├── starts_at       DATETIME NOT NULL     -- 停班開始（Asia/Taipei）
├── ends_at         DATETIME NOT NULL     -- 停班結束，須晚於 starts_at
├── reason          VARCHAR(255) NOT NULL -- 例：颱風停班
├── created_by      VARCHAR(255) NOT NULL -- 登記者
├── created_at      DATETIME NOT NULL
├── cancelled_by    VARCHAR(255) NULL     -- 取消者
└── cancelled_at    DATETIME NULL         -- NULL 表示有效；誤登時改為取消，不刪除資料
```

**關聯：**
- `tickets` 1 ←→ N `status_transitions`（一張工單有多筆狀態轉移紀錄）
- `tickets` 1 ←→ N `pause_histories`（一張工單可多次進出 Pending）
- `work_closures` 與工單無外鍵關聯，是全系統共用的日曆資料

**SLA 欄位說明：**
- `paused_minutes` 是由 `pause_histories` 衍生的累計值，不是獨立輸入。每當一筆暫停紀錄寫入 `exited_at`（離開 Pending）時，在同一個交易中累加該段 `entered_at` 到 `exited_at` 之間的工作時間分鐘（見 3.3）。仍在 Pending（`exited_at` 為 NULL）的那一段尚未計入，因此 Pending 期間 `paused_minutes` 不變。例：週五 17:00 進入、下週一 10:00 離開，累加 120 分鐘。
- `pause_histories` 是事實來源；`paused_minutes` 與已結束的暫停紀錄以當下日曆換算的總和應一致。進入 Resolved 時，以當下日曆依 `pause_histories` 重算並寫回 `paused_minutes`，使補登的停班日也反映在停表分鐘；除此之外兩者不一致視為資料錯誤。
- `responded_at`：工單首次由 Open 進入 Assigned 時寫入，之後不再更新（轉派不改變、不重算）。
- `resolved_at`：進入 Resolved 時寫入。重開（Resolved → Assigned）時與 `resolution_breached` 一併清空，再次進入 Resolved 時重新寫入（見 3.2）。
- 逾期判定（對應 3.3，於事件發生時以當下日曆計算，不直接比對 due time）：
  - `response_breached`：進入 Assigned 寫入 `responded_at` 時判定。P1、P2 為 `created_at` 到 `responded_at` 的日曆分鐘超過回應時限；P3 為兩者之間的工作時間分鐘超過 540。
  - `resolution_breached`：進入 Resolved 寫入 `resolved_at` 時判定，為 `created_at` 到 `resolved_at` 的工作時間分鐘，扣除 `paused_minutes` 後超過解決時限（P1 240、P2 540、P3 2700）。
- `response_due_at`、`resolution_due_at`：建單時依當時的日曆計算的預估到期時間，供顯示與查詢，不作為逾期判定依據；日曆變更後不回頭更新。

**Jev 欄位說明：** `difficulty_score`、`urgency_score`、`impact_score`、`needs_escalation`、`security_incident` 只由 Jev 判斷結果訊息寫入（見 5.2 寫入規則），不經 API 由使用者修改，建單時一律為 `NULL`。寫入以單一 UPDATE 執行，不遞增 `version`，也不更新 `updated_at`（2026-12-04 已實作）。

**分類欄位說明（2026-12-07 補記）：** `category`、`priority`、`suggested_team` 在 AI 分類成功時取自 AI 結果，失敗時取自建單請求，此時 `suggested_team` 為 NULL（5.1）。`suggested_team` 只供顯示；實際組別依 3.4 由 `category` 決定，寫在 `assigned_team`。

### 8.2 kb-service（kb_db）

```
articles
├── id              BIGINT PK AUTO_INCREMENT
├── title           VARCHAR(255) NOT NULL
├── content         TEXT NOT NULL
├── category        VARCHAR(255)
├── created_at      DATETIME NOT NULL     -- JPA Auditing（@CreatedDate，Asia/Taipei），見第 10 節
└── updated_at      DATETIME              -- JPA Auditing（@LastModifiedDate，Asia/Taipei）
```

- 文章的向量索引不在資料庫，存在 Chroma（8.5）。

### 8.3 notification-service（notification_db，2026-12-02 實作，2026-12-07 補記）

```
notification_histories                    -- 每則狀態轉移事件一筆通知紀錄
├── id              BIGINT PK AUTO_INCREMENT
├── event_id        VARCHAR(36) NOT NULL UNIQUE -- 事件 id，冪等用：重複收到同一事件不重複通知
├── ticket_id       BIGINT NOT NULL       -- 只存 id，不對 ticket_db 建外鍵
├── from_status     VARCHAR(20) NOT NULL
├── to_status       VARCHAR(20) NOT NULL
├── changed_by      VARCHAR(255) NOT NULL
├── changed_at      DATETIME NOT NULL
├── request_id      VARCHAR(64)
├── content         VARCHAR(500) NOT NULL -- 通知文字
└── created_at      DATETIME NOT NULL
```

### 8.4 dashboard-service（dashboard_db，2026-12-07 定案）

```
ticket_sla_views                          -- CQRS 讀取模型，每張工單一筆，由事件快照覆寫
├── ticket_id       BIGINT PK             -- 工單 id，不對 ticket_db 建外鍵
├── priority        VARCHAR(2) NOT NULL   -- P1～P3
├── status          VARCHAR(20) NOT NULL
├── assigned_team   VARCHAR(255) NULL
├── assignee_id     BIGINT NULL
├── created_at      DATETIME NOT NULL     -- 工單建立時間（Asia/Taipei），統計期間依此篩選
├── responded_at    DATETIME NULL
├── resolved_at     DATETIME NULL         -- 重開時隨快照清空
├── response_breached   BOOLEAN NULL
├── resolution_breached BOOLEAN NULL
├── ticket_version  BIGINT NOT NULL       -- 快照時的工單版本，用來丟棄舊事件
└── synced_at       DATETIME NOT NULL     -- 最後一次以事件更新這一筆的時間
```

- **寫入規則**：
  - 收到事件時，`ticket.version` 小於或等於已存的 `ticket_version` 就丟棄並記 INFO；比較新的版本，或還沒有這張工單，就以快照覆寫整筆。重複事件因版本相同而被丟棄，因此是冪等的。
  - 漏掉的事件由同一張工單的下一則事件補正。
- **索引**：`created_at`、`assignee_id`。
- **資料庫帳號**：`dashboard` 只授權 `dashboard_db`，密碼走環境變數 `DASHBOARD_DB_PASSWORD`（2.1）。
- **已知限制**：
  - dashboard-service 上線前已存在、之後不再變動的工單不會出現在讀取模型。
  - 事件發布失敗且之後沒有新事件的工單，會停在舊狀態。
  - 統計為最終一致。

### 8.5 Chroma（向量庫，2026-12-07 定案）

- 單一 collection `smart_ticket_kb`（cosine），存放文章與已結案工單的段落與向量。id 規則、metadata 與同步方式見 5.1。
- 持久化於 `chroma-data` Volume。可由 `POST /api/kb/reindex` 依 kb_db 重建文章部分。工單部分只能由事件重建，沒有補收機制。

## 9. API 端點草案

### 9.1 ticket-service（port 8081）

| Method | Path | 說明 |
|---|---|---|
| GET | `/actuator/health` | 健康檢查 |
| POST | `/api/tickets` | 建立工單（觸發 AI 分類 + 自動分派） |
| GET | `/api/tickets` | 查詢工單清單（分頁、排序、篩選） |
| GET | `/api/tickets/{id}` | 查詢單一工單詳情 |
| PUT | `/api/tickets/{id}/transition` | 狀態轉移（body 帶 toStatus、reason） |
| PUT | `/api/tickets/{id}/assign` | 轉派到另一組（body 帶 team、reason；2026-12-03 實作） |
| GET | `/api/tickets/{id}/transitions` | 查詢該工單的狀態轉移歷程 |
| GET | `/api/tickets/{id}/pauses` | 查詢該工單的停表歷程 |
| POST | `/api/work-closures` | 登記臨時停班（body 帶 startsAt、endsAt、reason） |
| GET | `/api/work-closures` | 查詢臨時停班（可依期間篩選，預設不含已取消） |
| POST | `/api/work-closures/{id}/cancel` | 取消誤登的臨時停班（寫入取消者與時間，不刪除） |

**權限：** 各端點依 4.1「角色與權限對照」。工單清單可依 5.3 的三個分數排序，沒有分數的排最後；回應只對 `ENGINEER`、`ADMIN` 提供分數，`EMPLOYEE` 也不能依分數排序。

**Jev 標記：** 工單清單與詳情只對 `ENGINEER`、`ADMIN` 提供 `needsEscalation`、`securityIncident`（值為 `true`、`false` 或 `null`）；清單可依這兩個標記篩選（`true` 只篩出已判定為是的工單），`EMPLOYEE` 不能依標記篩選。不新增端點；Jev 結果經 RabbitMQ 寫入，不提供寫入 API（見 5.2）。

**臨時停班 API 的權限：** 只限管理者角色（`ADMIN`）。`created_by`、`cancelled_by` 依 9.3 的操作者規則記錄；排在 Keycloak 整合與角色權限之後實作。

**已實作端點的細節（2026-12-07 補記）：**
- 建單 body：
  - `title`：必填，≤255。
  - `description`：選填，≤5000。
  - `priority`：必填，`P1`～`P3`；AI 分類失敗時採用（5.1）。
  - `category`：選填，≤255；AI 分類失敗時採用。
  - 成功回 201。
- 建單、狀態轉移、轉派的回應維持現有欄位：`id`、`title`、`description`、`category`、`priority`、`status`、`assignedTeam`、`assigneeId`、`createdAt`、`updatedAt`。完整欄位用下方的查詢 API 取得。
- 轉派（`PUT /{id}/assign`）：
  - body：`team` 必填（≤255，須為已設定的組別，否則回 400 `VALIDATION_FAILED`）、`reason` 選填（≤255）。
  - 只限 Assigned、Pending，且須轉到不同的組別，否則回 409 `REASSIGNMENT_NOT_ALLOWED`。目標組別沒有工程師時回 409 `NO_ASSIGNEE_AVAILABLE`。
  - 寫一筆 from 與 to 相同的狀態轉移歷程，記錄轉派原因。
  - 提交後發布 `ticket.reassigned`（9.6）。2026-12-07 定案；原本不發布事件，由 dashboard-service 任務補上。

**工單查詢 API（2026-12-07 定案）：**
- **權限**：依 4.1。
  - `EMPLOYEE` 與沒有業務角色的 Token 只能查自己開的工單：清單只回自己的；查別人的詳情或歷程回 403 `FORBIDDEN`，訊息不透露工單狀態、開單人或負責人（同 4.1）。
  - 已知限制：工單不存在回 404、別人的工單回 403，因此可分辨工單是否存在，與狀態轉移 API 相同。
  - Token 帶兩個以上業務角色時回 403，此檢查在查詢資料之前。
- **回應欄位**（清單項目與詳情相同）：
  - 所有角色：`id`、`title`、`description`、`category`、`priority`、`status`、`suggestedTeam`、`assignedTeam`、`assigneeId`、`requesterId`、`createdAt`、`updatedAt`。
  - SLA 欄位（所有角色）：`responseDueAt`、`resolutionDueAt`、`respondedAt`、`resolvedAt`、`pausedMinutes`、`responseBreached`、`resolutionBreached`。
  - 只對 `ENGINEER`、`ADMIN`：`needsEscalation`、`securityIncident`、`difficultyScore`、`urgencyScore`、`impactScore`。`EMPLOYEE` 的回應不出現這五個欄位，不是回 null（6.5）。
  - 不提供 `version`。時間欄位格式同現有回應（Asia/Taipei 當地時間）。
- **`GET /api/tickets`**：
  - 分頁：同文章清單（9.2）。`page` 從 0 起算，`size` 預設 20、最多 100，回應為 `{content, page, size, totalElements, totalPages}`。同一參數出現多次或值不合法時回 400 `VALIDATION_FAILED`。
  - 篩選，所有角色可用：`status`、`priority`、`assignedTeam`、`assigneeId`。
  - 篩選，限 `ENGINEER`、`ADMIN`：`needsEscalation`、`securityIncident`（`true` 或 `false`；`false` 不含 NULL）。
  - 排序 `sort=欄位[,asc|desc]`：
    - 所有角色可用：`createdAt`、`updatedAt`、`priority`。
    - 限 `ENGINEER`、`ADMIN`：`difficultyScore`、`urgencyScore`、`impactScore`。不論升降冪，NULL 一律排最後（6.5）。
    - 方向：未帶 `sort` 時為 `createdAt,desc`；只寫欄位、不寫方向時為 asc（同臨時停班清單）。
    - 一律再以 `id` desc 作為第二排序。
  - `EMPLOYEE` 使用限定的篩選或排序時回 403 `FORBIDDEN`。
  - 清單的檢查順序：
    1. 多個業務角色：403。
    2. `EMPLOYEE` 帶了限定的參數：403。只看參數名稱；排序看 `sort` 的欄位名稱。
    3. 參數值不合法：400 `VALIDATION_FAILED`。

    權限檢查先於解析請求內容，同現有慣例。
- **`GET /api/tickets/{id}`**：回應單一工單（欄位如上）；找不到回 404 `TICKET_NOT_FOUND`。
- **`GET /api/tickets/{id}/transitions`**：
  - 回應陣列，依 `changedAt` 由舊到新，同時間再依 `id`。
  - 欄位：`id`、`fromStatus`、`toStatus`、`changedBy`、`changedAt`、`reason`。不分頁。
- **`GET /api/tickets/{id}/pauses`**：
  - 回應陣列，依 `enteredAt` 由舊到新。
  - 欄位：`id`、`enteredAt`、`exitedAt`（仍在 Pending 時為 null）、`reason`。不分頁。
- **檢查順序**：
  1. 多個業務角色：403。
  2. 找不到工單：404。
  3. 不是自己的工單：403。

  與狀態轉移 API 相同（4.1）。

### 9.2 kb-service（port 8082）

| Method | Path | 說明 |
|---|---|---|
| GET | `/actuator/health` | 健康檢查 |
| POST | `/api/articles` | 新增知識庫文章 |
| GET | `/api/articles` | 查詢文章清單（分頁、分類篩選） |
| GET | `/api/articles/{id}` | 查詢單一文章 |
| PUT | `/api/articles/{id}` | 更新文章 |
| DELETE | `/api/articles/{id}` | 刪除文章 |
| POST | `/api/kb/search` | 知識庫搜尋（向量檢索，依角色做 Metadata Filtering；見 5.1） |
| POST | `/api/kb/reindex` | 重建全部文章的向量索引（限 `ADMIN`；見 5.1） |

**權限：** 依 4.1「角色與權限對照」。

**文章 API 細節（2026-12-04 定案）：**
- 新增與更新的 body：`title`（必填、≤255）、`content`（必填、≤20000）、`category`（選填、≤255）；更新為整筆取代。
- 刪除成功回 204；查詢、更新、刪除不存在的文章回 404 `ARTICLE_NOT_FOUND`。
- 清單的分頁與排序沿用臨時停班清單的做法：`page` 從 0 起算，`size` 預設 20、最多 100，回應含總筆數與總頁數；不合法的查詢參數回 400 `VALIDATION_FAILED`；可用 `category` 篩選。

### 9.3 錯誤回應

格式為 `{code, message}`；欄位驗證錯誤另附各欄位的錯誤訊息。

| 情況 | HTTP | code |
|---|---|---|
| 非法狀態轉移 | 409 | `INVALID_STATUS_TRANSITION` |
| 超過重開期限 | 409 | `REOPEN_WINDOW_EXPIRED` |
| 併發衝突（同一張工單同時被轉移，含資料庫以鎖衝突或 deadlock 呈現的情況）；本次轉移整筆回滾，用戶端重新讀取工單後再試 | 409 | `CONCURRENT_MODIFICATION` |
| 找不到工單 | 404 | `TICKET_NOT_FOUND` |
| 找不到臨時停班紀錄 | 404 | `WORK_CLOSURE_NOT_FOUND` |
| 找不到知識庫文章 | 404 | `ARTICLE_NOT_FOUND` |
| 臨時停班已取消，不可再取消 | 409 | `WORK_CLOSURE_ALREADY_CANCELLED` |
| 轉派不允許（狀態不是 Assigned、Pending，或目標與目前組別相同）（2026-12-03 實作） | 409 | `REASSIGNMENT_NOT_ALLOWED` |
| 轉派的目標組別沒有工程師（2026-12-03 實作） | 409 | `NO_ASSIGNEE_AVAILABLE` |
| 模型呼叫失敗或逾時，且未執行任何操作（ai-assist-service；2026-12-03 實作） | 503 | `AI_UNAVAILABLE` |
| 呼叫 ticket-service 結果不明，例如逾時、連不上、5xx（ai-assist-service chat 回應的 `action.code`，不是 HTTP 錯誤；2026-12-03 實作） | — | `TICKET_SERVICE_UNAVAILABLE` |
| 模型給的轉派參數不合法，未呼叫 ticket-service（ai-assist-service chat 回應的 `action.code`，不是 HTTP 錯誤；2026-12-03 實作） | — | `INVALID_ARGUMENT` |
| 呼叫 kb-service 搜尋逾時、連不上或回 5xx（ai-assist-service 問答） | 503 | `KB_SERVICE_UNAVAILABLE` |
| embedding 或 Chroma 不可用（kb-service 搜尋） | 503 | `KB_SEARCH_UNAVAILABLE` |
| 請求內容不合法 | 400 | `VALIDATION_FAILED` |
| 未帶 Token 或 Token 無效 | 401 | `UNAUTHORIZED` |
| 權限不足（含存取他人的工單、經 API 執行 Open → Assigned、`EMPLOYEE` 使用限定的查詢參數、非 `SERVICE` 呼叫 `/internal/**`） | 403 | `FORBIDDEN` |

- 各服務只定義自己會回的錯誤碼，名稱與意義依本表，不另取別名（2026-12-07 定案）。

**操作者：** request body 不提供操作者欄位。Keycloak 整合後，經 API 的操作記錄 Token 的 `preferred_username`；系統動作記 `SYSTEM`。整合前的過渡作法為固定寫 `UNAUTHENTICATED`。3.2「誰能轉出」的權限檢查在 Keycloak 整合與角色權限時實作。

### 9.4 ai-assist-service（port 8084，2026-12-07 整理）

| Method | Path | 說明 | 權限 |
|---|---|---|---|
| GET | `/actuator/health` | 健康檢查 | 不需 Token |
| POST | `/api/assistant/chat` | 對話式操作（Function Calling，只有 `assignTicket`；2026-12-03 實作，見 5.1） | 一個業務角色（2026-12-07 定案收緊，見 4.1） |
| POST | `/api/assistant/ask` | RAG 問答（見 5.1「RAG 問答」、5.4） | 一個業務角色；`useRag=false` 限 `ADMIN` |
| POST | `/internal/triage` | 工單分類，供 ticket-service 建單時呼叫（見 5.1「工單分類接入建單」） | 只限 `SERVICE`（4.1） |

- 錯誤格式同 9.3，錯誤日誌同 4.2。
- 呼叫其他服務的位址：
  - ticket-service：`ai.assistant.ticket-service-url`，環境變數 `TICKET_SERVICE_URL`，compose 內為 `http://ticket-service:8080`。
  - kb-service：`ai.rag.kb-service-url`，環境變數 `KB_SERVICE_URL`，預設 `http://localhost:8082`，compose 內為 `http://kb-service:8080`。
- 連接埠：本機直接執行時預設 8084（`AI_ASSIST_PORT`）。容器內比照其他服務，由 compose 設為 8080，再對應到主機 8084（2.1）。

### 9.5 dashboard-service（port 8085，2026-12-07 定案）

| Method | Path | 說明 |
|---|---|---|
| GET | `/actuator/health` | 健康檢查（不需 Token） |
| GET | `/api/dashboard/sla` | SLA 達成率 |
| GET | `/api/dashboard/engineer-load` | 工程師負載 |

- **權限**：只限 `ADMIN`。多個業務角色或非 `ADMIN` 回 403。
- **`GET /api/dashboard/sla?from=&to=`**：
  - 參數：
    - 依工單 `created_at` 篩選，`from` 含、`to` 不含；兩者皆選填，未帶表示不限。
    - 格式同臨時停班查詢的時間參數。`from` 不早於 `to` 時回 400 `VALIDATION_FAILED`。
  - 回應：`{from, to, priorities: [...], overall: {...}}`
    - `priorities` 依 P1、P2、P3 排列，每項為 `{priority, responseTotal, responseMet, responseRate, resolutionTotal, resolutionMet, resolutionRate}`。
    - `overall` 欄位相同，但不含 `priority`。
  - 計算：
    - 回應：分母為 `responded_at` 不為 NULL 的工單，分子為其中 `response_breached = false` 的工單。
    - 解決：分母為 `resolved_at` 不為 NULL 的工單，分子為其中 `resolution_breached = false` 的工單。
    - 重開的工單 `resolved_at` 會清空，所以不計入解決，等再次 Resolved 後重新計入（6.1）。
    - 比率為 0～1，四捨五入到小數 4 位；分母為 0 時為 `null`。
- **`GET /api/dashboard/engineer-load`**：
  - 回應：`{engineers: [{assigneeId, assignedCount, pendingCount, total}]}`
  - 只算 `status` 為 `ASSIGNED`、`PENDING` 的工單。
  - 依 `total` 由多到少排序，同數量時依 `assigneeId` 由小到大。
  - 沒有未結案工單的工程師不列出：dashboard-service 不讀 ticket-service 的工程師名單。
- **資料來源**：只讀 `dashboard_db`，不呼叫 ticket-service，也不讀 ticket_db（CQRS，見 4、8.4）。

### 9.6 RabbitMQ 事件與佇列總表（2026-12-07 整理）

- **共通規則**：
  - **拓撲**：exchange `ticket.events`（topic），死信 exchange `ticket.events.dlx`（direct）。發布端只宣告 exchange；各消費端宣告自己的佇列、綁定與死信佇列。
  - **命名**：佇列命名為 `<消費服務>.<事件>`；死信 routing key 為 `<佇列>.dead`，死信佇列為 `<佇列>.dlq`。
  - **訊息**：
    - JSON（camelCase），每則帶 `eventId`（UUID，同時設為 AMQP `messageId`）。
    - 有 request id 時帶 `X-Request-Id` header（4.2）。
    - 不在任何請求內執行的系統動作（例如 7 天自動結案、啟動補分派）沒有 request id：不帶此 header，事件中的 `requestId` 為 null。
    - 建單時的自動分派在建單請求內執行，有 request id。
    - 時間為 Asia/Taipei 當地時間。
    - 訊息不帶 Token 與密碼。
  - **發布**：ticket-service 的事件一律在交易提交後發布，發布失敗只記 ERROR，不影響業務交易（第 4 節）。
  - **消費**：
    - 失敗時重試 3 次（1s、2s、4s）後進死信佇列；毒訊息（無法解析、型別不符）直接進死信佇列（第 7 節）。
    - 消費端須忽略未知欄位：notification-service 的事件類別已設定忽略未知欄位。
  - **log**：只記事件 id、工單 id 與失敗類型，不記工單內容（4.2）。

| routing key | 發布端 | 觸發時機 | 消費端 → 佇列 |
|---|---|---|---|
| `ticket.status.changed` | ticket-service | 每次狀態轉移提交後，含系統動作（自動分派、啟動補分派、7 天自動結案） | notification-service → `notification.ticket-status-changed`；dashboard-service → `dashboard.ticket-events` |
| `ticket.reassigned` | ticket-service | 轉派提交後 | dashboard-service → `dashboard.ticket-events` |
| `ticket.created` | ticket-service | 建單提交後（5.2） | ai-assist-service → `ai-assist.ticket-created` |
| `ticket.jev.result` | ai-assist-service | Jev 判斷完成（5.2） | ticket-service → `ticket.jev-result` |
| `ticket.closed` | ticket-service | 轉為 CLOSED 提交後，含 7 天自動結案 | kb-service → `kb.ticket-closed` |

- **`ticket.status.changed`**：
  - 既有欄位：`eventId`、`ticketId`、`fromStatus`、`toStatus`、`changedBy`、`changedAt`、`requestId`。
  - 2026-12-07 新增 `ticket`：提交後的工單快照，欄位為 `priority`、`status`、`assignedTeam`、`assigneeId`、`createdAt`、`respondedAt`、`resolvedAt`、`responseBreached`、`resolutionBreached`、`version`。
  - `version` 必須是提交後的值（6.5）。快照不含 title、description。
- **`ticket.reassigned`**（2026-12-07 新增）：`eventId`、`ticketId`、`fromTeam`、`toTeam`、`changedBy`、`changedAt`、`requestId`，以及與上列相同的 `ticket` 快照。
- **`ticket.created`、`ticket.jev.result`**：欄位見 5.2。
- **`ticket.closed`**（2026-12-07 新增）：
  - 欄位：`eventId`、`ticketId`、`title`、`description`、`category`、`priority`、`resolution`、`closedAt`、`requestId`。
  - `resolution` 為最後一次轉為 RESOLVED 的轉移 `reason`，可為 null。
  - 7 天自動結案時 `requestId` 為 null。
- **dashboard-service 的佇列**：`dashboard.ticket-events` 同時綁定 `ticket.status.changed` 與 `ticket.reassigned`，寫入規則見 8.4。
  - 不消費 `ticket.created`：停在 Open 的工單不影響兩項指標，等指派後的狀態轉移事件才寫入。
- **漏事件的影響**：

  | 事件 | 漏掉時的影響 |
  |---|---|
  | `ticket.status.changed` | 漏通知（notification）；dashboard 由下一則事件補正 |
  | `ticket.created` | 該工單沒有 Jev 標記與分數 |
  | `ticket.closed` | 該工單不會進入相似工單檢索 |

  以上都不另做補送，列為已知限制。

## 10. 品質、文件與部署（2026-12-07 定案）

**允許新增的依賴：** 本文件未列出的依賴仍不得新增（CLAUDE.md）。版本由 Spring Boot 3.3.5 與 Spring AI 1.0.0 的 BOM 管理，另有註明者除外。

| 模組 | 依賴 | 用途 |
|---|---|---|
| ticket-service | `spring-boot-starter-oauth2-client` | 以 Client Credentials 取得 Token（4.1） |
| kb-service | `spring-ai-starter-vector-store-chroma`、`spring-ai-starter-model-openai`（只用 embedding） | 索引與檢索（5.1） |
| kb-service、ai-assist-service | `spring-boot-starter-amqp` | kb 消費 `ticket.closed`（5.1）；ai-assist 消費 `ticket.created`、發布 `ticket.jev.result`（5.2） |
| dashboard-service（新模組，加入根 pom 的 modules） | 比照 notification-service 的 pom：web、data-jpa、actuator、amqp、MySQL 驅動、lombok，測試用 H2；另加 `spring-boot-starter-validation`、`spring-boot-starter-oauth2-resource-server` | CQRS 查詢端（8.4、9.5） |
| ticket、kb、ai-assist、dashboard | `springdoc-openapi-starter-webmvc-ui` 2.6.x（版本寫在根 pom） | API 文件 |
| 根 pom | `jacoco-maven-plugin`（版本寫在根 pom） | 覆蓋率報告與門檻 |

- 測試用的本機假伺服器沿用現有做法：JDK 內建的 `com.sun.net.httpserver`。不新增 WireMock、Testcontainers 等測試依賴。

**API 文件（SpringDoc）：**
- 使用 `springdoc-openapi-starter-webmvc-ui` 2.6.x（對應 Spring Boot 3.3）。適用 ticket-service、kb-service、ai-assist-service、dashboard-service；notification-service 沒有業務 API，不加。
- 路徑：Swagger UI 為 `/swagger-ui.html`，OpenAPI 文件為 `/v3/api-docs`，都不需 Token（4.1）。其他端點的驗證不得因此放寬。
- 定義 Bearer JWT security scheme，可在 Swagger UI 貼上 Token 呼叫 API。
- 主要端點須寫摘要、說明、請求範例與可能的錯誤碼（9.3）。`/internal/**` 照列，並註明只限服務帳號。

**測試與覆蓋率（JaCoCo）：**
- 根 pom 設定 `jacoco-maven-plugin`。各模組在 `mvn -q test` 時產生報告，位於 `<模組>/target/site/jacoco/index.html`。
- 覆蓋率以行覆蓋率計，每個模組分別達標：m2（12/10）≥ 40%，m3（12/20）≥ 60%。
  - 門檻以 `jacoco:check` 綁在 `verify` 階段，以 `mvn -q verify` 檢查。
  - 門檻設定後，CLAUDE.md 的驗證指令改為 `mvn -q verify`（含測試與門檻；2026-12-07 定案）。
  - 只排除 `*Application` 啟動類別。
- 自動化測試不呼叫真實的外部 AI、Jev 與 Chroma，一律用假物件或本機假伺服器。需要金鑰的真實整合測試命名為 `*IT`，無金鑰時跳過（2026-12-04 已有先例）。
- 測試種類：Service 層用 Mockito，Controller 用 MockMvc，Repository 用 `@DataJpaTest`。

**JPA Auditing：**
- ticket-service、kb-service 啟用 `@EnableJpaAuditing`，以自訂的 `DateTimeProvider` 取 Asia/Taipei 當地時間。ticket-service 沿用既有的 `Clock`，測試可固定時間。
- kb-service：`articles.created_at`、`updated_at` 改用 `@CreatedDate`、`@LastModifiedDate`，取代 `@PrePersist`、`@PreUpdate`。同時修正原本使用 JVM 時區的問題（docs/log.md #29）。
- ticket-service：只有 `tickets.updated_at` 改用 `@LastModifiedDate`；`created_at` 維持由建單服務指定（6.5）。
- 不新增 `created_by` 等欄位；操作者已記在轉移歷程（9.3）。

**Docker Compose 與設定：**
- 每個服務一個 multi-stage Dockerfile（比照現有服務），compose 列出全部服務（2.1），`docker compose up -d` 一鍵啟動。
- 每個服務有 healthcheck（`/actuator/health`）與自己的 log Volume（4.2）。
- 啟動依賴：
  - 有資料庫的服務等 MySQL healthy。
  - kb-service 不等 Chroma：向量庫延後到第一次使用時才初始化（5.1）。
  - RabbitMQ：
    - 以消費事件為主要功能的 notification-service、dashboard-service 等 RabbitMQ healthy（比照 notification-service 現況）。
    - ticket-service、kb-service、ai-assist-service 不等，在背景重新連線，RabbitMQ 不可用時 HTTP API 照常運作。
  - 不等 Keycloak：啟動不需要連線。取得 Client Credentials Token 時才需要，失敗時依 5.1 退回。
- 環境變數：
  - 必填（缺值時 compose 無法啟動）：既有的資料庫、RabbitMQ、Keycloak 密碼；新增 `DASHBOARD_DB_PASSWORD`、`TICKET_SERVICE_CLIENT_SECRET`。
  - 選填：`OPENAI_API_KEY`、`OPENAI_CHAT_MODEL`、`JEV_API_KEY`。compose 的 ai-assist-service 以 `JEV_API_KEY: ${JEV_API_KEY:-}` 傳入（2026-12-09 定案，未設定時為空字串，服務照常啟動）。
    - 未設定時服務照常啟動，AI 功能依各自的降級規則處理（5.1、5.2）。
    - Spring AI 要求 api-key 非空，設定檔的預設值用不具意義的佔位字串（例如 `not-configured`），呼叫時才失敗。不得放真實金鑰。
  - `.env.example` 只放變數名稱與假值，新增的變數由使用者手動加入（6.5）。
- README 須列出：
  - 架構圖、啟動步驟。
  - 環境變數表、服務與連接埠表（2.1）、API 清單（第 9 節）。
  - 既有 Volume 的手動步驟：建立 `dashboard_db` 與帳號、在 Keycloak 新增 client `ticket-service` 與角色 `SERVICE`。

**交付文件（m3）：**
- `docs/rag-eval.md`：
  - 至少 5 組問答，比較有無 RAG（以 `useRag=false` 取得無 RAG 的回答）。
  - 記錄 chunk size、Top-K、相關度門檻的調整與結果；調整後的值回寫本文件 5.1。
- 架構文件 v2：在本文件新增「實作心得與踩雷」「資料一致性策略」「已知弱點與改進方向」三節（2026-12-10 已新增為第 11、12、13 節）。
- Swagger UI 截圖放在 `docs/images/`。README 附 JaCoCo 覆蓋率摘要。
- Compose 驗收紀錄：
  - 目標：在新的資料 Volume 上一鍵啟動，記錄各服務 healthy、主流程可走通，寫在 docs/log.md。
  - 做法：
    - 先停止既有專案（`docker compose stop`，或不加 `-v` 的 `docker compose down`），避免主機連接埠衝突。
    - 再以不同的 compose project 名稱啟動。
    - 不刪除既有 Volume（CLAUDE.md 禁止事項）。
  - 限制：
    - 資料 Volume（MySQL、RabbitMQ、Chroma）會是新的。
    - log Volume 的名稱固定，會沿用既有的。

## 11. 實作心得與踩雷（2026-12-10）

> 整理自 docs/log.md 的實作與審查紀錄，只收已發生的事。與第 6 節互補：第 6 節是實作前預判的盲點，本節是實作後真正遇到的狀況。推論或未實測的項目都有標註。

### 11.1 建置與測試環境

- **JDK 版本**：本機預設 JDK 25 與 Lombok 1.18.34 不相容，Mockito 也會出現 `Cannot mock this class`。專案目標是 Java 17，建置與測試須指定 JDK 17 的 `JAVA_HOME`。
- **`target/` 內的過期錯誤樁**：`ticket-service/target/` 曾有 51 個「Unresolved compilation problems」的 `.class`（ECJ 風格），時間早於原始碼，Maven 增量編譯因此不重編它們。處理方式是只對 39 個原始碼檔 `touch`，讓 Maven 重編；來源未確認，最可能是 IDE 的增量編譯寫入 `target/`。
- **測試 JVM 崩潰一次**：2026-12-10 一次完整 `mvn -q verify` 在 dashboard-service 的 surefire 崩潰（`EXCEPTION_ACCESS_VIOLATION`，位置在 JDK 內部的 `LambdaForm.compileToBytecode()`，Temurin 17.0.21.1），不是測試或門檻失敗。單獨重跑該模組與完整重跑都通過。
- **舊報告會混進統計**：`target/surefire-reports` 內先前單獨執行的 `TicketTriageServiceOpenAiIT` 舊報告（3 個 skipped）曾被誤算成本次 `verify` 的結果，紀錄因此更正兩次。統計一律以本次執行產生的報告為準。
- **專案路徑含非 ASCII 字元會讓 JaCoCo 靜默失效**：專案放在 `里程碑1` 資料夾下，`prepare-agent` 產生的 destfile 路徑在 forked JVM 內亂碼，agent 寫不出 exec 檔，report 與 check 都被略過，`mvn verify` 卻仍 exit 0，門檻等於沒生效。修正是把 exec 檔改寫到 `${user.home}/.jacoco-exec/<模組>.exec` 並設 `append=false`；報告仍在各模組的 `target/site/jacoco/`。副作用見 13.5。
- **`mvn -q` 會濾掉 JaCoCo 的警告**：門檻失敗時只看得到 `Coverage checks have not been met`，要看 `Rule violated` 原文須不加 `-q` 對該模組重跑。
- **覆蓋率只證明程式跑過**：關鍵斷言另以手動變異驗證確認，例如 Jev (c) 的 13 項變異（`>=` 改 `>`、500 字改 499 或 501 等）每項都有測試失敗；把 `jacoco:check` 暫改為 0.90 確認會擋下建置，再改回 0.60。
- **逾時測試在高負載下會誤判**：`ai.jev.ask-timeout` 的測試值由 1 秒改為 3 秒；`ModelFailureLogTest` 有兩次穩定性修正。
- **測試範圍的邊界**：自動化測試只用 H2 與本機假伺服器，不涵蓋真實 MySQL、RabbitMQ、Chroma、Keycloak、OpenAI 與 Jev（第 10 節）。這些行為只能靠【人工】的 Compose 驗收與實測。

### 11.2 容器與基礎設施

- **RabbitMQ healthcheck 會弄壞節點**：healthcheck 以 root 執行 CLI，若搶在節點之前建立 `.erlang.cookie`，節點會崩潰（已實測重現）。改為等節點自己建好 cookie 才呼叫 CLI。
- **映像檔沒有 curl**：RabbitMQ、Chroma、Keycloak 的映像檔都沒有 curl，Chroma 與 Keycloak 的 healthcheck 改用 bash 的 `/dev/tcp`。
- **Keycloak 第一次啟動很慢**：首次連真實 MySQL 建表實測 297 秒才 ready，原本 180 秒的 `start_period` 會在約 280 秒時被誤判為 unhealthy，改為 600 秒。
- **既有 Volume 不會套用新設定**：`mysql-data` 已存在時 `init-db/` 不重跑，新資料庫與帳號須手動建立；Keycloak realm 只在不存在時匯入，新的 client 與角色須手動新增（6.5）。這是每次新增服務都要處理的部署成本，README 第 9 章集中說明。
- **compose 沒有 restart 政策**：`docker compose restart` 不會等 mysql healthy，ticket-service、kb-service、keycloak 可能比 mysql 先啟動；輸掉時序的容器會停在 Exited。這個問題從骨架階段就存在，尚未定案處理方式（見 13.3）。

### 11.3 身分驗證與 Keycloak

- **realm 設定檔的 mapper 類型寫錯**：初稿的角色 mapper 類型 `hardcoded-realm-role-idp-mapper` 不存在，第三方登入時發生 NullPointerException，正確類型為 `oidc-hardcoded-role-idp-mapper`。是以一次性 Keycloak 容器實際登入才發現，只看匯入成功發現不了。
- **審查發現的三個安全缺口**：ID Token 能通過 API 驗證，改為只接受 `typ=Bearer`；realm 內建的 `admin-cli` 能以帳號密碼換 Token，已關閉（這兩項在修改前都實測確認過）；Keycloak 8080 埠原本對所有網卡開放，改為只綁 `127.0.0.1`。
- **JWK 取不到時是 500**：Keycloak 停止時，帶 Token 的請求回 500 與 Spring 預設格式，並寫一筆 `ERROR`。不是 Token 的問題，9.3 也沒有對應的錯誤碼（見 13.4）。

### 11.4 狀態機與 SLA

- **併發轉移在 MySQL 上可能是 deadlock，不是樂觀鎖例外**：以本機 MySQL 8.0.46 手動實測，兩個交易都先插入有外鍵的子表、再更新父表時，一方會得到 deadlock（1213）。因此對映 `OptimisticLockingFailureException` 與 `PessimisticLockingFailureException`（含鎖逾時與 deadlock）都回 409 `CONCURRENT_MODIFICATION`，不自動重試。測試分兩部分：H2 上固定交錯順序，比對工單、轉移歷程、停表歷程確認失敗方整筆回滾；另以合成的 `SQLException` 驗證 MySQL 錯誤碼的對映。沒有透過應用程式對真實 MySQL 做端到端併發測試。
- **Pending 直接到 Resolved 的停表漏算**：審查發現，最後一段停表的 `exited_at` 還是 NULL，不會被扣除，`resolution_breached` 可能誤判為逾期並寫入資料庫。改為在同一個交易內先結束停表段，再重算 `paused_minutes`。
- **停表資料不一致時拒絕轉移**：離開 Pending 的工單沒有未結束的停表紀錄，或非 Pending 的工單在進入 Pending、Resolved 時卻殘留未結束的紀錄，就拒絕轉移並回滾，不補建資料、不新增錯誤碼（8.1）。其他轉移（Open → Assigned、重開、Resolved → Closed）不檢查殘留紀錄。
- **行事曆設定矛盾時啟動失敗**：同一天同時是休假日與補班日，或補班日不是週末，ticket-service 啟動失敗。選擇快速失敗，避免悄悄算錯。3.3 沒寫這種情況，這是實作時的決定。
- **事件的版本號要取提交後的值**：交易內的 `@Version` 要到 flush 才遞增，交易內組事件會拿到舊值（6.5）。
- **H2 與 MySQL 的排序語法不同**：`NULLS LAST` 只有 H2 支援，改用 `CASE WHEN 欄位 IS NULL ...` 的可攜寫法（6.5）。
- **`datetime` 精度**：`ddl-auto: update` 在 MySQL 產生 `datetime(6)`，8.x 的 ER 寫 `DATETIME`；Boolean 欄位在 MySQL 建成 `bit(1)`。Entity 的時間欄位與臨時停班登記的時間都先截到微秒（資料庫保存精度）再判斷先後。2026-11-30 記錄 SLA 寫入時只在 H2 測過，MySQL 的精度是推論；2026-12-01 曾在臨時的真實 MySQL 環境跑過成功的狀態轉移，但沒有逐欄核對 SLA 欄位。

### 11.5 HTTP 層與日誌

- **框架預設行為會繞過業務規則**：非 `ADMIN` 送 multipart 請求會得到 500 或 413，不是先回 403，ticket-service 已關閉 multipart（`spring.servlet.multipart.enabled: false`）；`Accept` 不接受 JSON 時，`/error` 的二次例外曾蓋掉原始例外，造成業務錯誤回 500，且 log 記錯原因，已修正。日後新增上傳端點須重新處理檢查順序。
- **日誌需求是逐步長出來的**：一開始只記錯誤碼與 HTTP 狀態，達不到「只憑 request id 就能查到並看懂」的目標，也沒涵蓋框架處理的錯誤與容器重建後的查詢。最後的規格是每個 400 以上的回應記方法、路徑、狀態、錯誤碼、原因，再加上分層保存與查詢腳本（4.2）。
- **框架與 Hibernate 自己的 log 可能夾帶輸入值**：例如欄位過長的錯誤會印出該值。處理方式是關閉 `SqlExceptionHelper`，代價是資料庫造成的錯誤看不出是哪個欄位或約束。
- **錯誤 log 的設計取捨**：`JevAssessmentService` 把任何 `RuntimeException` 吞成 `CALL_ERROR`，log 不留例外類型，因為 4.2、5.2 限定降級事件只含 id、題目與失敗類型；代價是程式錯誤可能被誤判為呼叫錯誤，目前保留（13.5）。

### 11.6 AI 與 RAG

- **Spring AI 1.0.0 的 Chroma 向量庫與 Chroma 1.5.9 不相容**：upsert 與依條件刪除的路徑以 collection 名稱代替 UUID，Chroma 回 400；建立 collection 只給名稱時距離是 L2，不是 cosine。升到 Spring AI 1.0.3 也沒有解決，因此自寫 `VectorStore` 呼叫 Chroma v2 REST（5.1「實作定案」）。這項是在暫時容器上實測才確定的。
- **Spring AI 啟動時就會連 Chroma**：總管（AI 派工的主 session）曾把 kb-service 寫成「compose 中等 Chroma healthy」，與「啟動不依賴 Chroma」的定案不符，審查指出後更正為向量庫延後到第一次使用時才初始化（5.1）。
- **金鑰預設為空字串會讓服務起不來（依 Spring AI 的要求推定，未實測空字串是否真的啟動失敗）**：Spring AI 要求 api-key 非空，測試能跑只是因為設了假金鑰。因此改用不具意義的佔位預設值，呼叫時才失敗（第 10 節）；測試只驗證了改用佔位值後可以啟動。
- **`@Description` 不能用在 record 欄位**：`TicketTriage` 的欄位說明改用 Jackson 的 `@JsonClassDescription`、`@JsonPropertyDescription`（5.1）。
- **對外回應的解析要逐欄位檢查**：審查發現 kb-service 回 2xx 但 `results` 含 null 或缺欄位時，ai-assist-service 原本會 NPE 並對外回 500，也會把缺欄位當成 0 接受。現在任何不符都回 503。
- **概念格式與真實格式的差異要靠實測發現**：Jev (b)(c) 先依概念格式實作，2026-12-10 實測才發現 `score` 題必須帶 `criteria`（缺少時整個請求回 422）且分數由 0 起算；(c) 只有 `noul` 題所以一直正常。組裝與解析集中在 `JevConverter`、`JevQuestion`，因此只改這兩處與 5.2、5.3。

### 11.7 流程與協作

- **規格先於實作**：每個任務依 architecture.md → 實作 → 測試 → 獨立審查 → 收尾紀錄的順序進行，審查多次抓到實作者自己看不到的問題（11.3、11.4、11.6）。
- **審查不是萬能**：多項審查後的小修正沒有再做第二次獨立審查（log 內逐項註明），這些修正的風險由後續測試與人工驗收承擔。
- **文件落後於實作**：2026-12-07 盤點時發現轉派 API、錯誤碼、chat 端點、連接埠 8084、OpenAI 模型、`notification_db` 都已實作卻沒寫回本文件，因此補齊了第 2.1、9.x 節。

## 12. 資料一致性策略（2026-12-10）

本系統不使用分散式交易，也不跨服務讀取資料庫。一致性靠下面六條原則加上各資料流自己的補正機制；多數流程接受最終一致。

### 12.1 原則

1. **單一寫入者**：每張表只由所屬服務寫入，其他服務只透過 API 或事件取得資料（第 2 節）。
2. **提交後才發布**：ticket-service 的所有事件都在資料庫交易提交後發布。事件不會描述未提交的資料；代價是發布失敗時事件遺失（第 4 節、9.6）。
3. **消費端冪等或可覆寫**：notification-service 以 `eventId` 唯一鍵去重；dashboard-service 以工單版本丟棄舊事件與重複事件；Jev 結果直接覆寫；向量 id 由來源決定（`{sourceType}-{sourceId}-{chunkIndex}`），寫入前先刪舊的。
4. **失敗有出口**：消費失敗重試 3 次（1s、2s、4s）後進死信佇列；無法解析的毒訊息不重試，直接進死信佇列。死信佇列不自動重放，由人工處理（9.6、README 6.2）。
5. **外部呼叫不在交易內**：AI 分類、embedding、Chroma 與 Jev 都不占住資料庫連線與鎖（6.5）。
6. **衝突以拒絕處理，不靜默合併**：併發轉移由樂觀鎖或資料庫鎖衝突擋下，整筆回滾並回 409；停表資料不一致時拒絕轉移，不補建資料（11.4）。

### 12.2 各資料流的一致性

| 資料流 | 模型 | 機制 | 出錯時 | 補正方式 |
|---|---|---|---|---|
| 建單：存單、SLA、規則式分派 | 強一致（單一交易） | 同一個交易內完成，只查本地資料（3.4） | 整筆回滾，建單失敗 | 用戶端重試 |
| 建單前的 AI 分類 | 不影響一致性 | 交易外同步呼叫，失敗退回請求的值（5.1） | 工單用請求的 `priority`、`category`，`suggested_team` 為 NULL | 無；不補分類 |
| 狀態轉移與歷程、停表歷程 | 強一致（單一交易） | 轉移、歷程、`paused_minutes` 在同一交易；`@Version` 樂觀鎖（3.2、3.3） | 併發衝突、鎖逾時、deadlock 整筆回滾並回 409 | 用戶端重讀工單後再試 |
| 自動結案與使用者重開 | 強一致 | 逐張獨立交易，由樂觀鎖決定先後，兩者不會都成功（3.2） | 單張失敗只記 ERROR，繼續下一張 | 下次排程再試 |
| 狀態轉移 → 通知 | 最終一致 | 提交後發布；consumer 以 `eventId` 冪等（8.3） | 漏事件即漏通知；消費失敗進死信佇列 | 不補送；死信由人工處理 |
| 狀態轉移與轉派 → dashboard 讀取模型 | 最終一致 | 事件帶提交後的快照與版本，版本不新於已存值的事件丟棄（8.4） | 漏事件時讀取模型暫時落後 | 同一張工單的下一則事件以快照補正 |
| 建單 → Jev 標記與分數 | 最終一致 | `ticket.created` → ai-assist-service → `ticket.jev.result` → 單一 UPDATE 寫入，不遞增 `version`、不更新 `updated_at`（5.2） | 漏事件或 Jev 失敗時欄位為 NULL，表示未判斷，不等於「否」 | 不補判斷；重複結果直接覆寫 |
| 文章異動 → 向量索引 | 最終一致 | 文章交易提交後在同一請求內更新索引（5.1） | 文章 API 照常成功，記 ERROR 於重要層；刪除失敗的殘留向量在搜尋時濾掉 | `POST /api/kb/reindex`，啟動時向量庫沒有文章向量也會自動補索引 |
| 結案工單 → 向量索引 | 最終一致 | `ticket.closed` 由 kb-service 消費，先刪舊向量再寫新的（冪等）（5.1） | 漏事件的工單不會進相似工單檢索 | 沒有補收機制（8.5） |
| 轉派 | 強一致 | 寫入一筆 from 與 to 相同的歷程，不重算 SLA，提交後發布 `ticket.reassigned`（9.1） | 同「狀態轉移」 | 同上 |
| 服務間的身分 | 不涉及資料一致性 | 系統呼叫用 Client Credentials，代使用者的呼叫轉傳 Token（4.1） | 取不到 Token 或 401、403 記 ERROR，分類退回請求的值 | 修正設定 |

### 12.3 順序、重複與併發

- **同一張工單的事件版本嚴格遞增**，版本取提交後的值（6.5）。此保證目前只由程式路徑維持：沒有任何路徑會在同一個交易內對同一張工單轉移兩次，程式並未強制；一旦出現這種路徑，兩則事件會帶同一個版本（見 13.1）。Jev 寫入不遞增版本，也不發事件，所以不會與使用者的狀態轉移互搶樂觀鎖。
- **Jev 寫入與狀態轉移同時發生**：MySQL 上理論上可能 deadlock，Jev 端依訊息消費的重試策略處理，使用者端回 409。這是推論，沒有在真實 MySQL 上驗證。
- **dashboard-service 的消費者併發為 1**：同一張工單的事件不會並行處理，才符合版本丟棄的語意。要提高併發，須先把寫入改成條件式 UPDATE 或樂觀鎖（程式內已加註解）。
- **事件亂序到達**：dashboard-service 以版本判斷；notification-service 的通知每則獨立，不依賴順序（checklist：「事件亂序到達的情況已考慮」）。

### 12.4 資料不一致時會發生什麼

- **事件漏掉**：漏通知；dashboard 暫時落後，下一則事件補正，若之後沒有事件就停在舊狀態；該工單沒有 Jev 標記與分數（清單排序排最後）；已結案工單不進相似工單檢索。以上都不另做補送（9.6）。
- **消費一直失敗**：重試 3 次後訊息連同失敗原因 header 進死信佇列，不會憑空消失，也不會自動重放。
- **索引失敗**：文章 API 照常成功，但搜尋找不到新文章，直到補索引。
- **兩邊同時改同一張工單**：一方成功，另一方收到 409，不會有兩筆衝突的歷程。
- **日曆事後補登**：臨時停班晚於工單解決才補登時，已定案的逾期結果不回溯修正（3.3）。
- **Chroma 或 OpenAI 掛掉**：建單與狀態轉移不受影響；問答與搜尋回 503，文章異動的索引更新失敗並記 ERROR。

## 13. 已知弱點與改進方向（2026-12-10）

以下都是目前刻意保留或尚未處理的項目。「改進方向」只是建議，不是承諾，也不代表在 m3 範圍內；任何改進都須先符合第 10 節的依賴限制；涉及資料表、事件或服務拓撲的改動（例如 outbox）須先更新規格並經使用者決定。

### 13.1 資料與一致性

| 項目 | 現況與影響 | 改進方向 |
|---|---|---|
| 事件可能遺失 | 提交後直接發布，沒有 outbox，也沒有 publisher confirm 與 mandatory；broker 收到後遺失或發布失敗都不會補送 | transactional outbox 加 publisher confirm |
| 佇列由消費端宣告 | 消費端上線前發布的事件會被 RabbitMQ 丟棄（`ticket.created` 在 Jev (b) 之前、`ticket.closed` 在 RAG (d) 之前都是如此），且不會有 ERROR | 由部署腳本預先建立佇列；若要改由發布端宣告，須先更新 5.2、9.6 的定案（目前發布端只宣告 exchange） |
| dashboard 讀取模型的覆蓋範圍 | dashboard-service 上線前已存在、之後不再變動的工單不會出現；事件發布失敗且之後沒有新事件的工單停在舊狀態 | 定期對帳，或提供重建讀取模型的機制 |
| 結案工單向量沒有補收機制 | `TICKET` 向量只能由事件寫入；RAG (d) 上線前已結案的工單不補收 | 提供由 ticket-service 重送 `ticket.closed` 的補收流程 |
| 補索引的視窗與競態 | 補索引先刪除全部 `ARTICLE` 向量再重建，期間搜尋可能查無；補索引進行中的文章即時異動可能被舊快照覆蓋；搜尋先查向量、之後才濾掉已刪文章，回傳筆數可能少於 `topK` | 逐篇 upsert，或建立新 collection 後切換 |
| 文章沒有版本欄位 | `Article` 沒有 `@Version`：併發更新後寫者覆蓋；更新途中被刪除可能回 500；9.3 沒有文章的併發錯誤碼 | 加 `@Version` 並定義錯誤碼 |
| 消費端併發限制 | dashboard-service 的 `@RabbitListener` 併發為 1（未另行設定，使用預設值），提高前須改寫入方式（12.3） | 條件式 UPDATE 或樂觀鎖 |
| 事件版本遞增只靠程式路徑 | 6.5 要求同一張工單的事件版本嚴格遞增。目前沒有任何路徑會在同一個交易內對同一張工單轉移兩次，所以成立，但程式沒有強制；日後新增這類路徑，兩次提交後發布會讀到同一份最終快照與版本，違反嚴格遞增 | 在交易內登記已轉移的工單並加守衛 |
| 隔離層級未固定 | 409 的行為依賴 MySQL 預設的 REPEATABLE READ，專案沒有明確指定；若改為 READ COMMITTED，部分併發情況會改丟停表不一致的 `IllegalStateException`（回 500，交易仍回滾，資料不會壞）。目前只寫在 Javadoc | 明確指定隔離層級，或換資料庫環境前重新檢視 |
| 自動結案失敗沒有退避 | 持續失敗的工單（例如資料不一致）每個間隔記一次 ERROR；第一次排程在啟動後一個間隔才執行 | 失敗退避，或標記後跳過 |
| 臨時停班沒有長度上限 | 程式只檢查 `endsAt` 晚於 `startsAt`；年份誤打成遠期會讓工作時間長期歸零，到期時間計算可能逐日迴圈很久（推論，未實測） | 規定單筆停班的最長天數 |
| 行事曆資料要人工維護 | 設定檔的休假日與補班日清單目前刻意留空，須依人事行政總處公告填入並重啟生效（第 7 節）；漏登或事後才補登的時段不回溯修正已定案的結果 | 以年度檔案管理並加檢查，或改由後台維護 |
| Schema 沒有版本管理 | 四個有資料庫的服務都用 `ddl-auto: update`，沒有 migration 工具（也不在第 10 節允許的依賴內）；實際欄位型別與 ER 文件有出入（`datetime(6)`、`bit(1)`） | 以版本化的 migration 取代自動更新 |

### 13.2 服務邊界與程式結構

| 項目 | 現況與影響 | 改進方向 |
|---|---|---|
| 共用資料庫帳號 | ticket-service 與 kb-service 共用 `app` 帳號，對兩個資料庫都有權限；「不直接讀對方資料庫」目前只靠程式遵守（2.1） | 比照 notification、dashboard，各服務專屬帳號 |
| 日誌程式碼重複 | 五個服務各有一份相近的 `logging` 類別（request id、錯誤 log、分層保存），沒有共用模組，修改須同步 | 抽成共用模組（須符合第 10 節的依賴限制） |
| request id 不合法時的處理不一致 | notification-service 視為毒訊息，dashboard-service 改用 header 或產生新的 id。4.2 對 header 的規定支持 dashboard 的做法，因此保留 | 統一為 dashboard 的做法 |
| 白名單靠人工同步 | ai-assist-service 的 `ai.triage.categories`、`ai.triage.teams` 須與 ticket-service 的 `ticket.assignment` 一致，目前靠人工（5.1） | 由單一來源產生，或啟動時檢查 |
| 種子資料與設定不一致 | `data.sql` 的工單 3、4 使用 `hardware` 組別，但 `ticket.assignment.teams` 只有 general、network、software（種子資料，不影響建單） | 種子資料改用已設定的組別 |

### 13.3 部署與安全

| 項目 | 現況與影響 | 改進方向 |
|---|---|---|
| 連接埠對所有網卡開放 | compose 中 3306、5672、15672、8000 與五個服務的 8081～8085 都綁在主機所有網卡；Chroma 沒有驗證，業務服務雖有 JWT，但 health 與 Swagger UI、`/v3/api-docs` 不需 Token。只有 Keycloak 的 8080 綁 `127.0.0.1` | 綁 `127.0.0.1`，或不對主機發布 |
| Keycloak 是開發模式 | `start-dev`，走 HTTP，只適合本機 | 正式環境用 `start`、HTTPS 與正式 hostname |
| 沒有 restart 政策 | `docker compose restart` 不等 mysql healthy，輸掉時序的容器停在 Exited（11.2） | `restart: on-failure`，或 README 建議先 `stop` 再 `up -d` |
| 第三方登入無名單 | 能連到登入頁的人，用任何 GitHub 帳號都能自助取得 `EMPLOYEE`（Google 在「測試中」狀態只限測試使用者） | 以 Keycloak 設定限制可登入的來源 |
| 服務帳號 Token 可呼叫業務 API | 4.1 已知限制：沒有業務角色的 Token 視同 `EMPLOYEE`，服務帳號沒有開過單所以查不到工單，但端點本身沒擋 | 業務 API 明確拒絕服務帳號 |
| 容器以 root 執行 | 五個服務的 Dockerfile 都沒有 `USER` 指令，執行階段以 root 身分運行；log 記載此項暫不處理 | 在 Dockerfile 建立並切換非 root 使用者 |
| Token 的 audience 與暴力破解防護 | 服務不檢查 `aud`／`azp`，同一 realm 任何 client 的 access token 都接受；realm 未開啟暴力破解防護（8080 已限本機） | 加 audience 檢查；開啟 Keycloak 的暴力破解偵測 |
| MySQL 映像版本 | docs/log.md 記載 reviewer 提醒 `mysql:8.0` 已於 2026-04 停止支援，Keycloak 26.8 官方仍列為支援版本；是否升級到 8.4 尚未決定（此說法未另行查證） | 評估升級到 8.4 |
| 密碼字元限制 | `.env` 的密碼只能用英數字，含單引號或反斜線會破壞資料庫初始化 SQL | 初始化腳本改用安全的跳脫 |

### 13.4 錯誤處理與日誌

| 項目 | 現況與影響 | 改進方向 |
|---|---|---|
| 框架預設格式的錯誤 | 404、405、415、JWK 取不到的 500，以及 Boot 預設的 400 路徑（缺少參數、缺 header）回 Spring 預設格式，9.3 未定義；與 checklist 的「格式全站一致」有缺口 | 補齊處理器與錯誤碼 |
| log 可能夾帶輸入值 | `SqlExceptionHelper` 已關閉，代價是看不出資料庫錯誤的欄位；Hikari `ProxyConnection` 在鎖逾時會寫出例外訊息與參數化 SQL（H2 上實測，未見欄位值），尚未處理 | 針對這兩個 logger 加遮罩或過濾 |
| 回應 body 的欄位名稱未遮罩 | `fieldErrors` 的 key 取自請求的 Map key，log 端已遮罩；目前沒有接收 Map 型 body 的端點，此路徑不可達 | 新增這類端點時改用遮罩 |
| 不相容的 `Accept` 仍寫入資料 | 管理者以不相容的 `Accept`（如 `text/plain`）登記臨時停班時回 406，但資料已寫入（框架既有行為，登記端點實測；取消與轉移依同樣機制推斷也有，未實測）。直接加 `produces` 會讓非管理者先拿到 406，與「先回 403」衝突 | 在回應序列化之前先協商內容類型，並保持先回 403 |
| RabbitMQ 異常時的 log 量 | ticket-service 在帳密被拒時每分鐘約一筆附堆疊的 ERROR（估計每天 4～7 MB，約一個月填滿 200 MB 的重要層；notification-service 可能每 5 秒一筆，ai-assist-service 未量測，兩者都是推論、未驗證）；health 指標已關閉，`/actuator/health` 看不出來；broker 停機時每分鐘最多一行 redeclare ERROR | 以 health 或告警提早發現 |

### 13.5 AI 與驗證

| 項目 | 現況與影響 | 改進方向 |
|---|---|---|
| Jev 準確率只做過小樣本 | 2026-12-10 以 10 筆自擬工單實測（5.3），預期值由本專案自訂；問答把關的延遲與準確率未另外量測 | 以較多、他人標註的工單量測後再調整門檻 |
| 降級原因不夠細 | `JevAssessmentService` 把任何 `RuntimeException` 吞成 `CALL_ERROR`，程式錯誤可能被誤判為呼叫錯誤（11.5） | 在不違反日誌規定的前提下，記錄例外類別名稱 |
| RAG 效果只做過小樣本 | 2026-12-10 以 6 題、6 篇短文章比較（`docs/rag-eval.md`），Top-K 4、門檻 0.4 維持不變；chunk size 因文章過短未比較 | 加入較長文章與更多問題後重新比較 |
| 資料外送 | 工單 title、description 會送到 OpenAI 與 TypeSafe AI；使用者問題與檢索內容也會送出（5.2、5.4） | 外送前遮蔽個資，或改用自架模型 |
| JaCoCo exec 檔不隨 `mvn clean` 清除 | exec 檔固定寫在 `${user.home}/.jacoco-exec/`（11.1）。若某模組某次建置沒有執行測試（例如 `-DskipTests`），report 與 check 可能讀到舊 exec 而假通過；`user.home` 含非 ASCII 字元時同樣失效。目前的覆蓋率數字都來自完整執行的 `mvn -q verify` | 建置前清除 exec 目錄，或改用純 ASCII 的專案外目錄 |
| 測試只在 H2 與假伺服器 | MySQL 特有的行為尚未完整驗證：自動結案的候選查詢、停表寫入、deadlock 與鎖逾時在 Java 端的呈現（11.4） | 【人工】Compose 驗收時在真實 MySQL 上觀察 |
| 測試 JVM 偶發崩潰 | 見 11.1；若再出現，考慮升級 JDK 修補版或調整 surefire 的 `argLine` | 視再次發生的情況處理 |

## 14. 修訂紀錄

| 日期 | 內容 |
|---|---|
| 2026-11-03 | 建立草案：服務拆分、狀態機、SLA 規則、分派方式（系統自動指派 + Jev）、部署選 Docker Compose、新增邏輯盲點章節 |
| 2026-11-11 | v1 定稿：新增 ER 關聯圖（ticket_db 三表、kb_db 一表）、API 端點草案、Monorepo 骨架建置完成 |
| 2026-11-11 | ER 補充：`tickets` 新增 `responded_at`、`resolved_at`；`paused_minutes` 改為 NOT NULL 並寫明來源（由 `pause_histories` 在離開 Pending 時累加）；新增「SLA 欄位說明」；列出停表分鐘計算基準為未決事項 |
| 2026-11-14 | 文件開頭狀態由「草案」更新為「v1 定稿」，與 2026-11-11 的定稿紀錄一致；內容無變更 |
| 2026-11-29 | 新增 Keycloak 作為身分提供者（服務表新增一列、新增 4.1 身分驗證與授權）；待確認事項新增儲存位置、第三方登入二擇一、角色清單三項 |
| 2026-11-29 | 第 7 節定案 Keycloak 儲存位置：與 MySQL 共用實例，另建 `keycloak_db` 與專屬帳號 `keycloak`（`app` 不授權此庫） |
| 2026-11-29 | 第三方登入定案為 GitHub 與 Google 兩者皆做；新增 4.2 Request ID 與日誌安全 |
| 2026-11-29 | 重開 SLA 定案為不重算、再次 Resolved 時重新判定，並寫明 168 小時重開期限（3.2、6.1、第 7 節、8.1）；新增 9.3 錯誤回應與 `changed_by` 過渡作法 |
| 2026-11-30 | 定案 SLA 工作日曆：1 工作天 = 540 工作分鐘、P1/P2 回應按日曆時間、Asia/Taipei、設定檔維護休假日與補班日；停表分鐘改以工作時間分鐘計算；逾期改為事件發生時以當下日曆判定，due time 僅供顯示（3.1、3.3、6.1、第 7 節、8.1） |
| 2026-11-30 | 臨時停班改以資料庫登記：新增 `work_closures` 表與三個管理 API，支援部分時段停班、取消不刪除，限管理者；年度行事曆維持設定檔；記錄不採用手動開關計時的理由（第 2 節、3.3、6.1、第 7 節、8.1、9.1、9.3） |
| 2026-11-30 | 定案狀態轉移併發衝突的回應：409 `CONCURRENT_MODIFICATION`（9.3） |
| 2026-11-30 | 定案三角色與權限對照，開單人（不限角色）可關閉自己的單；`tickets` 新增 `requester_id`；工程師以 Token 的 `engineer_id` 對應；新增 401、403 錯誤碼與操作者規則（3.2、4.1、第 7 節、8.1、9.1、9.3） |
| 2026-11-30 | 新增 Jev 工單打分（難度、緊急、影響，各 5 級，只供顯示與排序）：`tickets` 新增三個分數欄位（第 2 節、4.1、5.3、第 7 節、8.1、9.1） |
| 2026-11-30 | 新增日誌要求：每個 9.3 格式的錯誤回應寫一行含錯誤碼與 HTTP 狀態的 `WARN` log（4.2） |
| 2026-11-30 | 改寫錯誤日誌要求，取代上一列：400 以上回應皆記錄方法、路徑、狀態、錯誤碼與原因；log 分一般（30 天）、重要（180 天）兩層存於 Docker Volume；提供以 request id 查詢的指令（4.2） |
| 2026-12-01 | 定案多業務角色的 Token 回 403、無業務角色不因此拒絕，以及狀態轉移 API 的錯誤檢查順序（4.1） |
| 2026-12-02 | 定案規則式自動分派細節：設定檔維護工程師名單與 category 對照、無分類用預設組別、建單同交易同步執行、未結案只算 ASSIGNED 與 PENDING、平手挑 `engineer_id` 最小、組別無人時維持 Open（3.4、第 7 節） |
| 2026-12-02 | 定案組別內無工程師時的補分派：ticket-service 啟動時掃描 OPEN 工單，依建立時間由舊到新補分派，單張失敗不擋啟動（3.4、第 7 節） |
| 2026-12-03 | 定案轉派權限：負責工程師與 `ADMIN` 可將 Assigned、Pending 的工單轉到另一組（4.1） |
| 2026-12-04 | 定案 RAG 分工、embedding 模型、問答端點、索引失敗處理、來源引用與歷史工單權限（5.1），文章 API 欄位、回應與分頁（9.2），新增 `ARTICLE_NOT_FOUND`（9.3）；列出待定細節（第 7 節） |
| 2026-12-04 | 定案 Jev 職責：不參與選組與改派，只做例外標記（主管介入、資安事件，門檻 0.7，只標記不通知）、工單打分與問答把關；建單後經 RabbitMQ 非同步觸發與寫回，不需服務帳號；`tickets` 新增 `needs_escalation`、`security_incident`；問答由 Jev 判斷是否找不到，失敗退回相關度門檻（第 1、2、3.4、4、4.1、5.1、5.2、5.3、新增 5.4、6.3、第 7 節、8.1、9.1） |
| 2026-12-04 | 定案 Jev 結果訊息格式：routing key 為 `ticket.created`、`ticket.jev.result`，JSON 欄位用 camelCase，分數由 ai-assist-service 換算後送出，超出範圍的分數存 `NULL` 並記 WARN（5.2、5.3）；第 7 節勾選 RabbitMQ 消費失敗策略 |
| 2026-12-04 | 定案 Jev 兩種訊息帶 `eventId` 並列出完整欄位，定案兩個消費佇列與死信佇列名稱（沿用 notification-service 的命名）（5.2） |
| 2026-12-07 | 梳理里程碑二、三的完整規格。定案內容：<br>• AI 分類接入建單：交易外同步呼叫，失敗退回請求的值。<br>• 服務間驗證：Client Credentials（client `ticket-service`、角色 `SERVICE`），代使用者的呼叫轉傳 Token。<br>• RAG (b)(c)(d) 的索引、搜尋、補索引、問答與已結案工單收錄。<br>• Jev (b)(c) 先依概念格式實作。<br>• dashboard-service：讀取模型、事件快照與版本、兩個 API。<br>• 工單查詢 API、7 天自動結案、SpringDoc、JaCoCo、JPA Auditing、ai-assist-service 容器化與日誌。<br>補記已實作的轉派 API、AI 端點、錯誤碼與 notification_db。新增 2.1 連接埠表、6.5、8.3～8.5、9.4～9.6 與第 10 節；修訂紀錄由第 10 節改為第 11 節。<br>審查後追加定案：<br>• 分類新增 `OTHER`（走預設組別）。<br>• chat 改為須帶一個業務角色。<br>• Jev (c) 判斷與回答都用全部 Top-K。<br>• kb-service 啟動不依賴 Chroma（延後初始化）。<br>• 取 Token 逾時 3 秒。<br>• NULL 排序改用可攜寫法。<br>• 查詢 API 的檢查順序與排序方向。<br>• `suggestedTeam` 只供顯示。<br>（第 1～4、4.1、4.2、5.1、5.2、5.4、6.3～6.5、第 7～11 節） |
| 2026-12-07 | 定案取 Token 的位址由 `KEYCLOAK_TOKEN_URI` 設定（4.1）；分類回應的 category 缺少、空白或超過 255 字時，整筆視為分類失敗（5.1） |
| 2026-12-08 | 定案 ai-assist-service 的模型呼叫不重試，HTTP 連線逾時 5 秒、讀取逾時 20 秒（5.1） |
| 2026-12-08 | RAG (c) 定案：問答端對 kb-service 的其他 4xx，9.3 格式的原樣轉傳，其餘 503 `KB_SERVICE_UNAVAILABLE`（5.1） |
| 2026-12-08 | RAG (b) 實作定案：Spring AI 原生 Chroma 向量庫不相容，改自寫 `VectorStore` 呼叫 Chroma v2 REST；補索引的向量庫失敗回 200 並記 ERROR；topK 接受少於 topK；補索引與即時異動的競態列為已知限制；kb-service 的 embedding 讀取逾時 20 秒；切段最小長度改為 1（5.1、第 7 節） |
| 2026-12-09 | RAG (d) 實作細節定案（5.1「相似歷史工單」、9.6）：TICKET 段落格式為 description 接「解法：」加 resolution（resolution 為 null 時省略）；兩者皆 null 時只刪舊向量、不寫入；`ticket.closed` 消費端對 title、eventId、ticketId 的欄位異常嚴格判為毒訊息（9.6） |
| 2026-12-09 | Jev (b) 定案：分數原樣送出 1～5 刻度，不做換算（5.2、5.3）；compose 的 ai-assist-service 傳入選填的 `JEV_API_KEY`（10 節） |
| 2026-12-10 | 架構文件 v2（使用者於 /dispatch 的選擇題授權）：<br>• 新增第 11 節「實作心得與踩雷」、第 12 節「資料一致性策略」、第 13 節「已知弱點與改進方向」；修訂紀錄由第 11 節改為第 14 節。<br>• 內容取材自既有規格與 docs/log.md 的實作與審查紀錄，只寫已發生或已定案的事，沒有新增規格、服務、資料表或依賴；推論與未實測的項目已標註。<br>• 連帶修正兩處不一致：4.2「查詢方式」的 find-log 涵蓋範圍改為五個服務；5.2「實作方式」的 `score` 敘述由「以 HALF_UP 換算為兩位小數」改為「四捨五入為兩位小數」，避免與「不做換算」字面衝突，意思不變。<br>• 2.1 的已知弱點指向 13.2；文件開頭的狀態與最後更新日期同步更新。 |
| 2026-12-10 | 實測結果與舊敘述更新（使用者授權）：5.3 加入 Jev 實測結果；第 7 節勾選已實測項目；5.4、11.6、13 節改為實測後的狀態。 |
| 2026-12-10 | Jev `score` 題實測修正（使用者授權）：<br>• 5.2：Request 加上 `criteria` 陣列（缺少時 Jev 回 422，整個請求失敗）；Response 的 `score` 由 0 起算。<br>• 5.2 解析規則與 5.3：`score` 原值 0～4，加 1 換算為 1～5，取代 2026-12-09「不做換算」的定案。 |
