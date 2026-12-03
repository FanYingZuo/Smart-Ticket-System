# 架構決策文件 — 智慧 IT 服務工單系統

> 狀態：v1 定稿（里程碑一：架構與骨架）
> 最後更新：2026-12-04
> 定位：作為可交付的作品集專案，架構與邏輯需經得起別人檢視與提問

## 1. 系統情境

企業內部 IT 支援平台。員工開單描述問題，系統自動判斷分類、優先級與應派送的小組；工程師處理工單直到結案；主管透過儀表板檢視 SLA 達成率與工程師負載。AI 參與兩個環節：工單的結構化分類與解法建議（Spring AI），以及有限選項的決策判斷（Jev）：建單後標記例外情況（主管介入、資安事件）並打分，問答時判斷檢索結果是否足以回答。

## 2. 服務拆分

| 服務 | 職責 | 資料邊界 |
|---|---|---|
| ticket-service | 工單生命週期、狀態機、SLA 計時、停表歷程、臨時停班登記 | 工單主表、狀態轉移歷程表、停表歷程表、臨時停班表 |
| kb-service | 知識庫文章與向量索引 | KB 文章表、Chroma 向量庫 |
| ai-assist-service | 工單自動分類（Structured Output）、RAG 解法建議、Function Calling、Jev 例外標記與工單打分、Jev 問答把關 | 無獨立資料表，呼叫 ticket-service / kb-service API；Jev 結果經 RabbitMQ 交由 ticket-service 寫入（見 5.2） |
| dashboard-service | CQRS 查詢端：SLA 達成率、工程師負載 | 自己的讀取模型（由事件同步） |
| notification-service | 異步通知 | 無獨立資料表（或通知歷程表） |
| Keycloak（身分提供者） | 使用者登入、發放 Access Token、角色管理、第三方登入（GitHub、Google） | 使用者帳號與 realm 設定由 Keycloak 管理，不與業務服務共用資料表；儲存位置見第 7 節 |

**拆分理由：** 每個服務對應一個獨立的業務能力與資料邊界，服務間不共用 schema、不直接讀對方資料庫。ai-assist-service 獨立於 ticket-service，因為外部 AI 呼叫（延遲、失敗、重試）是不同的關注點，不該耦合進工單的交易邏輯——工單的狀態轉移必須能在 AI 服務整個掛掉的情況下依然正常運作。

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

1. AI（Spring AI Structured Output）判斷工單的 `category`、`priority`、`suggestedTeam`。
2. 系統依下方規則式分派決定組別，並在組別內依工程師目前未結案工單數挑人指派。
3. 建單交易提交後，Jev 非同步判斷例外情況（是否需要主管介入、是否疑似資安事件）並打分，結果只寫入標記與分數，不改變分派（見 5.2、5.3）。
4. 轉派須留歷程，且不得重算 SLA。

**Jev 不參與選組（2026-12-04 定案）：** 選組由 `suggestedTeam`／category 與規則式分派負責，Jev 不重新判斷「該分給哪組」，也不自動改派，避免與 Spring AI 的分類重工（見 6.3）。需要改組時由負責工程師或 `ADMIN` 轉派（4.1）。由 Jev 在白名單內建議改派列為日後可擴充項目，目前不做。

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
| CQRS 讀寫分離 | dashboard-service | SLA 統計查詢不應直接 join 工單表；寫入端（開單、轉派）與查詢端（統計）效能需求不同，查詢端可接受最終一致 |
| RabbitMQ 異步 | notification-service、dashboard-service 的事件同步；ai-assist-service 的 Jev 判斷（建單事件與結果回傳，見 5.2） | 通知、統計更新與外部 AI 呼叫不應阻塞工單建立與狀態轉移的主交易 |
| 部署 | Docker Compose | multi-stage Dockerfile，`docker compose up` 一鍵啟動完整環境 |

## 4.1 身分驗證與授權（Keycloak）

- **定位**：Keycloak 作為 OIDC 身分提供者（Identity Provider），負責使用者登入、發放 Access Token、管理角色。
- **驗證方式**：各業務服務（ticket-service、kb-service 等）以 OAuth2 Resource Server 方式驗證 Keycloak 發出的 JWT，不自行儲存使用者密碼，也不自行發 Token。
- **第三方登入**：經 Keycloak 的 Identity Provider 串接 GitHub 與 Google（兩者皆支援）。應用程式不直接實作第三方 OAuth 流程。
- **角色與權限**：三個角色 `EMPLOYEE`、`ENGINEER`、`ADMIN`（兼主管），見下方「角色與權限對照」。
- **服務間原則**：授權判斷以 Token 內的角色為準，業務服務不直接查詢 Keycloak 的資料庫。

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
| 臨時停班登記、查詢、取消 | 不可 | 不可 | 可 |
| 儀表板 | 不可 | 不可 | 可 |

- 「開單人」指 Token 的 `sub` 等於工單的 `requester_id`，與角色無關。
- 「負責工程師」指 `ENGINEER` 的 Token 內 `engineer_id` 等於工單的 `assignee_id`。`engineer_id` 是在 Keycloak 設定的使用者屬性，為不可重複的正整數；Token 缺少此值時不能做限負責工程師的轉移。
- Open → Assigned 是系統動作，任何使用者角色都不能經 API 執行，自動分派完成前也一樣。
- 7 天自動關閉由系統執行，不屬於任何使用者角色。
- `/actuator/health` 不需要 Token。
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
  | 重要 | 所有 `ERROR`（含 500 與資料不一致）、401、403、Jev 降級事件（實作 Jev 時） | 180 天 | 每個服務 200 MB |

  - 重要紀錄兩個檔案都寫。超過一般層保留期限後只剩重要紀錄，因此每一筆須單獨看得懂（符合上述錯誤紀錄的內容）。
  - 兩個檔案分開限制大小，超過保留天數或大小上限即刪除最舊的紀錄；超出範圍的紀錄查不到。
  - 以 Spring Boot 內建的 Logback 實作，不新增服務或外部依賴。
- **查詢方式**：提供一個可在 Windows PowerShell 執行的指令，輸入 request id，即搜尋兩個服務的一般與重要紀錄（含已輪替的舊檔），列出相關紀錄與完整堆疊，並在 README 說明。
- **已知限制**：HTTP header 無法解析時（例如 header 過大），框架在產生 request id 前寫出的那行 log 沒有 id。
- **範圍**：先做 ticket-service、kb-service。之後加入服務間呼叫或 RabbitMQ 訊息時，須傳遞同一個 request id。
- **敏感資料不進 log**：密碼、Access Token／JWT、`Authorization` header、API Key 不得寫入任何 log；需要記錄請求內容時，敏感欄位必須遮罩。錯誤紀錄不記請求內容、網址的查詢參數與 header；500 的例外訊息與堆疊也不得含敏感資料。

## 5. AI 整合設計

### 5.1 Spring AI

- **Structured Output**：`TicketTriage` 物件（category、priority、suggestedTeam、estimatedHours），用 `BeanOutputConverter` + `@Description`。
- **PromptTemplate**：工單描述轉換為分類 prompt。
- **RAG**：相似歷史工單 + KB 文章混合檢索，回答附來源文章 ID，向量持久化於 Chroma。
- **Function Calling**：對話式操作，例如「把 #1234 轉給網路組」→ 呼叫 `assignTicket`，需參數驗證與可呼叫範圍白名單。

**RAG 細節（2026-12-04 定案）：**
- **分工**：kb-service 負責 embedding、寫入與檢索 Chroma，並提供搜尋 API；ai-assist-service 呼叫該 API 取得檢索結果後產生回答，不直接讀寫 Chroma。
- **Embedding 模型**：OpenAI `text-embedding-3-small`，金鑰沿用環境變數 `OPENAI_API_KEY`。
- **問答端點**：ai-assist-service `POST /api/assistant/ask`，`EMPLOYEE`、`ENGINEER`、`ADMIN` 皆可使用。
- **索引同步**：文章新增、修改、刪除時同步索引。索引失敗時文章的變更照常完成，記錄 log，並提供補索引機制。
- **來源引用**：回答附的來源 ID 一律取自檢索結果，不採用模型自行產生的 ID；檢索不到相關內容時，明確回答找不到。
- **「找不到」的判定**：由 Jev 判斷檢索結果是否足以回答（見 5.4）；Jev 不可用時退回相關度門檻。
- **實作順序**：先做 KB 文章（文章 CRUD API → 索引與檢索 API → 問答與來源引用），相似歷史工單另行實作。
- **歷史工單的權限**：只有 `ENGINEER`、`ADMIN` 的回答可引用歷史工單。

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
- **服務間身分**：兩段都經 RabbitMQ，ai-assist-service 不需要呼叫 ticket-service 的 HTTP API，因此不需要服務帳號或新角色。訊息帶 `X-Request-Id` header，沿用建單請求的 request id（4.2）。
- **訊息格式（2026-12-04 定案）**：JSON 欄位名稱使用 camelCase，與 9.1 的回應欄位一致。分數由 ai-assist-service 換算成 1.00～5.00 後才送出，無法換算者為 `null`。ticket-service 收到超出 1.00～5.00 的分數時，該項存 `NULL` 並記 `WARN`，其餘欄位照常寫入。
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
- **Request 結構（概念，實際格式待實測，見第 7 節）：**
  ```json
  {
    "model": "jev-latest",
    "state": { "title": "工單標題", "description": "工單描述文字", "priority": "P2", "category": "NETWORK" },
    "questions": {
      "needs_escalation":  { "type": "noul", "instructions": "是否需要主管立即介入" },
      "security_incident": { "type": "noul", "instructions": "是否疑似資安事件（帳號遭盜用、釣魚、惡意程式等）" },
      "difficulty": { "type": "score", "instructions": "處理難度，依 5.3 的五級定義" },
      "urgency":    { "type": "score", "instructions": "緊急程度，依 5.3 的五級定義" },
      "impact":     { "type": "score", "instructions": "影響範圍，依 5.3 的五級定義" }
    }
  }
  ```
- **Response 結構（概念）：**
  ```json
  {
    "answers": {
      "needs_escalation":  { "type": "noul", "noul": 0.12 },
      "security_incident": { "type": "noul", "noul": 0.81 },
      "difficulty": { "type": "score", "score": 3 },
      "urgency":    { "type": "score", "score": 4 },
      "impact":     { "type": "score", "score": 2 }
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
- **分數格式**：儲存為 1.00～5.00，可帶小數。`Score` 題型的實際請求與回應格式尚未實測；若回傳刻度不是 1～5，由 ai-assist-service 換算後再送出（見 5.2 訊息格式）。
- **用途**：只供顯示與工單清單排序，沒有分數的工單排在最後。分數不影響優先級、SLA、分派與通知；緊急程度不取代 P1～P3，影響範圍不取代主管介入判斷。
- **可見範圍**：只有 `ENGINEER`、`ADMIN` 看得到分數（見 4.1）。
- **失敗處理**：Jev 逾時、回傳錯誤，或某個分數缺漏、超出範圍時，該分數存 `NULL` 並記錄事件；不用規則推算分數，也不影響建單與分派。

### 5.4 Jev — 問答把關（2026-12-04 定案）

- **定位**：在 `POST /api/assistant/ask`（5.1）中，由 Jev 判斷檢索結果是否足以回答使用者的問題，取代單純的相關度門檻，減少模型在資料不足時硬答。
- **題目**：`answerable`（`noul`）：「以下檢索到的內容是否足以回答這個問題」。`state` 帶使用者問題與檢索結果（文章 id、標題、內容片段）。
- **流程**：
  1. ai-assist-service 呼叫 kb-service 搜尋 API 取得檢索結果；沒有任何結果時直接回答找不到，不呼叫 Jev。
  2. 呼叫 Jev：`answerable` ≥ 0.7（與 5.2 共用門檻設定）才交給模型產生回答並附來源；< 0.7 回答找不到。
  3. 型別與範圍檢查同 6.3。
- **降級**：Jev 逾時或失敗時，退回相關度門檻判斷（門檻值待定，見第 7 節），問答照常運作，並記一筆 Jev 降級事件。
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
- **AI 服務（Spring AI 或 Jev）逾時或掛掉時，工單建立流程不能被卡住**：分類與分派邏輯應該用非同步或加上明確的 timeout + fallback，不能讓 AI 呼叫成為整個開單流程的單點故障。

### 6.4 CQRS 與異步

- **事件順序問題**：如果 dashboard-service 用訊息佇列同步資料，必須處理「訊息晚到」或「亂序到達」的情況，否則統計數字可能短暫不準。這點在 Demo 或面試時很適合主動提出來討論。
- **消費失敗的訊息要去哪裡**：沒有死信佇列（DLQ）或重試機制的話，失敗訊息會憑空消失，這是最常被抽問「資料不一致時會發生什麼」的地方。

## 7. 待確認 / 待驗證事項

- [ ] Jev 的 API 金鑰取得與實際可用性，需要實測確認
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
- [ ] Jev 打分的準確率，以及 `Score` 題型的實際請求與回應格式，需實測確認（見 5.3）
- [x] 規則式分派時組別內沒有工程師的補分派：已定案（2026-12-02）於 ticket-service 啟動時掃描 OPEN 工單補分派（見 3.4）
- [x] 5.2 與 6.3 對 Jev 是否重新選組的描述不一致：已定案（2026-12-04）Jev 不參與選組，只做例外標記（主管介入、資安事件）、打分與問答把關，門檻 0.7，經 RabbitMQ 非同步觸發與寫回（見 3.4、5.2、5.4、6.3）
- [ ] Jev `noul` 題型的實際請求與回應格式、請求逾時秒數，需實測確認（見 5.2）；與 `Score` 題型同時測試
- [ ] RAG 索引與檢索：搜尋 API 的路徑與格式、補索引的觸發方式與權限、刪除文章時索引刪除失敗的處理，實作索引前須定案；Chroma 1.5.9 與 Spring AI 的相容性須驗證
- [ ] RAG 問答：請求與回應格式、Jev 不可用時退回的相關度門檻值（見 5.4），實作問答前須定案
- [ ] 相似歷史工單檢索：哪些狀態的工單納入、何時與用什麼方式進向量庫，實作前須定案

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
├── created_at      DATETIME NOT NULL
├── updated_at      DATETIME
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

**Jev 欄位說明：** `difficulty_score`、`urgency_score`、`impact_score`、`needs_escalation`、`security_incident` 只由 Jev 判斷結果訊息寫入（見 5.2 寫入規則），不經 API 由使用者修改，建單時一律為 `NULL`；寫入不遞增 `version`。

### 8.2 kb-service（kb_db）

```
articles
├── id              BIGINT PK AUTO_INCREMENT
├── title           VARCHAR(255) NOT NULL
├── content         TEXT NOT NULL
├── category        VARCHAR(255)
├── created_at      DATETIME NOT NULL
└── updated_at      DATETIME
```

## 9. API 端點草案

### 9.1 ticket-service（port 8081）

| Method | Path | 說明 |
|---|---|---|
| GET | `/actuator/health` | 健康檢查 |
| POST | `/api/tickets` | 建立工單（觸發 AI 分類 + 自動分派） |
| GET | `/api/tickets` | 查詢工單清單（分頁、排序、篩選） |
| GET | `/api/tickets/{id}` | 查詢單一工單詳情 |
| PUT | `/api/tickets/{id}/transition` | 狀態轉移（body 帶 toStatus、reason） |
| GET | `/api/tickets/{id}/transitions` | 查詢該工單的狀態轉移歷程 |
| GET | `/api/tickets/{id}/pauses` | 查詢該工單的停表歷程 |
| POST | `/api/work-closures` | 登記臨時停班（body 帶 startsAt、endsAt、reason） |
| GET | `/api/work-closures` | 查詢臨時停班（可依期間篩選，預設不含已取消） |
| POST | `/api/work-closures/{id}/cancel` | 取消誤登的臨時停班（寫入取消者與時間，不刪除） |

**權限：** 各端點依 4.1「角色與權限對照」。工單清單可依 5.3 的三個分數排序，沒有分數的排最後；回應只對 `ENGINEER`、`ADMIN` 提供分數，`EMPLOYEE` 也不能依分數排序。

**Jev 標記：** 工單清單與詳情只對 `ENGINEER`、`ADMIN` 提供 `needsEscalation`、`securityIncident`（值為 `true`、`false` 或 `null`）；清單可依這兩個標記篩選（`true` 只篩出已判定為是的工單），`EMPLOYEE` 不能依標記篩選。不新增端點；Jev 結果經 RabbitMQ 寫入，不提供寫入 API（見 5.2）。

**臨時停班 API 的權限：** 只限管理者角色（`ADMIN`）。`created_by`、`cancelled_by` 依 9.3 的操作者規則記錄；排在 Keycloak 整合與角色權限之後實作。

### 9.2 kb-service（port 8082）

| Method | Path | 說明 |
|---|---|---|
| GET | `/actuator/health` | 健康檢查 |
| POST | `/api/articles` | 新增知識庫文章 |
| GET | `/api/articles` | 查詢文章清單（分頁、分類篩選） |
| GET | `/api/articles/{id}` | 查詢單一文章 |
| PUT | `/api/articles/{id}` | 更新文章 |
| DELETE | `/api/articles/{id}` | 刪除文章 |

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
| 請求內容不合法 | 400 | `VALIDATION_FAILED` |
| 未帶 Token 或 Token 無效 | 401 | `UNAUTHORIZED` |
| 權限不足（含存取他人的工單、經 API 執行 Open → Assigned） | 403 | `FORBIDDEN` |

**操作者：** request body 不提供操作者欄位。Keycloak 整合後，經 API 的操作記錄 Token 的 `preferred_username`；系統動作記 `SYSTEM`。整合前的過渡作法為固定寫 `UNAUTHENTICATED`。3.2「誰能轉出」的權限檢查在 Keycloak 整合與角色權限時實作。

## 10. 修訂紀錄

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
