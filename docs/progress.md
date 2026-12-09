# 進度表 — 智慧 IT 服務工單系統

> 最後更新：2026-12-10
> 標記 `【人工】` 的項目需要使用者本人操作（帳號、金鑰、外部服務、手動設定、截圖、推送與 tag），`/dispatch` 會跳過。
> 標記 `【文件】` 的項目要修改 `docs/` 下的文件，須使用者明確要求才做；`/dispatch` 遇到時先詢問授權，再由總管撰寫，不交給 implementer。同時標 `【人工】【文件】` 的項目，由使用者操作取得資料，再由總管整理成文件。
> 自動化測試一律用假物件或本機假伺服器（architecture.md 第 10 節），因此「真實呼叫需要金鑰」的任務仍可派工；真實驗證另列為 `【人工】` 項目。
> 里程碑期限（作業規定，缺一個扣 5 分）：
> - m2：2026-12-10 23:59 前推送並打 tag `m2`。
> - m3：2026-12-20 23:59 前推送並打 tag `m3`。
> - m1 的 tag 已打。
>
> 目前階段內依列出的順序執行。本階段可自動化的項目都完成後，總管在收尾時把「目前階段」移到下一個階段。

## 總覽

| 階段 | 時間 | 重點 |
|---|---|---|
| 準備 | 11/3–11/8 | repo 建立、Docker Compose 骨架、Jev 實驗 |
| 骨架 | 11/9–11/15 | 2 個服務健康檢查、ER 與核心 Entity、架構文件定稿 |
| 主流程（第 1 週） | 11/16–11/22 | 工單主流程、五狀態機、兩個計時器、停表歷程 |
| 主流程（第 2 週） | 11/23–11/29 | Keycloak、第三方登入、RabbitMQ 通知、自動分派邏輯 |
| AI 整合 | 11/30–12/6 | Spring AI 四項、Chroma RAG (a)、Jev (a)；未完成項目於 12/7 移到下方兩個階段 |
| 里程碑二衝刺 | 12/7–12/10 | 工單查詢 API、AI 分類接入建單與 Client Credentials、ai-assist 容器化、RAG (b)(c)(d)、Swagger、JaCoCo 40%、JPA Auditing、dashboard CQRS、tag `m2` |
| 里程碑三 | 12/11–12/20 | Jev (b)(c)、7 天自動結案、覆蓋率 60%、README、架構文件 v2、RAG 對照報告、Compose 驗收、tag `m3` |

## 準備階段（11/3–11/8）待辦

- [x] 【人工】註冊 TypeSafe AI 取得 API Key（或先用匿名存取測試）（2026-12-07 起併入里程碑三的「Jev 真實呼叫實測」）
- [x] 【人工】用 5–10 筆模擬工單測試 Jev 的分類準確率與延遲，記錄結果（2026-12-07 起併入里程碑三的「Jev 真實呼叫實測」）
- [x] 建立 GitHub repo（monorepo 結構）
- [x] Docker Compose 骨架：MySQL、RabbitMQ、Chroma、Keycloak 能一鍵啟動

## 骨架階段（11/9–11/15）待辦

- [x] 架構決策文件定稿（草案見 `docs/architecture.md`）
- [x] ticket-service、kb-service 可啟動並回應健康檢查端點
- [x] docker-compose.yml 能一鍵起服務與 DB，資料以 Volume 持久化
- [x] 核心 Entity 與 Repository，含至少一組關聯映射，有可用測試資料

## 主流程階段（11/16–12/6）待辦

### 第 1 週（11/16–11/22）：工單主流程
- [x] Request ID：ticket-service、kb-service 支援 `X-Request-Id`，回應與 log 帶同一個 id（見 architecture.md 4.2）
- [x] 五狀態機（Open → Assigned → Pending → Resolved → Closed）
- [x] 非法轉移擋下，回傳明確錯誤碼
- [x] 兩個計時器（回應 / 解決）分開計算
- [x] Pending 停表與進出歷程
- [x] 狀態轉移加樂觀鎖（`@Version`）
- [x] 完整錯誤 log：ticket-service、kb-service 每個 400 以上回應記一行（方法、路徑、狀態、錯誤碼、原因），500 附堆疊，不含敏感資料，附測試（見 architecture.md 4.2「錯誤回應必有 log」與「敏感資料不進 log」）
- [x] log 分層保存與查詢：一般 30 天、重要 180 天，寫入 Docker Volume；提供以 request id 查詢的 PowerShell 指令並寫入 README（見 architecture.md 4.2「分層保存」「查詢方式」；排在完整錯誤 log 之後）

### 第 2 週（11/23–11/29）：安全與異步
- [x] Keycloak 整合：登入發 Token、API 驗證
- [x] 至少兩種角色權限區隔
- [x] 臨時停班登記：`work_closures` 表與管理 API（限管理者），計時扣除停班時段（見 architecture.md 3.3）
- [x] 【人工】建立 GitHub OAuth App，取得 Client ID 與 Secret
- [x] 【人工】在 Google Cloud Console 設定同意畫面並建立 OAuth 用戶端，取得 Client ID 與 Secret
- [x] 第三方登入（GitHub、Google）
- [x] RabbitMQ 異步通知流程，含消費失敗處理策略（死信佇列）
- [x] 系統自動分派邏輯（規則式備援先行）
- [x] 建單 API（`POST /api/tickets`，見 architecture.md 9.1）：同一交易內存單並呼叫 `AutoAssignmentService.assign()`，含 SLA due time 與驗證

### AI 整合（11/30–12/6）
- [x] Spring AI：Chat、PromptTemplate、Structured Output（TicketTriage）（ai-assist-service，OpenAI）
- [x] Spring AI：Function Calling
- [x] Chroma RAG (a)：kb-service 文章 CRUD API（見 architecture.md 9.2、4.1）
- [x] Jev (a) ticket-service 端：建單提交後發布「工單已建立」事件；消費「Jev 判斷結果」訊息，寫入三個分數與 `needs_escalation`、`security_incident`（不遞增 version、找不到工單記 WARN）；不需要 Jev API Key（見 architecture.md 5.2、8.1）
- 未完成的 Chroma RAG (b)(c)(d)、Jev (b)(c) 於 2026-12-07 依新的順序移到下方兩個階段。

## 里程碑二衝刺（12/7–12/10）

- [x] 【人工】在 `.env` 補上缺少的變數，讓 `docker compose up -d` 能啟動：
  - 目前缺 `NOTIFICATION_DB_PASSWORD`。
  - 之後的任務會再需要 `TICKET_SERVICE_CLIENT_SECRET`、`DASHBOARD_DB_PASSWORD`。
  - `.env.example` 也請手動補上假值；agent 無權讀寫 `.env*`。
- [x] 工單查詢 API：
  - 端點：`GET /api/tickets`（分頁、篩選、排序）、`GET /api/tickets/{id}`、`GET /api/tickets/{id}/transitions`、`GET /api/tickets/{id}/pauses`。
  - 權限：`EMPLOYEE` 只看自己開的工單，且回應不出現 Jev 的五個欄位；Jev 欄位的篩選與排序限 `ENGINEER`、`ADMIN`。
  - 分數排序時 NULL 一律排最後。用可攜的寫法：先依「是否為 NULL」排序，再依分數排序。以 H2 測試證明。
  - 檢查順序：多個業務角色 → 限定參數 403 → 參數值 400；排序方向的預設值依 9.1。
  - 規格見 architecture.md 9.1「工單查詢 API」、4.1、6.5。
- [x] AI 分類接入建單與服務間驗證（Client Credentials）：
  - Keycloak realm 檔：新增 confidential client `ticket-service`（只有 service account）與 realm 角色 `SERVICE`。secret 以 `${TICKET_SERVICE_CLIENT_SECRET}` 代入，compose 的 keycloak 與 ticket-service 傳入此變數（必填）。
  - ai-assist-service：
    - 新增 `POST /internal/triage`，只限 `SERVICE`。
    - `ai.triage.timeout` 改為 8 秒。
    - category 白名單新增 `OTHER`。
    - `POST /api/assistant/chat` 改為須帶一個業務角色。
  - ticket-service：
    - 以 `spring-boot-starter-oauth2-client` 取得 Token，取 Token 逾時 3 秒。
    - 在交易外呼叫分類，逾時 10 秒。成功時採用 AI 結果，失敗時退回請求的值。
  - README 補上「既有 realm 手動新增 client 與角色」的步驟。
  - 驗收以假伺服器測試為準。ai-assist-service 要到下一個任務才進 compose，在那之前 compose 環境中的建單一律退回請求的值並記 WARN，屬預期行為。
  - 規格見 architecture.md 4.1「服務帳號與服務間呼叫」、5.1「工單分類接入建單」「模型與已實作的部分」、8.1「分類欄位說明」。
- [x] 【人工】既有 Keycloak 的手動步驟（依 README）：在管理主控台新增 client `ticket-service`、角色 `SERVICE`，並把角色指派給服務帳號。在上一個任務完成後做。
- [x] ai-assist-service 容器化與日誌：
  - Dockerfile。
  - compose 服務：
    - 容器內 8080（傳入 `AI_ASSIST_PORT=8080`），對應主機 8084。
    - healthcheck、log Volume `smart-ticket-ai-assist-logs`。
    - 傳入 `KEYCLOAK_ISSUER_URI`、`KEYCLOAK_JWK_SET_URI`、`TICKET_SERVICE_URL=http://ticket-service:8080`、`OPENAI_API_KEY`。
    - ticket-service 傳入 `AI_ASSIST_URL=http://ai-assist-service:8080`。
  - 錯誤 log 與分層保存，比照 ticket-service；`scripts/find-log.ps1` 納入。
  - 未設定 `OPENAI_API_KEY` 時仍可啟動：目前金鑰預設為空字串，Spring AI 啟動會失敗，改用非空的佔位預設值。
  - README 的服務與連接埠表。
  - 規格見 architecture.md 2.1、4.2、第 10 節。
- [x] Chroma RAG (b) 索引與檢索（kb-service）：
  - 第一步實測 Spring AI 1.0.0 與 Chroma 1.5.9 的相容性。需要能啟動 Chroma；做不到時先以假伺服器完成實作，實測改由下方【人工】項目補做，並記入 log。
  - collection `smart_ticket_kb`（cosine），切段與 metadata。
  - 文章異動時同步索引，失敗記 ERROR。
  - `POST /api/kb/search`：依角色做 Metadata Filtering，`EMPLOYEE` 只搜文章；濾掉已刪文章；錯誤碼 `KB_SEARCH_UNAVAILABLE`。
  - `POST /api/kb/reindex`：限 `ADMIN`。啟動時若沒有文章向量就補索引，Chroma 未就緒時重試。
  - 啟動不依賴 Chroma：向量庫延後到第一次使用時才初始化，collection 不存在時自動建立。
  - metadata 的 `category` 為 null 時省略。
  - `data.sql` 改為 `articles` 表為空時才插入。
  - compose：kb-service 傳入 `OPENAI_API_KEY`、`CHROMA_URL=http://chroma:8000`，不 `depends_on` chroma。
  - 規格見 architecture.md 5.1「RAG 索引與檢索」、8.5、9.2。
- [x] Chroma RAG (c) 問答（ai-assist-service）：
  - `POST /api/assistant/ask`：轉傳使用者 Token 呼叫搜尋，相關度門檻 0.4、Top-K 4，低於門檻不呼叫模型。
  - 回應 `answered`、`answer`、`sources`、`judgedBy`；`ADMIN` 可帶 `useRag=false`。
  - 錯誤碼 `KB_SERVICE_UNAVAILABLE`、`AI_UNAVAILABLE`。
  - compose：ai-assist-service 傳入 `KB_SERVICE_URL=http://kb-service:8080`。
  - 規格見 architecture.md 5.1「RAG 問答」、9.4。
- [x] Swagger UI 與 JaCoCo：
  - SpringDoc 2.6.x：ticket、kb、ai-assist 三個服務，Swagger UI 不需 Token，Bearer scheme，主要端點有說明、範例與錯誤碼。
  - JaCoCo 報告；各模組行覆蓋率 ≥ 40%，以 `mvn -q verify` 檢查門檻。
  - 門檻設定完成後，之後每個任務的驗證都改跑 `mvn -q verify`（CLAUDE.md「驗證」）。
  - 規格見 architecture.md 第 10 節。
- [x] JPA Auditing：
  - `@EnableJpaAuditing`，時間取 Asia/Taipei。
  - kb-service 的 `articles.created_at`、`updated_at` 與 ticket-service 的 `tickets.updated_at` 改由 Auditing 維護。
  - `tickets.created_at` 不變。
  - 規格見 architecture.md 第 10 節、6.5、8.1、8.2。
- [x] dashboard-service CQRS：
  - 新模組：Dockerfile、compose（8085），log 分層，find-log 納入。
  - 資料庫：init-db 建立 `dashboard_db` 與帳號 `dashboard`，密碼 `DASHBOARD_DB_PASSWORD` 必填。
  - ticket-service 端：`ticket.status.changed` 加上提交後的工單快照與 version；轉派改為發布 `ticket.reassigned`。
  - 讀取模型 `ticket_sla_views`，以版本丟棄舊事件。
  - `GET /api/dashboard/sla`、`GET /api/dashboard/engineer-load`，限 `ADMIN`。
  - SpringDoc 與 JaCoCo 比照其他服務。
  - README 補上服務表與「既有 Volume 手動建庫」的步驟。
  - 規格見 architecture.md 8.4、9.5、9.6、2.1、4.2。
- [x] 【人工】既有 MySQL 的手動步驟（依 README）：建立 `dashboard_db` 與帳號 `dashboard`，並在 `.env` 設定 `DASHBOARD_DB_PASSWORD`。在上一個任務完成後做。
- [x] Chroma RAG (d) 相似歷史工單：
  - ticket-service：轉為 CLOSED 提交後發布 `ticket.closed`。
  - kb-service：以 `kb.ticket-closed` 消費並寫入 `sourceType=TICKET` 的向量（冪等），失敗時重試後進死信。
  - 以測試證明 `EMPLOYEE` 搜不到工單、`ENGINEER` 搜得到。
  - 規格見 architecture.md 5.1「相似歷史工單」、9.6。
- [x] 【人工】設定 `OPENAI_API_KEY` 後實測：
  - 建單時的 AI 分類、文章索引與搜尋、問答各一次。
  - 若 RAG (b) 未能實測 Chroma 相容性，在此補做。
  - 結果記入 docs/log.md。
- [x] 【人工】m2 Demo 演練，內容須包含：
  - 主流程：開單 → 指派 → 處理 → 結單。
  - 一次失敗情境，例如 AI 逾時退回、消費失敗進死信佇列。
  - 一次 Structured Output、一次 Function Calling。
  - RAG 問答與來源。
  - Swagger UI。
- [x] 【人工】12/10 23:59 前推送並打 tag `m2`：`git push origin main`、`git tag m2`、`git push origin m2`

## 里程碑三（12/11–12/20）（目前階段）

- [x] Jev (b) ai-assist-service 端：
  - 消費 `ticket.created`，一次請求取得兩個標記與三個分數，型別與範圍檢查，門檻 0.7，逾時 10 秒。
  - 降級事件；未設定 `JEV_API_KEY` 時送出全 `null` 並記降級事件。
  - 發布 `ticket.jev.result`。
  - 測試用假伺服器。派工前先告知使用者：真實呼叫需要 Jev API Key，派工本身不需要。
  - 規格見 architecture.md 5.2「實作方式」、5.3、6.3。
- [x] 7 天自動結案：
  - 每 10 分鐘掃描 Resolved 超過 168 小時（嚴格大於）的工單，逐張以獨立交易轉為 Closed。
  - `changed_by` 為 `SYSTEM`，發布 `ticket.status.changed` 與 `ticket.closed`。
  - 時間以 `Clock` 測試。
  - 規格見 architecture.md 3.2「7 天自動結案」。
- [x] Jev (c) 問答把關：
  - `POST /api/assistant/ask` 以 Jev 判斷檢索結果是否足以回答，逾時 5 秒。
  - 判斷的對象是全部 Top-K 結果；可以回答時，交給模型與列為來源的也是這同一組，不再套相關度門檻。
  - 失敗時退回相關度門檻，`judgedBy` 為 `THRESHOLD`，並記降級事件。
  - 規格見 architecture.md 5.4。
- [x] 測試覆蓋率：各模組行覆蓋率 ≥ 60%，`jacoco:check` 門檻調為 0.60（見 architecture.md 第 10 節）
- [x] README 定稿：架構圖、啟動步驟、環境變數表、服務與連接埠表、API 清單、JaCoCo 覆蓋率摘要、既有環境的手動步驟（見 architecture.md 第 10 節）
- [x] 【文件】架構文件 v2：在 architecture.md 新增「實作心得與踩雷」「資料一致性策略」「已知弱點與改進方向」（見 architecture.md 第 10 節）
- [x] 【人工】【文件】RAG 效果比較 `docs/rag-eval.md`：
  - 至少 5 組有、無 RAG 的對照。
  - 記錄 chunk size、Top-K、門檻的調整，調整後的值回寫 architecture.md 5.1。
  - 需要 `OPENAI_API_KEY`、執行中的環境與使用者的 Token（測試帳號的密碼在 `.env`，agent 讀不到）。由使用者執行查詢，總管整理成文件。
- [x] 【人工】Compose 驗收（做法見 architecture.md 第 10 節）：
  - 先 `docker compose stop` 停止既有專案。
  - 再以新的 compose project 名稱一鍵啟動，確認各服務 healthy、主流程走通，結果記入 docs/log.md。
  - 資料 Volume 是新的，log Volume 沿用既有的；不刪除任何 Volume。
- [x] 【人工】Swagger UI 截圖放到 `docs/images/`
- [x] 【人工】Jev 真實呼叫實測（需 `JEV_API_KEY`），取代準備階段的兩項 Jev 項目：
  - 確認請求與回應格式、逾時、準確率。
  - 結果回寫 architecture.md 5.2、5.3 與第 7 節。
- [ ] 【人工】15 分鐘 Demo 與口頭介紹演練
- [x] 【人工】12/20 23:59 前推送並打 tag `m3`：`git push origin main`、`git tag m3`、`git push origin m3`

## 風險提醒

- m2 期限為 12/10 23:59。作業要求的項目排在前面：查詢 API、AI 分類接入、RAG、Swagger、覆蓋率。dashboard 與 RAG (d) 排在最後，時間不夠時先保住前面的項目，再決定是否延到 m3。
- 新的環境變數、Keycloak client、資料庫都需要使用者手動處理既有環境（見各【人工】項目），請提早做；`.env` 缺值時 compose 整個無法啟動。
- Jev 已於 2026-12-10 實測（architecture.md 5.2、5.3）；樣本小，問答把關的延遲未另外量測。
- 最後幾天只留給補文件與修 bug，不要把功能拖到這裡做。
