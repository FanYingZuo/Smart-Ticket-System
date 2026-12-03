# 進度表 — 智慧 IT 服務工單系統

> 最後更新：2026-12-04
> 標記 `【人工】` 的項目需要使用者本人操作（帳號、金鑰、外部服務），`/dispatch` 會跳過。
> 目標日期（自訂，不依賴任何外部審查節點）：骨架完成 11/15、主功能與 AI 整合完成 12/10、最終交付 12/20

## 總覽

| 階段 | 時間 | 重點 |
|---|---|---|
| 準備 | 11/3–11/8 | repo 建立、Docker Compose 骨架、Jev 實驗 |
| 骨架 | 11/9–11/15 | 2 個服務健康檢查、ER 與核心 Entity、架構文件定稿 |
| 主流程（第 1 週） | 11/16–11/22 | 工單主流程、五狀態機、兩個計時器、停表歷程 |
| 主流程（第 2 週） | 11/23–11/29 | Keycloak、第三方登入、RabbitMQ 通知、自動分派邏輯 |
| AI 整合 | 11/30–12/6 | Spring AI 四項、Chroma RAG、Jev 分派決策、Function Calling |
| 收尾（第一階段） | 12/7–12/10 | dashboard-service CQRS、Swagger、測試覆蓋、Demo 演練 |
| 最終交付 | 12/11–12/20 | 測試補強、文件定稿、RAG 對照報告、README、Demo 演練 |

## 準備階段（11/3–11/8）待辦

- [ ] 【人工】註冊 TypeSafe AI 取得 API Key（或先用匿名存取測試）
- [ ] 【人工】用 5–10 筆模擬工單測試 Jev 的分類準確率與延遲，記錄結果
- [x] 建立 GitHub repo（monorepo 結構）
- [x] Docker Compose 骨架：MySQL、RabbitMQ、Chroma、Keycloak 能一鍵啟動

## 骨架階段（11/9–11/15）待辦

- [x] 架構決策文件定稿（草案見 `docs/architecture.md`）
- [x] ticket-service、kb-service 可啟動並回應健康檢查端點
- [x] docker-compose.yml 能一鍵起服務與 DB，資料以 Volume 持久化
- [x] 核心 Entity 與 Repository，含至少一組關聯映射，有可用測試資料

## 主流程階段（11/16–12/10）待辦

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

### AI 整合（11/30–12/6）（目前階段）
- [x] Spring AI：Chat、PromptTemplate、Structured Output（TicketTriage）（ai-assist-service，OpenAI）
- [x] Spring AI：Function Calling
- [x] Chroma RAG (a)：kb-service 文章 CRUD API（見 architecture.md 9.2、4.1）
- [ ] Chroma RAG (b)：文章寫入 Chroma 與檢索 API，含索引同步與補索引機制（見 architecture.md 5.1）
- [ ] Chroma RAG (c)：問答 `POST /api/assistant/ask` 與來源引用（見 architecture.md 5.1）
- [ ] Chroma RAG (d)：相似歷史工單混合檢索，僅 `ENGINEER`、`ADMIN` 可引用（見 architecture.md 5.1；排在 (c) 之後）
- [ ] Jev (a) ticket-service 端：建單提交後發布「工單已建立」事件；消費「Jev 判斷結果」訊息，寫入三個分數與 `needs_escalation`、`security_incident`（不遞增 version、找不到工單記 WARN）；不需要 Jev API Key（見 architecture.md 5.2、8.1）
- [ ] Jev (b) ai-assist-service 端：消費建單事件，一次請求呼叫 Jev 兩個標記與三個分數，型別與範圍檢查、逾時、降級事件，門檻 0.7，發布結果訊息；測試用假伺服器，真實呼叫需 Jev API Key（見 architecture.md 5.2、5.3、6.3；排在 Jev (a) 之後）
- [ ] Jev (c) 問答把關：`POST /api/assistant/ask` 以 Jev 判斷檢索結果是否足以回答，失敗退回相關度門檻（見 architecture.md 5.4；排在 Chroma RAG (c) 之後）

### 收尾（12/7–12/10）
- [ ] dashboard-service CQRS 查詢端（SLA 達成率、工程師負載）
- [ ] Swagger UI 可瀏覽主要端點
- [ ] 測試覆蓋率達標
- [ ] 主流程 Demo 演練（含一次失敗情境）

## 最終交付（12/11–12/20）待辦

- [ ] 測試覆蓋率補強
- [ ] 架構決策文件最終版（心得與踩坑記錄）
- [ ] RAG 效果比較報告：至少 5 組問答有/無 RAG 對照
- [ ] README：架構圖、啟動步驟、環境變數說明、API 清單
- [ ] Docker Compose 一鍵啟動驗收
- [ ] Demo 與口頭介紹演練

## 風險提醒

- 主流程 + AI 整合是工作量最重的階段，要在 12/10 前完成
- 最後 10 天只留給補文件與修 bug，不要把功能拖到這裡做
- Jev 的 API 可用性與準確率需要儘早驗證，避免卡在 AI 整合階段才發現問題
