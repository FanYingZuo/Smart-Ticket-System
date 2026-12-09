# 智慧 IT 服務工單系統

企業內部 IT 支援平台。員工開單描述問題，系統自動分類、分派；工程師處理工單直到結案；主管透過儀表板檢視 SLA 達成率與工程師負載。AI 參與兩個環節：以 Spring AI（OpenAI）做工單分類、RAG 問答與對話式轉派；以 Jev（TypeSafe AI）做建單後的例外標記與打分，以及問答時對檢索結果的把關。

這是一個 Monorepo：五個 Spring Boot 服務（Java 17、Spring Boot 3.3.5）加上 MySQL、RabbitMQ、Chroma、Keycloak，以 Docker Compose 一鍵啟動。設計決策與完整規格見 [`docs/architecture.md`](docs/architecture.md)。

> **驗證狀態（誠實聲明）**
>
> - 已驗證：自動化測試（H2 資料庫與本機假伺服器）全數通過，各模組行覆蓋率與門檻見「[7.2 JaCoCo 覆蓋率摘要](#72-jacoco-覆蓋率摘要)」。
> - **尚未實測**：
>   - 「30 分鐘內跑起來」的目標：2026-12-10 已在全新資料 Volume 上完成 Compose 驗收（主流程走通），但使用了既有的映像快取，未在乾淨機器上計時。
>   - OpenAI、Jev 的長時間與大量呼叫：2026-12-10 只以少量資料實測過分類、embedding、問答、對話與 Jev 判斷（Jev 準確率僅 10 筆自擬資料，問答把關的延遲未另外量測）。
>   - 以第三方登入（GitHub、Google）取得的 Token 呼叫本系統 API（細節見「[5.5 第三方登入](#55-第三方登入)」）。
>   - 7 天自動結案的候選查詢只在 H2 測試過，尚未在真實 MySQL 上觀察。
>   - Keycloak 管理主控台的選單與欄位名稱，本文件未逐項對照實際畫面。
> - 覆蓋率與自動化測試不涵蓋真實 MySQL、RabbitMQ、Chroma、Keycloak、OpenAI、Jev 的整合，這些只能靠 Compose 驗收與人工實測。

## 專案亮點

### Jev：用「判斷模型」補上大型語言模型

大型語言模型負責產生回答，Jev（TypeSafe AI）負責做判斷，直接回傳機率與分數。

- **用在三處**：建單後標記「需要主管介入」與「疑似資安事件」、替工單打處理難度／緊急程度／影響範圍三個分數、問答前判斷檢索到的資料是否足以回答。
- **回傳數值而非文字**：可做型別與範圍檢查，標記門檻（0.7）由系統設定控制；一次請求同時回答多個題目。
- **只輔助、不代為決定**：Jev 的結果只用於標記、打分與問答把關，不自動改派或轉移狀態。
- **失敗可降級**：Jev 不可用時，標記與分數存 `null`（表示「未判斷」而非「否」），工單照常建立；問答退回相關度門檻。
- **實測（2026-12-10，10 筆自擬工單）**：主管介入與資安事件各 10/10 符合預期；分數平均絕對誤差 0.21～0.44（最大 1.69）；單次呼叫延遲中位數 0.24 秒、最大 0.39 秒。樣本小、預期答案由本專案自訂，僅供初步參考（見 [`docs/architecture.md`](docs/architecture.md) 5.3）。
- **實作心得**：真實格式與原先依概念實作的格式不同（`score` 題必須帶 `criteria`，分數由 0 起算），實測發現後已修正（architecture.md 5.2、11.6）。

### Request ID：跨服務追蹤一個請求

每個回應都帶 `X-Request-Id`，呼叫端也可自行指定；同一個 id 會隨 HTTP 呼叫與 RabbitMQ 事件傳到下游服務。出錯時一個指令就能查出五個服務中屬於這次請求的紀錄（見「[8.1 日誌](#81-日誌)」）：

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\find-log.ps1 <request id>
```

### RAG：有依據才回答

回答附上知識庫來源，資料不足時回「找不到」並建議開單。有、無 RAG 的對照見 [`docs/rag-eval.md`](docs/rag-eval.md)。

## 目錄

- [專案亮點](#專案亮點)
- [1. 系統概覽](#1-系統概覽)
  - [1.1 服務與連接埠](#11-服務與連接埠)
  - [1.2 架構圖](#12-架構圖)
  - [1.3 技術棧](#13-技術棧)
  - [1.4 專案結構](#14-專案結構)
- [2. 快速啟動](#2-快速啟動)
  - [2.1 前置需求](#21-前置需求)
  - [2.2 啟動步驟](#22-啟動步驟)
  - [2.3 啟動後可存取的網址](#23-啟動後可存取的網址)
- [3. 環境變數與設定](#3-環境變數與設定)
  - [3.1 必填變數](#31-必填變數)
  - [3.2 選填變數](#32-選填變數)
  - [3.3 compose 已固定傳入的變數](#33-compose-已固定傳入的變數)
  - [3.4 可調整的應用程式設定](#34-可調整的應用程式設定)
  - [3.5 規則式自動分派與工作日曆設定](#35-規則式自動分派與工作日曆設定)
- [4. 使用系統](#4-使用系統)
  - [4.1 本機開發時取得 Token](#41-本機開發時取得-token)
  - [4.2 Swagger UI](#42-swagger-ui)
  - [4.3 API 清單](#43-api-清單)
- [5. 身分驗證與授權](#5-身分驗證與授權)
  - [5.1 驗證方式](#51-驗證方式)
  - [5.2 角色權限](#52-角色權限)
  - [5.3 realm 設定](#53-realm-設定)
  - [5.4 服務帳號與 AI 分類](#54-服務帳號與-ai-分類)
  - [5.5 第三方登入](#55-第三方登入)
- [6. 事件與 AI 流程](#6-事件與-ai-流程)
  - [6.1 事件總表](#61-事件總表)
  - [6.2 異步通知](#62-異步通知)
  - [6.3 Jev 判斷結果](#63-jev-判斷結果)
  - [6.4 已結案工單收錄與 RAG 問答](#64-已結案工單收錄與-rag-問答)
  - [6.5 7 天自動結案](#65-7-天自動結案)
- [7. 測試與覆蓋率](#7-測試與覆蓋率)
  - [7.1 執行測試](#71-執行測試)
  - [7.2 JaCoCo 覆蓋率摘要](#72-jacoco-覆蓋率摘要)
- [8. 維運](#8-維運)
  - [8.1 日誌](#81-日誌)
  - [8.2 停止與清除](#82-停止與清除)
  - [8.3 疑難排解](#83-疑難排解)
- [9. 既有環境的手動步驟](#9-既有環境的手動步驟)

## 1. 系統概覽

### 1.1 服務與連接埠

| 服務 | 主機連接埠 | 資料庫 | 資料庫帳號 | 說明 |
|---|---|---|---|---|
| ticket-service | 8081 | `ticket_db` | `app` | 工單生命週期、狀態機、SLA 計時（工作日曆、停表歷程）、臨時停班登記、規則式自動分派、工單查詢（分頁、排序、篩選）、轉派、7 天自動結案。建單時呼叫 ai-assist-service 做 AI 分類；發布工單事件，並消費 Jev 判斷結果寫入工單的標記與分數 |
| kb-service | 8082 | `kb_db` | `app` | 知識庫文章 CRUD；以 Chroma 建立文章與已結案工單的向量索引（OpenAI embedding）；`POST /api/kb/search` 向量搜尋（依角色做 Metadata Filtering）、`POST /api/kb/reindex` 補索引；消費 `ticket.closed` 收錄已結案工單 |
| notification-service | 8083 | `notification_db` | `notification` | 消費工單狀態轉移事件，寫入通知歷程（見「[6.2 異步通知](#62-異步通知)」）。沒有業務 HTTP API，只有 `/actuator/health` |
| ai-assist-service | 8084 | 無 | — | 工單分類（`POST /internal/triage`，Structured Output）、RAG 問答（`POST /api/assistant/ask`，含 Jev 問答把關）、對話式轉派（`POST /api/assistant/chat`，Function Calling）。消費 `ticket.created`，呼叫 Jev 做例外標記與打分，發布 `ticket.jev.result`。沒有資料庫 |
| dashboard-service | 8085 | `dashboard_db` | `dashboard` | CQRS 查詢端：消費工單事件建立讀取模型 `ticket_sla_views`，提供 SLA 達成率與工程師負載（只限 `ADMIN`） |
| MySQL 8.0 | 3306 | 上列各庫與 `keycloak_db` | 各庫帳號見本表；Keycloak 為 `keycloak` | 關聯式資料庫 |
| RabbitMQ 4.4.1 | 5672（AMQP）、15672（管理介面） | — | `app` | 訊息佇列（含管理介面） |
| Chroma 1.5.9 | 8000 | `chroma-data` Volume | — | 向量資料庫（知識庫向量索引） |
| Keycloak 26.8.2 | 8080（只綁 127.0.0.1） | `keycloak_db` | `keycloak` | 身分提供者（登入、發放 Token、角色管理、第三方登入） |

- 各業務服務在容器內都聽 8080，由 docker-compose 對應到上表的主機連接埠。每個服務都有不需 Token 的 `/actuator/health`，也是 compose 的 healthcheck。
- ticket-service 與 kb-service 共用 `app` 帳號，這個帳號對 `ticket_db`、`kb_db` 兩個資料庫都有權限（既有設計，已知弱點）；「服務不直接讀對方資料庫」目前只靠程式遵守。
- 本 compose 僅供本機開發使用：MySQL、RabbitMQ、Chroma 的連接埠綁定在主機所有網卡，Chroma 本身沒有驗證；Keycloak 只綁 `127.0.0.1`。不要在不受信任的網路上直接使用。

### 1.2 架構圖

**圖一：元件與同步呼叫**

```mermaid
flowchart LR
    user["使用者或 API 用戶端"]

    subgraph apps["業務服務（容器內皆聽 8080）"]
        ticket["ticket-service<br/>主機 8081"]
        kb["kb-service<br/>主機 8082"]
        notif["notification-service<br/>主機 8083"]
        aiassist["ai-assist-service<br/>主機 8084"]
        dashboard["dashboard-service<br/>主機 8085"]
    end

    keycloak["Keycloak<br/>主機 8080（只綁 127.0.0.1）"]
    rabbit["RabbitMQ<br/>主機 5672 與 15672"]
    chroma[("Chroma<br/>主機 8000")]

    subgraph mysql["MySQL 8.0（主機 3306）"]
        ticketdb[("ticket_db")]
        kbdb[("kb_db")]
        notifdb[("notification_db")]
        dashdb[("dashboard_db")]
        keycloakdb[("keycloak_db")]
    end

    subgraph external["外部服務（需自備金鑰，選填）"]
        openai["OpenAI<br/>chat 與 embedding"]
        jev["Jev（TypeSafe AI）<br/>api.typesafe.ai"]
    end

    user -->|"登入、取得 Token"| keycloak
    user -->|"HTTP + Bearer Token"| ticket
    user --> kb
    user --> aiassist
    user --> dashboard

    ticket -->|"Client Credentials 取得服務 Token"| keycloak
    ticket -->|"POST /internal/triage<br/>建單時 AI 分類"| aiassist
    aiassist -->|"POST /api/kb/search<br/>轉傳使用者 Token"| kb
    aiassist -->|"PUT /api/tickets/{id}/assign<br/>對話式轉派，轉傳使用者 Token"| ticket

    aiassist -->|"分類、對話、問答（chat 模型）"| openai
    kb -->|"embedding"| openai
    aiassist -->|"例外標記、打分、問答把關"| jev
    kb -->|"向量索引與檢索（Chroma v2 REST）"| chroma

    ticket --> ticketdb
    kb --> kbdb
    notif --> notifdb
    dashboard --> dashdb
    keycloak --> keycloakdb

    apps -.->|"非同步事件，見圖二"| rabbit
```

**圖二：RabbitMQ 事件流**

```mermaid
flowchart LR
    ticket["ticket-service"]
    aiassist["ai-assist-service"]
    notif["notification-service"]
    dashboard["dashboard-service"]
    kb["kb-service"]

    subgraph rmq["RabbitMQ"]
        ex{{"exchange ticket.events（topic）"}}
        q1["notification.ticket-status-changed"]
        q2["dashboard.ticket-events"]
        q3["ai-assist.ticket-created"]
        q4["kb.ticket-closed"]
        q5["ticket.jev-result"]
        dlx{{"exchange ticket.events.dlx（direct）"}}
        dlq["死信佇列<br/>notification.ticket-status-changed.dlq<br/>dashboard.ticket-events.dlq<br/>ai-assist.ticket-created.dlq<br/>kb.ticket-closed.dlq<br/>ticket.jev-result.dlq"]
    end

    ticket -->|"ticket.status.changed<br/>ticket.reassigned<br/>ticket.created<br/>ticket.closed"| ex
    aiassist -->|"ticket.jev.result"| ex

    ex -->|"ticket.status.changed"| q1
    ex -->|"ticket.status.changed<br/>ticket.reassigned"| q2
    ex -->|"ticket.created"| q3
    ex -->|"ticket.closed"| q4
    ex -->|"ticket.jev.result"| q5

    q1 --> notif
    q2 --> dashboard
    q3 --> aiassist
    q4 --> kb
    q5 --> ticket

    q1 -.-> dlx
    q2 -.-> dlx
    q3 -.-> dlx
    q4 -.-> dlx
    q5 -.-> dlx
    dlx -->|"消費失敗或毒訊息"| dlq
```

說明：

- 圖中就是系統的全部元件：沒有 API Gateway、服務註冊中心，也沒有前端（realm 內的 `smart-ticket-web` client 為日後前端預留）。
- 圖一的實線是同步呼叫（HTTP 或資料庫連線）。使用者呼叫四個有業務 API 的服務時帶 Keycloak 發出的 Token；這四個服務（ticket、kb、ai-assist、dashboard）以 Keycloak 的 JWK 公鑰驗證 JWT，notification-service 沒有業務 API，不驗證。
- 系統發起的呼叫（建單時的 AI 分類）用服務帳號的 Client Credentials Token；代使用者執行的呼叫（問答檢索、對話式轉派）轉傳使用者的 Token（見「[5.4 服務帳號與 AI 分類](#54-服務帳號與-ai-分類)」）。
- OpenAI 與 Jev 是選填的外部服務；沒有金鑰時服務照常啟動，AI 功能降級（見「[3.2 選填變數](#32-選填變數)」）。
- 圖二的佇列由各消費端自己宣告，exchange 由發布端與消費端宣告（參數相同）。事件總表、失敗處理與各流程見「[6. 事件與 AI 流程](#6-事件與-ai-流程)」。
- ticket-service 的 7 天自動結案、啟動補分派與 kb-service 的啟動補索引都在服務內部執行，圖上不另畫。

### 1.3 技術棧

- Java 17 + Spring Boot 3.3.5（Maven 多模組）
- Spring Data JPA + MySQL 8.0
- Spring Boot Actuator（健康檢查）
- Spring Security OAuth2 Resource Server（驗證 Keycloak 的 JWT）
- Spring Security OAuth2 Client（ticket-service 以 Client Credentials 取得服務身分 Token）
- Spring AMQP + RabbitMQ 4.4（事件發布與消費、重試與死信佇列）
- Spring AI 1.0.0（OpenAI）：ai-assist-service 使用 chat 模型（Structured Output 分類、Function Calling 對話式轉派、RAG 問答）；kb-service 只使用 embedding（`text-embedding-3-small`）
- Chroma 1.5.9 向量庫：kb-service 以自寫的 Spring AI `VectorStore` 實作直接呼叫 Chroma v2 REST（單一 collection `smart_ticket_kb`，cosine 距離）。Spring AI 1.0.0 原生的 Chroma 向量庫與 Chroma 1.5.9 不相容，詳見 [`docs/architecture.md`](docs/architecture.md) 5.1「實作定案」
- Jev（TypeSafe AI，經 HTTP 呼叫；ai-assist-service）：建單後的例外標記與打分、問答把關
- Keycloak 26.8.2（OIDC；GitHub、Google 第三方登入）
- SpringDoc OpenAPI 2.6.0（Swagger UI）
- JaCoCo 0.8.12（覆蓋率報告與門檻）
- Docker + Docker Compose（multi-stage build）
- Lombok

### 1.4 專案結構

```
├── pom.xml                  # Maven 父 POM（五個模組、JaCoCo 設定）
├── docker-compose.yml       # 一鍵啟動
├── .env.example             # 環境變數範本（複製成 .env，.env 已列入 .gitignore）
├── init-db/                 # MySQL 初始化腳本（建立各資料庫與帳號）
├── keycloak/                # Keycloak realm 設定（啟動時自動匯入）
├── scripts/                 # 工具腳本（find-log.ps1：以 request id 查 log）
├── ticket-service/          # 工單服務
├── kb-service/              # 知識庫服務
├── notification-service/    # 異步通知服務（消費工單事件）
├── ai-assist-service/       # AI 輔助服務（分類、RAG 問答、對話式轉派、Jev）
├── dashboard-service/       # 主管儀表板（SLA 達成率、工程師負載；消費工單事件）
├── docs/
│   ├── architecture.md      # 架構決策與規格
│   ├── checklist.md         # 驗收檢查清單
│   ├── progress.md          # 規劃排程與待辦
│   └── log.md               # 開發討論紀錄
├── CLAUDE.md                # AI 協作規範（與系統執行無關）
└── .claude/                 # AI 協作角色與指令設定（與系統執行無關）
```

每個服務目錄都有 `Dockerfile`、`pom.xml` 與 `src/`。

## 2. 快速啟動

目標：沒看過本專案的人，可以在 30 分鐘內把系統跑起來（此目標尚未在全新環境實測）。

### 2.1 前置需求

- **Docker**，含 Docker Compose v2（使用 `docker compose` 指令）。同時會執行 9 個容器（五個 Java 服務、MySQL、RabbitMQ、Chroma、Keycloak），請確認 Docker 分配到足夠的記憶體（具體需求未量測）。
- **主機連接埠未被占用**：3306、5672、15672、8000、8080、8081、8082、8083、8084、8085。
- 只有要在本機執行測試或建置時才需要：
  - **JDK 17**（`pom.xml` 的 `java.version` 為 17）。
  - **Maven 3.9.x**（映像檔建置使用 `maven:3.9-eclipse-temurin-17-alpine`）。
- 選用：
  - `OPENAI_API_KEY`、`JEV_API_KEY`：啟用 AI 功能（見「[3.2 選填變數](#32-選填變數)」）。
  - GitHub、Google 的 OAuth 用戶端：啟用第三方登入（見「[5.5 第三方登入](#55-第三方登入)」）。
- 本文的 PowerShell 指令以 Windows PowerShell 5.1 為準。

### 2.2 啟動步驟

1. 取得程式碼並進入專案根目錄。

2. 建立本機環境變數檔（`.env` 已列入 `.gitignore`，不會進入版本控制）：

   ```bash
   cp .env.example .env
   ```

3. 編輯 `.env`，填入「[3.1 必填變數](#31-必填變數)」列出的全部變數。共 15 個，缺少任何一個、或為空，`docker compose` 都會直接報錯並停止。只放本機使用的密碼，不要 commit。`.env.example` 若缺少表中的變數，請自行補上。填寫的欄位如下（只列名稱，值請自行設定）：

   ```
   MYSQL_ROOT_PASSWORD=
   DB_APP_PASSWORD=
   KEYCLOAK_DB_PASSWORD=
   NOTIFICATION_DB_PASSWORD=
   DASHBOARD_DB_PASSWORD=
   RABBITMQ_PASSWORD=
   KEYCLOAK_ADMIN_PASSWORD=
   KEYCLOAK_TEST_EMPLOYEE_PASSWORD=
   KEYCLOAK_TEST_ENGINEER_PASSWORD=
   KEYCLOAK_TEST_ADMIN_PASSWORD=
   TICKET_SERVICE_CLIENT_SECRET=
   GITHUB_CLIENT_ID=
   GITHUB_CLIENT_SECRET=
   GOOGLE_CLIENT_ID=
   GOOGLE_CLIENT_SECRET=
   ```

   - 密碼請只用英數字；含單引號或反斜線會破壞資料庫初始化 SQL。
   - 不要使用公開範例值當密碼；`TICKET_SERVICE_CLIENT_SECRET` 請自行產生一段夠長的隨機英數字。
   - 只想執行系統、不使用第三方登入時，四個 `GITHUB_*`、`GOOGLE_*` 變數填任意非空的假值（例如 `placeholder`）即可啟動；第三方登入按鈕仍會顯示，但無法登入成功。注意 realm 匯入時就會代入這些假值，之後只在 `.env` 改成真值不會生效，處理方式見「[第三方登入的既有 realm 處理](#第三方登入的既有-realm-處理)」。
   - AI 功能的金鑰（`OPENAI_API_KEY`、`JEV_API_KEY`）是選填，沒填也能啟動，見「[3.2 選填變數](#32-選填變數)」。

4. 建置並啟動所有服務：

   ```bash
   docker compose up --build
   ```

   要在背景執行時加上 `-d`（`docker compose up --build -d`）。

5. 確認所有容器都是 `healthy`：

   ```bash
   docker compose ps
   ```

   - 第一次啟動需要下載與建置映像檔，約 5–10 分鐘（視網路與機器）。
   - Keycloak 第一次啟動要在 MySQL 建立全部資料表，開發機實測約 297 秒才顯示 `healthy`（compose 的健康檢查寬限期為 600 秒）；期間為 `health: starting`，屬正常現象。
   - 兩者合計的預估約 10–15 分鐘，尚未在全新 clone 上實測。

6. 做健康檢查（預期都回傳 `{"status":"UP"}`；Windows PowerShell 的 `curl` 是 `Invoke-WebRequest` 的別名，請改用 `curl.exe`）：

   ```bash
   curl -f http://localhost:8081/actuator/health   # ticket-service
   curl -f http://localhost:8082/actuator/health   # kb-service
   curl -f http://localhost:8083/actuator/health   # notification-service
   curl -f http://localhost:8084/actuator/health   # ai-assist-service
   curl -f http://localhost:8085/actuator/health   # dashboard-service
   ```

7. 取得 Token 並呼叫 API：見「[4.1 本機開發時取得 Token](#41-本機開發時取得-token)」與「[4.2 Swagger UI](#42-swagger-ui)」。

首次啟動時會自動建立的資料：

- ticket-service 寫入 5 筆測試工單（`data.sql`，開單人為 `test-employee`）。
- kb-service 在 `articles` 表為空時寫入種子文章，並在向量庫沒有任何文章向量時於背景補索引；補索引需要有效的 `OPENAI_API_KEY`，否則記 ERROR，之後可由 `ADMIN` 呼叫 `POST /api/kb/reindex` 修復。
- Keycloak 匯入 `smart-ticket` realm，含三個測試帳號（`test-employee`、`test-engineer`、`test-admin`，密碼取自 `.env`）。

### 2.3 啟動後可存取的網址

- ticket-service 健康檢查：http://localhost:8081/actuator/health
- kb-service 健康檢查：http://localhost:8082/actuator/health
- notification-service 健康檢查：http://localhost:8083/actuator/health
- ai-assist-service 健康檢查：http://localhost:8084/actuator/health
- dashboard-service 健康檢查：http://localhost:8085/actuator/health
- Swagger UI：見「[4.2 Swagger UI](#42-swagger-ui)」
- RabbitMQ 管理介面：http://localhost:15672（帳號 `app`，密碼見 `.env` 的 `RABBITMQ_PASSWORD`）
- Keycloak 管理主控台：http://localhost:8080/admin（帳號 `admin`，密碼見 `.env` 的 `KEYCLOAK_ADMIN_PASSWORD`）
- Chroma 心跳檢查：http://localhost:8000/api/v2/heartbeat

## 3. 環境變數與設定

### 3.1 必填變數

下列 15 個變數是 `docker-compose.yml` 中所有 `${VAR:?...}` 形式的變數：缺少或為空時，`docker compose` 會直接報錯並停止（compose 對整份檔案做變數代入，連 `docker compose up -d mysql` 這類單一服務的指令也一樣）。

| 變數 | 用途 | 使用者 |
|---|---|---|
| `MYSQL_ROOT_PASSWORD` | MySQL root 密碼 | mysql |
| `DB_APP_PASSWORD` | MySQL 業務服務帳號 `app` 的密碼（授權 `ticket_db`、`kb_db`） | mysql、ticket-service、kb-service |
| `KEYCLOAK_DB_PASSWORD` | MySQL 的 Keycloak 專屬帳號 `keycloak` 的密碼（只授權 `keycloak_db`） | mysql、keycloak |
| `NOTIFICATION_DB_PASSWORD` | MySQL 的 notification-service 專屬帳號 `notification` 的密碼（只授權 `notification_db`） | mysql、notification-service |
| `DASHBOARD_DB_PASSWORD` | MySQL 的 dashboard-service 專屬帳號 `dashboard` 的密碼（只授權 `dashboard_db`） | mysql、dashboard-service |
| `RABBITMQ_PASSWORD` | RabbitMQ 使用者 `app` 的密碼 | rabbitmq，以及連線 RabbitMQ 的 ticket-service、kb-service、notification-service、ai-assist-service、dashboard-service |
| `KEYCLOAK_ADMIN_PASSWORD` | Keycloak 初始管理員 `admin` 的密碼 | keycloak |
| `KEYCLOAK_TEST_EMPLOYEE_PASSWORD` | 測試帳號 `test-employee`（`EMPLOYEE`）的密碼 | keycloak（匯入 realm 時代入） |
| `KEYCLOAK_TEST_ENGINEER_PASSWORD` | 測試帳號 `test-engineer`（`ENGINEER`）的密碼 | keycloak（匯入 realm 時代入） |
| `KEYCLOAK_TEST_ADMIN_PASSWORD` | 測試帳號 `test-admin`（`ADMIN`）的密碼 | keycloak（匯入 realm 時代入） |
| `TICKET_SERVICE_CLIENT_SECRET` | Keycloak client `ticket-service` 的 secret，ticket-service 呼叫 AI 分類時用來取得服務帳號 Token（見「[5.4 服務帳號與 AI 分類](#54-服務帳號與-ai-分類)」）。自行產生一段夠長的隨機英數字 | keycloak（匯入 realm 時代入）、ticket-service |
| `GITHUB_CLIENT_ID` | GitHub OAuth App 的 Client ID（見「[5.5 第三方登入](#55-第三方登入)」） | keycloak（匯入 realm 時代入） |
| `GITHUB_CLIENT_SECRET` | GitHub OAuth App 的 Client Secret | keycloak（匯入 realm 時代入） |
| `GOOGLE_CLIENT_ID` | Google OAuth 用戶端的 Client ID | keycloak（匯入 realm 時代入） |
| `GOOGLE_CLIENT_SECRET` | Google OAuth 用戶端的用戶端密鑰 | keycloak（匯入 realm 時代入） |

- 這些密碼只在第一次初始化時套用（MySQL 帳號、RabbitMQ 使用者、Keycloak 管理員與測試帳號、realm 內的 secret）；之後修改 `.env` 不會改到既有密碼。
- 密碼請只用英數字；含單引號或反斜線會破壞資料庫初始化 SQL。
- 密碼、金鑰只能放在 `.env`（已列入 `.gitignore`）。`.env.example` 只放變數名稱與假值。

### 3.2 選填變數

以下變數選填，沒填也能啟動；修改後執行 `docker compose up -d` 才會生效。

| 變數 | 用途 | 預設 |
|---|---|---|
| `OPENAI_API_KEY` | OpenAI 金鑰。ai-assist-service 用於 chat 模型（分類、對話式操作、問答）；kb-service 用於 embedding（文章與已結案工單的向量索引、搜尋） | 空（以佔位金鑰啟動，呼叫時才失敗） |
| `OPENAI_CHAT_MODEL` | chat 模型名稱（只有 ai-assist-service 使用） | `gpt-4o-mini`（未設定或空字串都使用預設） |
| `JEV_API_KEY` | Jev（TypeSafe AI）金鑰，只有 ai-assist-service 使用，用於 Jev (b) 建單後的例外標記與工單打分，以及 Jev (c) 問答把關 | 空（不呼叫 Jev） |
| `LOG_GENERAL_MAX_SIZE` | 每個服務「一般」層 log 的大小上限（見「[8.1 日誌](#81-日誌)」） | `500MB` |
| `LOG_IMPORTANT_MAX_SIZE` | 每個服務「重要」層 log 的大小上限 | `200MB` |

未設定時的降級行為：

- **`OPENAI_API_KEY` 未設定或為空字串**：
  - ai-assist-service 以不具意義的佔位金鑰啟動，健康檢查正常；AI 功能在呼叫時才失敗：分類與對話式操作回 503 `AI_UNAVAILABLE`，建單照常成功並採用請求的 `priority` 與 `category`。
  - kb-service 同樣以佔位金鑰啟動。文章異動的索引失敗（記 ERROR，文章 API 照常成功），`POST /api/kb/search` 回 503 `KB_SEARCH_UNAVAILABLE`，ai-assist-service 的問答因檢索失敗而回 503 `KB_SERVICE_UNAVAILABLE`。
  - 這種情況下服務仍會向 OpenAI 發出請求（含工單內容或使用者訊息），由對方以金鑰無效拒絕。
  - 修改後須重建並重啟服務才會生效（`docker compose up -d`）。
- **`JEV_API_KEY` 未設定**：
  - Jev (b)：不呼叫 Jev，建單後的五項判斷（需要主管介入、疑似資安事件、處理難度、緊急程度、影響範圍）全部送 `null`（`null` 表示「未判斷」，不等於「否」），並記降級事件（失敗類型 `NOT_CONFIGURED`，WARN 加重要標記，寫入重要層 log）。建單與分派不受影響。
  - Jev (c)：問答退回相關度門檻（`ai.rag.similarity-threshold`，預設 0.4），回應的 `judgedBy` 為 `THRESHOLD`，並記降級事件。要看到 `judgedBy=JEV` 須設定此金鑰。
  - 因此沒有金鑰時，每張新工單與每次有檢索結果的問答都會在重要層留下降級事件，屬預期行為（沒有檢索結果的 `NO_RESULTS`，以及 `useRag=false` 的 `DISABLED`，不會呼叫 Jev，也不會產生降級事件）。
- **資料外送**：設定金鑰後，工單的標題與描述會送到 OpenAI 與 Jev；問答時使用者的問題與檢索到的內容也會送出（`ENGINEER`、`ADMIN` 的檢索結果可能含已結案工單內容）。
- **實測狀態**：2026-12-10 已以真實金鑰實測 OpenAI 與 Jev（見 `docs/rag-eval.md` 與 `docs/architecture.md` 5.3）；樣本小，自動化測試仍一律使用假伺服器。

### 3.3 compose 已固定傳入的變數

下列變數由 `docker-compose.yml` 固定傳入各容器，**不需要寫進 `.env`**。標示「取自 `.env`」者是 compose 把 `.env` 的必填變數對應到服務使用的名稱。

| 變數 | 傳入的值 | 傳入的服務 | 說明 |
|---|---|---|---|
| `SPRING_DATASOURCE_URL` | `jdbc:mysql://mysql:3306/<資料庫>?...` | ticket-service（`ticket_db`）、kb-service（`kb_db`）、notification-service（`notification_db`）、dashboard-service（`dashboard_db`） | 資料庫位址 |
| `SPRING_DATASOURCE_USERNAME` | `app`、`notification`、`dashboard` | 同上（ticket-service、kb-service 為 `app`） | 資料庫帳號 |
| `SPRING_DATASOURCE_PASSWORD` | 取自 `.env` 的 `DB_APP_PASSWORD`、`NOTIFICATION_DB_PASSWORD`、`DASHBOARD_DB_PASSWORD` | 同上 | 資料庫密碼 |
| `KEYCLOAK_ISSUER_URI` | `http://localhost:8080/realms/smart-ticket` | ticket-service、kb-service、ai-assist-service、dashboard-service | Token 內 `iss` 的字串，須與 Token 完全相同 |
| `KEYCLOAK_JWK_SET_URI` | `http://keycloak:8080/realms/smart-ticket/protocol/openid-connect/certs` | 同上 | 服務取得驗證金鑰的網址（容器網路） |
| `KEYCLOAK_TOKEN_URI` | `http://keycloak:8080/realms/smart-ticket/protocol/openid-connect/token` | ticket-service | 取得服務帳號 Token 的位址（本機直接執行的預設為 `http://localhost:8080/realms/smart-ticket/protocol/openid-connect/token`） |
| `TICKET_SERVICE_CLIENT_SECRET` | 取自 `.env` | ticket-service | client `ticket-service` 的 secret |
| `AI_ASSIST_URL` | `http://ai-assist-service:8080` | ticket-service | 建單時呼叫 AI 分類的位址（本機直接執行的預設為 `http://localhost:8084`） |
| `TICKET_SERVICE_URL` | `http://ticket-service:8080` | ai-assist-service | 對話式轉派呼叫 ticket-service 的位址 |
| `KB_SERVICE_URL` | `http://kb-service:8080` | ai-assist-service | RAG 問答呼叫 kb-service 搜尋的位址 |
| `CHROMA_URL` | `http://chroma:8000` | kb-service | 向量庫位址 |
| `RABBITMQ_HOST` | `rabbitmq` | ticket-service、kb-service、notification-service、ai-assist-service、dashboard-service | RabbitMQ 主機 |
| `RABBITMQ_PASSWORD` | 取自 `.env` | 同上 | RabbitMQ 使用者 `app` 的密碼 |
| `AI_ASSIST_PORT` | `8080` | ai-assist-service | 容器內聽 8080（本機直接執行時預設 8084） |
| `LOG_DIR` | `/var/log/smart-ticket` | 五個業務服務 | log 根目錄（見「[8.1 日誌](#81-日誌)」） |
| `OPENAI_API_KEY`、`OPENAI_CHAT_MODEL`、`JEV_API_KEY`、`LOG_GENERAL_MAX_SIZE`、`LOG_IMPORTANT_MAX_SIZE` | 取自 `.env`（選填） | 見「[3.2 選填變數](#32-選填變數)」 | — |

- 刻意不 `depends_on`：ticket-service 不等 Keycloak、ai-assist-service 與 RabbitMQ；kb-service 不等 Chroma 與 RabbitMQ；ai-assist-service 不等任何服務。RabbitMQ 或 Chroma 尚未就緒時，服務在背景重新連線，HTTP API 與健康檢查照常運作。
- 有資料庫的服務等 MySQL healthy；notification-service、dashboard-service 另外等 RabbitMQ healthy。

### 3.4 可調整的應用程式設定

下列是各服務 `src/main/resources` 底下設定檔（`application.yml`）的屬性。compose 沒有為它們傳入環境變數；要調整時，修改該服務的設定檔後執行 `docker compose up -d --build`（也可依 Spring Boot 的環境變數對應規則，在 compose 的 `environment` 自行加入，本專案未實測）。

| 屬性 | 預設 | 服務 | 說明 |
|---|---|---|---|
| `ai.jev.timeout` | `10s` | ai-assist-service | Jev (b) 例外標記與打分的呼叫逾時；逾時的項目存 `null`，不重試 |
| `ai.jev.ask-timeout` | `5s` | ai-assist-service | Jev (c) 問答把關的呼叫逾時（使用者等待中的同步請求，所以比 `ai.jev.timeout` 短）；逾時退回相關度門檻（`judgedBy=THRESHOLD`）並記降級事件，不重試 |
| `ai.jev.threshold` | `0.7` | ai-assist-service | `noul` 機率 ≥ 門檻存 `true`；問答的 `answerable` ≥ 門檻視為足以回答（兩者共用） |
| `ai.jev.url`、`ai.jev.model` | `https://api.typesafe.ai/v1/systemone`、`jev-latest` | ai-assist-service | Jev 端點與模型名稱 |
| `ai.rag.similarity-threshold` | `0.4` | ai-assist-service | 相關度門檻（score ≥ 門檻才交給模型）。只在 Jev 問答把關失敗或未設定金鑰時使用；Jev 判斷成功時不套用 |
| `ai.rag.top-k` | `4` | ai-assist-service | 問答向 kb-service 檢索的筆數（kb-service 搜尋 API 的 `topK` 範圍為 1–10） |
| `ai.triage.timeout` | `8s` | ai-assist-service | 分類呼叫模型的逾時；須小於 ticket-service 的 `ticket.triage.timeout` |
| `ticket.triage.timeout` | `10s` | ticket-service | 建單時呼叫 AI 分類的整體逾時；逾時退回請求的值 |
| `ticket.triage.token-timeout` | `3s` | ticket-service | 向 Keycloak 取得服務帳號 Token 的連線與讀取逾時 |
| `ticket.auto-close.interval` | `PT10M`（10 分鐘） | ticket-service | 7 天自動結案的掃描間隔；須大於 0，否則啟動失敗；第一次掃描在啟動後一個間隔才執行。可寫 `PT10M` 或 `10m` |
| `kb.index.chunk-size` | `800` | kb-service | 文章切段的 token 數（向量索引） |

另有一項需要人工維持一致：ai-assist-service 的 `ai.triage.categories`、`ai.triage.teams` 白名單須與 ticket-service 的 `ticket.assignment` 設定一致，目前靠人工同步。

### 3.5 規則式自動分派與工作日曆設定

設定於 `ticket-service/src/main/resources/config/application.yml`（範例為假的組別與 ID，實際名單由維護者填入；修改後須重啟 ticket-service 才生效，不使用資料表）：

- `ticket.assignment.default-team`：預設組別；工單 `category` 為 null 或不在對應表時使用，轉移歷程 `reason` 會註明使用預設組別。未設定時這類工單維持 `OPEN` 並記 `WARN`。
- `ticket.assignment.teams`：組別 → 工程師 `engineer_id` 清單。
- `ticket.assignment.category-teams`：`category` → 組別對應表。
- `ticket.sla.calendar.holidays`、`ticket.sla.calendar.makeup-workdays`：年度行事曆的休假日與補班日（格式 `yyyy-MM-dd`）。**目前刻意留空**，實際日期須依人事行政總處公告填入；未填時只跳過週末。臨時停班（颱風假等）不寫在這裡，由 `ADMIN` 以 `/api/work-closures` 登記，不須重啟。

建單的同一個交易內，在決定的組別中挑未結案（`ASSIGNED`、`PENDING`）工單數最少的工程師，平手挑 `engineer_id` 最小者，再以 `SYSTEM` 執行 Open → Assigned。組別內沒有工程師時工單維持 `OPEN`，只記一行 `WARN`；ticket-service 啟動時會對 `OPEN` 的工單補分派一次，因此更新名單後重啟即可補派。

## 4. 使用系統

### 4.1 本機開發時取得 Token

以下使用僅限本機開發的 `smart-ticket-dev-cli`（只允許以帳號密碼直接換 Token）。在 PowerShell 執行（會跳出視窗輸入密碼，密碼不會留在指令歷史）。測試帳號為 `test-employee`、`test-engineer`、`test-admin`，密碼是 `.env` 內的 `KEYCLOAK_TEST_*_PASSWORD`：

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

上面的範例只在工單 1 仍為 `ASSIGNED` 時成功；執行後工單進入 `PENDING`，可再以 `ASSIGNED` 轉回。各轉移需要的身分見「[5.2 角色權限](#52-角色權限)」。

Token 有效期限很短（Keycloak 預設 5 分鐘），過期後重新取得。不要把 Token 貼到文件、issue 或 log。第三方登入建立的帳號沒有 Keycloak 密碼，不能用這個方式取得 Token（見「[5.5 第三方登入](#55-第三方登入)」）。

### 4.2 Swagger UI

四個有業務 API 的服務都提供 Swagger UI（SpringDoc OpenAPI）。notification-service 沒有業務 API，不提供。

| 服務 | Swagger UI | OpenAPI 文件 |
|---|---|---|
| ticket-service | http://localhost:8081/swagger-ui.html | http://localhost:8081/v3/api-docs |
| kb-service | http://localhost:8082/swagger-ui.html | http://localhost:8082/v3/api-docs |
| ai-assist-service | http://localhost:8084/swagger-ui.html | http://localhost:8084/v3/api-docs |
| dashboard-service | http://localhost:8085/swagger-ui.html | http://localhost:8085/v3/api-docs |

- Swagger UI 與 `/v3/api-docs` 不需要 Token。業務 API 仍需要 Token：在 Swagger UI 右上角 Authorize 貼上 Keycloak 的 access token（`Bearer` scheme）後再呼叫。
- `/internal/**`（ai-assist-service 的 `/internal/triage`）只限服務帳號，一般使用者的 Token 會被拒絕。

### 4.3 API 清單

各表的「角色」欄依實際程式與 [`docs/architecture.md`](docs/architecture.md) 4.1、第 9 節整理；完整的權限對照見 architecture.md 4.1。

通則：

- 除 `/actuator/health`、Swagger UI 與 `/v3/api-docs` 外，所有請求都要帶 `Authorization: Bearer <access token>`；沒帶或無效回 401。
- 「一個業務角色」指 Token 恰好帶 `EMPLOYEE`、`ENGINEER`、`ADMIN` 其中一個；沒有業務角色或帶兩個以上，該端點一律回 403。
- 錯誤回應格式為 `{code, message}`，欄位驗證錯誤另附各欄位訊息；每個回應都帶 `X-Request-Id` header（見「[8.1 日誌](#81-日誌)」）。
- 完整的錯誤碼表見 architecture.md 9.3。

**ticket-service（8081）**

| Method | Path | 說明 | 可呼叫的角色 |
|---|---|---|---|
| GET | `/actuator/health` | 健康檢查 | 不需 Token |
| POST | `/api/tickets` | 建立工單（成功回 201）。建單交易之外呼叫 AI 分類，失敗時採用請求的 `priority`、`category`；交易內規則式自動分派。body：`title`（必填）、`description`、`priority`（必填，`P1`～`P3`）、`category` | 所有業務角色；沒有業務角色的 Token 也可建單（開單人取自 Token 的 `sub`） |
| GET | `/api/tickets` | 工單清單：分頁、排序、篩選（參數見下方） | `EMPLOYEE`（含沒有業務角色的 Token）只看自己開的；`ENGINEER`、`ADMIN` 看全部 |
| GET | `/api/tickets/{id}` | 單一工單詳情（含 SLA 欄位；Jev 的五個標記與分數只對 `ENGINEER`、`ADMIN` 出現） | 同上 |
| GET | `/api/tickets/{id}/transitions` | 狀態轉移歷程（不分頁） | 同上 |
| GET | `/api/tickets/{id}/pauses` | 停表歷程（不分頁） | 同上 |
| PUT | `/api/tickets/{id}/transition` | 狀態轉移。body：`toStatus`（必填）、`reason` | 負責工程師（`ENGINEER` 且 Token 的 `engineer_id` 等於工單的 `assignee_id`）；`RESOLVED` → `CLOSED` 只有開單人（不限角色）；`OPEN` → `ASSIGNED` 是系統動作，任何使用者都回 403 |
| PUT | `/api/tickets/{id}/assign` | 轉派到另一組（只限 `ASSIGNED`、`PENDING`，須轉到不同組別）。body：`team`（必填）、`reason` | `ADMIN`；`ENGINEER` 只限自己負責的工單 |
| POST | `/api/work-closures` | 登記臨時停班（全天或部分時段，成功回 201） | `ADMIN` |
| GET | `/api/work-closures` | 查詢臨時停班（可依期間篩選，預設不含已取消） | `ADMIN` |
| POST | `/api/work-closures/{id}/cancel` | 取消誤登的臨時停班（寫入取消者與時間，不刪除） | `ADMIN` |

`GET /api/tickets` 的參數：

- 篩選（所有角色）：`status`、`priority`、`assignedTeam`、`assigneeId`。
- 篩選（限 `ENGINEER`、`ADMIN`）：`needsEscalation`、`securityIncident`（`true` 或 `false`；`false` 不含未判斷的 `NULL`）。
- 排序 `sort=欄位[,asc|desc]`：所有角色可用 `createdAt`、`updatedAt`、`priority`；限 `ENGINEER`、`ADMIN` 可用 `difficultyScore`、`urgencyScore`、`impactScore`（不論升降冪，沒有分數的一律排最後）。未帶 `sort` 時為 `createdAt,desc`。
- 分頁：`page` 從 0 起算，`size` 預設 20、最多 100；回應為 `{content, page, size, totalElements, totalPages}`。
- `EMPLOYEE` 使用限定的篩選或排序時回 403。

**kb-service（8082）**

| Method | Path | 說明 | 可呼叫的角色 |
|---|---|---|---|
| GET | `/actuator/health` | 健康檢查 | 不需 Token |
| POST | `/api/articles` | 新增知識庫文章（成功回 201）；交易提交後同步更新向量索引。body：`title`、`content`（必填）、`category` | `ENGINEER`、`ADMIN` |
| GET | `/api/articles` | 文章清單（分頁，`category` 篩選） | 一個業務角色 |
| GET | `/api/articles/{id}` | 單一文章 | 一個業務角色 |
| PUT | `/api/articles/{id}` | 更新文章（整筆取代）；同步更新向量索引 | `ENGINEER`、`ADMIN` |
| DELETE | `/api/articles/{id}` | 刪除文章（成功回 204）；同步移除向量 | `ADMIN` |
| POST | `/api/kb/search` | 知識庫向量搜尋。body：`query`（必填，1–1000 字）、`topK`（選填，預設 4，範圍 1–10）。依角色做 Metadata Filtering，請求不能指定 | 一個業務角色：`EMPLOYEE` 只搜文章；`ENGINEER`、`ADMIN` 搜文章與已結案工單 |
| POST | `/api/kb/reindex` | 重建全部文章的向量索引，回 `{indexedArticles, failedArticles}`；已結案工單的向量不受影響 | `ADMIN` |

**ai-assist-service（8084）**

| Method | Path | 說明 | 可呼叫的角色 |
|---|---|---|---|
| GET | `/actuator/health` | 健康檢查 | 不需 Token |
| POST | `/api/assistant/ask` | RAG 問答。body：`question`（必填，1–1000 字）、`useRag`（選填，預設 `true`）。回 `{answered, answer, sources, judgedBy}`（見「[6.4 已結案工單收錄與 RAG 問答](#64-已結案工單收錄與-rag-問答)」） | 一個業務角色；`useRag=false` 限 `ADMIN` |
| POST | `/api/assistant/chat` | 對話式操作（Function Calling，函式白名單只有 `assignTicket`）。body：`message`（必填，≤2000 字）。回 `{reply, action}`。模型失敗且未執行任何操作時回 503 `AI_UNAVAILABLE` | 一個業務角色（轉派是否允許由 ticket-service 依使用者判斷） |
| POST | `/internal/triage` | 工單分類，供 ticket-service 建單時呼叫。body：`title`、`description`。回 `{category, priority, suggestedTeam, estimatedHours}`；分類失敗回 503 `AI_UNAVAILABLE` | 只限 `SERVICE`（ticket-service 的服務帳號），使用者 Token 一律回 403 |

**dashboard-service（8085）**

| Method | Path | 說明 | 可呼叫的角色 |
|---|---|---|---|
| GET | `/actuator/health` | 健康檢查 | 不需 Token |
| GET | `/api/dashboard/sla` | SLA 達成率：依優先級（`P1`、`P2`、`P3`）與整體統計回應與解決的達成率。參數 `from`（含）、`to`（不含），依工單建立時間篩選，皆選填 | `ADMIN` |
| GET | `/api/dashboard/engineer-load` | 工程師負載：各工程師未結案（`ASSIGNED`、`PENDING`）工單數，依 `total` 由多到少排序 | `ADMIN` |

dashboard-service 只讀自己的 `dashboard_db`（CQRS 讀取模型），統計為最終一致。

**notification-service（8083）**

沒有業務 API，只有不需 Token 的 `GET /actuator/health`。它消費事件並寫入通知歷程（`notification_db.notification_histories`），見「[6.2 異步通知](#62-異步通知)」。

## 5. 身分驗證與授權

### 5.1 驗證方式

ticket-service、kb-service、ai-assist-service 與 dashboard-service 以 OAuth2 Resource Server 驗證 Keycloak 發出的 JWT（簽章、issuer、有效期限），不使用 session，也不自行發 Token。只接受 access token（Token 內容的 `typ` 須為 `Bearer`），ID Token 會回 401。notification-service 沒有 HTTP 業務 API，不做 Token 驗證。

- 除 `/actuator/health`、Swagger UI 與 `/v3/api-docs` 外，所有請求都要帶 `Authorization: Bearer <access token>`；沒帶或無效回 401（`{"code":"UNAUTHORIZED","message":...}`）。
- ticket-service 以 Token 的 `preferred_username` 作為操作者，缺少此值的 Token 視為無效。
- ticket-service 的狀態轉移與轉派 API 依角色與工單關係檢查權限（見「[5.2 角色權限](#52-角色權限)」）。kb-service 的知識庫文章 API（`/api/articles`）依角色檢查權限：查詢三種業務角色皆可，新增與修改限 `ENGINEER`、`ADMIN`，刪除限 `ADMIN`。
- ai-assist-service 的 `POST /api/assistant/ask` 與 `POST /api/assistant/chat` 須帶一個業務角色，沒有或兩個以上都回 403；`/internal/**` 只接受 `SERVICE` 角色。
- dashboard-service 只限 `ADMIN`。
- 服務啟動與健康檢查不需要 Keycloak。驗證金鑰在第一次收到 Token 時才向 Keycloak 取得；取不到時帶 Token 的請求回 500，並寫一筆 `ERROR` 紀錄。
- 含分號、編碼換行等可疑字元的網址會被 Spring Security 以 400 拒絕。

### 5.2 角色權限

角色取自 access token 的 `realm_access.roles`。完整對照表見 [`docs/architecture.md`](docs/architecture.md) 4.1，各 API 的角色見「[4.3 API 清單](#43-api-清單)」。

每個帳號只給一個業務角色（`EMPLOYEE`、`ENGINEER`、`ADMIN`）：

- Token 同時帶兩個以上業務角色時視為帳號設定錯誤，業務 API 一律回 403 `FORBIDDEN`，且在查詢任何資料之前就拒絕。Keycloak 內建角色（`offline_access`、`uma_authorization`、`default-roles-*` 等）不計入。
- 沒有任何業務角色時不因此拒絕，與角色無關的權限（開單人結案、建單）仍適用；查詢工單時視同 `EMPLOYEE`，只能查自己開的。

工單的身分判定：

- **開單人**：Token 的 `sub` 等於工單的 `requester_id`，與角色無關。
- **負責工程師**：具 `ENGINEER` 角色，且 Token 的 `engineer_id`（正整數）等於工單的 `assignee_id`。

| 操作 | 誰能執行 |
|---|---|
| `ASSIGNED`、`PENDING`、`RESOLVED` 之間的轉移（含重開） | 只有負責工程師 |
| `RESOLVED` → `CLOSED` | 只有開單人（不限角色），或系統自動（7 天，見「[6.5 7 天自動結案](#65-7-天自動結案)」） |
| `OPEN` → `ASSIGNED` | 系統動作，任何使用者經 API 呼叫都回 403 |
| 轉派到另一組（`ASSIGNED`、`PENDING`） | `ADMIN`，或自己負責的 `ENGINEER` |

狀態轉移 API 依下列順序檢查，回應第一個不符合的結果（請求內容格式錯誤的 400 在這之前）：

1. Token 帶兩個以上業務角色：403 `FORBIDDEN`。
2. 找不到工單：404 `TICKET_NOT_FOUND`。
3. 呼叫者不是開單人，也不是負責工程師：403 `FORBIDDEN`（訊息不透露工單狀態、開單人或負責人）。
4. 轉移不合法：409 `INVALID_STATUS_TRANSITION`。
5. 轉移合法但身分不符上表：403 `FORBIDDEN`。
6. 其他檢查，例如超過重開期限回 409 `REOPEN_WINDOW_EXPIRED`。

### 5.3 realm 設定

`docker compose up` 時，Keycloak 以 `--import-realm` 匯入 [`keycloak/smart-ticket-realm.json`](keycloak/smart-ticket-realm.json)，內容如下。不開放以帳號密碼自行註冊；GitHub、Google 首次登入會自動建立帳號（見「[5.5 第三方登入](#55-第三方登入)」）。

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

Keycloak 的 8080 埠只綁定 `127.0.0.1`，只有本機能連（開發模式走 HTTP）；其他機器無法連到登入頁與管理主控台。各服務經容器網路連線，不受影響。

- realm 已存在時**整份略過匯入**：之後修改設定檔，或 `.env` 的測試帳號密碼、第三方登入金鑰，都不會生效，須在管理主控台修改，或依下方「重新匯入 realm」重新匯入。
- 新增工程師時，在管理主控台指派 `ENGINEER` 角色並填入 `engineer_id`（正整數）。Keycloak 只檢查格式，**不檢查是否重複**，須由管理員確保不重複。
- Token 的 issuer 固定為 `http://localhost:8080/realms/smart-ticket`（`docker-compose.yml` 的 `KC_HOSTNAME`）。服務端可用環境變數覆寫：`KEYCLOAK_ISSUER_URI`（須與 Token 的 `iss` 完全相同）、`KEYCLOAK_JWK_SET_URI`（服務取得驗證金鑰的網址；compose 內走容器網路 `http://keycloak:8080/...`）。本機直接執行服務時，預設值即指向 `localhost:8080`。

#### 重新匯入 realm

加入固定使用者 ID 之前匯入的 realm，測試帳號的 ID 是 Keycloak 隨機產生的，與測試工單的 `requester_id` 對不上（例如 `test-employee` 無法結案自己的測試工單）。`docker-compose.yml` 將 `./keycloak` 唯讀掛載到容器的匯入目錄，並以 `start-dev --import-realm` 啟動：每次啟動都會讀取設定檔，但只在 `smart-ticket` realm 不存在時匯入。因此要先刪除 realm。realm 資料存在 MySQL 的 `keycloak_db`，不需要刪除任何 Volume，也**不要**使用 `docker compose down -v`。

> **警告：** 刪除 realm 會一併刪除其中**所有手動建立或修改的內容**，包括自行新增的帳號、第三方登入自動建立的帳號、角色指派、`engineer_id`、修改過的密碼、client 與手動調整過的第三方登入等設定，且無法復原。需要保留的內容請先自行記下，匯入後重新設定。先前建立、`requester_id` 指向舊帳號 ID 的工單，也不會自動改成新 ID。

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

### 5.4 服務帳號與 AI 分類

建單時，ticket-service 在資料庫交易之外呼叫 ai-assist-service 的 `POST /internal/triage` 做 AI 分類，使用 client `ticket-service` 以 Client Credentials 取得的 Token（角色 `SERVICE`），並帶同一個 `X-Request-Id`。相關環境變數（`TICKET_SERVICE_CLIENT_SECRET`、`KEYCLOAK_TOKEN_URI`、`AI_ASSIST_URL`）見「[3.1 必填變數](#31-必填變數)」與「[3.3 compose 已固定傳入的變數](#33-compose-已固定傳入的變數)」。

- 成功時工單的 `category`、`priority`、`suggestedTeam` 採用 AI 結果；失敗時採用建單請求的 `priority`、`category`，建單照常成功。
- 失敗時 ticket-service 記一行 log，只有失敗類型：取不到 Token 或回 401／403 屬設定錯誤，記 `ERROR`；其他記 `WARN`。
- 最壞情況下建單多等約 13 秒（取 Token 3 秒加分類 10 秒）。
- compose 環境中 ticket-service 呼叫 `http://ai-assist-service:8080`。沒有設定 `OPENAI_API_KEY`、ai-assist-service 停止或模型呼叫失敗時，建單採用請求的值並記 `WARN`（client 尚未設定好時則是 `ERROR`）。
- ai-assist-service 呼叫模型不重試；HTTP 連線逾時 5 秒、讀取逾時 20 秒，整體逾時分類 8 秒、對話 20 秒。

#### 既有 realm 手動新增 ticket-service

realm 已匯入過的環境不會自動套用新的 client 與角色。先在 `.env` 補上 `TICKET_SERVICE_CLIENT_SECRET`，執行 `docker compose up -d --build`，再於管理主控台 http://localhost:8080/admin 操作（先確認左上方的 realm 是 `smart-ticket`）：

1. 「Realm roles」→「Create role」，名稱 `SERVICE`。
2. 「Clients」→「Create client」：Client type 選 OpenID Connect，Client ID 填 `ticket-service`。下一步開啟「Client authentication」，「Authentication flow」只勾「Service accounts roles」，取消「Standard flow」與「Direct access grants」，其餘保持未勾選後儲存。Client scopes 沿用預設（須保有 `basic`、`profile`、`roles`）。
3. 進入該 client 的「Service accounts roles」→「Assign role」，指派 realm 角色 `SERVICE`。不要把 `SERVICE` 指派給其他帳號、群組或預設角色。
   - 「Assign role」視窗可能預設只列 client 角色，需切換成 realm roles 才看得到 `SERVICE`（此點未在 UI 實測）。
   - 剛指派角色時，ticket-service 已快取的舊 Token 最多約 5 分鐘後才換新；想立即生效可重啟 ticket-service。
4. secret 須與 `.env` 的 `TICKET_SERVICE_CLIENT_SECRET` 相同。管理主控台的「Credentials」分頁只能由 Keycloak 產生 secret：按「Regenerate」後把新值填回 `.env`，再執行 `docker compose up -d` 讓 ticket-service 讀到。不要把 secret 貼到其他檔案、log 或 commit。

也可以依上方「重新匯入 realm」刪除 realm 後重新匯入，匯入時會直接套用 `.env` 的值（注意會刪除手動建立的內容）。

### 5.5 第三方登入

第三方登入（GitHub、Google）由 Keycloak 的 Identity Provider 處理，業務服務不直接串接 GitHub、Google。

#### 驗證狀態

- **實際登入**：以一次性 Keycloak 容器（內建資料庫、`.env` 中的真實金鑰）用 Google 與 GitHub 登入成功，帳號自動建立並連結，業務角色只有 `EMPLOYEE`。當時的 mapper 類型是用管理 API 改成正確值的，不是由修正後的 realm 設定檔匯入；兩個平台是在不同次的容器各自驗證角色。
- **匯入檢查**：之後以修正後的 realm 設定檔做全新匯入（假金鑰），確認兩個 Identity Provider 啟用、佔位字串有代換、sync mode 為 `IMPORT`（Identity Provider）加 `INHERIT`（mapper）、兩個 mapper 類型存在、`default-roles-smart-ticket` 的內容不含業務角色。這次沒有實際登入。
- **現有開發環境**：以修正後的設定檔重新匯入後，GitHub 實際登入成功；再以相同 Email 的 Google 帳號登入，經帳號連結（見下方「同一 Email 的帳號」）成功。結果是同一個帳號同時連結 GitHub 與 Google，沒有多建帳號，業務角色只有 `EMPLOYEE`。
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
- 這些值只在匯入 realm 時代入。**匯入後再改 `.env` 的金鑰不會生效**，須在管理主控台的「Identity providers」修改，或依「重新匯入 realm」處理。

#### 登入測試

1. 開啟帳號主控台 http://localhost:8080/realms/smart-ticket/account/ 。已用其他帳號（含管理員）登入同一個瀏覽器時，請改用無痕視窗。
2. 在登入頁按「GitHub」或「Google」，完成該平台的授權。首次登入時 Keycloak 若要求補齊個人資料，依畫面填寫。
3. 以 `admin` 登入管理主控台，切換到 `smart-ticket` realm，在「Users」確認帳號已自動建立，且「Role mapping」中的業務角色只有 `EMPLOYEE`。

第三方登入建立的帳號沒有設定 Keycloak 密碼，不能用「[4.1 本機開發時取得 Token](#41-本機開發時取得-token)」的帳號密碼方式取得 Token。以第三方登入取得的 Token 呼叫本系統 API 尚未實測。

#### 角色與升級

- GitHub、Google 首次登入建立帳號時只授予業務角色 `EMPLOYEE`。
- 能開啟本機登入頁的人，用**任何 GitHub 帳號**都能自助建立帳號並取得 `EMPLOYEE`，沒有名單限制。Google 在同意畫面為「測試中」狀態時，只限「測試使用者」清單中的帳號。
- 兩個 Identity Provider 的 sync mode 為 `IMPORT`（角色 mapper 沿用此設定），角色只在首次建立帳號時授予。依 Keycloak 26.8.2 原始碼，之後登入不會把已移除的 `EMPLOYEE` 加回去；此行為尚未實機驗證，升級後請讓該帳號再登入一次並確認角色。**不要**把 sync mode 改成 `Force`，否則每次登入都會重新授予 `EMPLOYEE`。
- 對第三方登入建立或連結的帳號指派 `ENGINEER`、`ADMIN` 前，先在管理主控台查看該帳號的「Identity provider links」，核對連結的是本人的第三方帳號。**不能只看姓名或 Email** 判斷是不是本人。
- `ENGINEER`、`ADMIN` 須在管理主控台手動指派（「Users」→ 選擇帳號 →「Role mapping」），**指派時必須同時移除 `EMPLOYEE`**。同時帶兩個以上業務角色時，業務 API 一律回 403。
- 指派 `ENGINEER` 時另需填入使用者屬性 `engineer_id`（不可重複的正整數，見「[5.3 realm 設定](#53-realm-設定)」）。
- 角色或屬性修改後，需重新取得 Token 才會反映。

#### 同一 Email 的帳號

第三方帳號的 Email 與既有帳號（含另一個平台建立的帳號）相同時，沿用 Keycloak 預設的 `first broker login` 流程。本機環境未設定 SMTP。實測過的情況（先用 GitHub 建立帳號，再用相同 Email 的 Google 登入）：

1. 出現「Account already exists」，確認既有帳號是本人的，選「Add to existing account」。
2. 出現「Authenticate to link your account with Google」。第三方登入建立的帳號沒有 Keycloak 密碼，不用填帳號密碼欄，按下方的「GitHub」按鈕驗證身分。
3. 完成後兩個第三方帳號連到同一個帳號。

其他組合（例如既有帳號是用密碼登入的帳號）尚未實測。

只要發生帳號連結，連結後請在該帳號的「Role mapping」檢查業務角色是否仍只有一個。

#### 第三方登入的既有 realm 處理

加入第三方登入之前就匯入過 `smart-ticket` realm 的環境，不會自動套用這些設定。先在 `.env` 補上四個變數（否則 `docker compose` 會報錯停止），再擇一處理：

- **重新匯入**：依上方「重新匯入 realm」操作。注意刪除 realm 會刪掉所有手動建立或修改的內容，含第三方登入自動建立的帳號。
- **在管理主控台手動設定**（保留既有內容）：切換到 `smart-ticket` realm，在「Identity providers」分別新增 GitHub 與 Google，alias 維持 `github`、`google`（回呼網址依 alias 產生），填入 Client ID 與 Secret。兩者都要設定：「Trust Email」關閉、「Store Tokens」關閉、「First login flow」使用 `first broker login`、「Sync mode」設為「Import」；Google 的「Scopes」填 `openid email profile`。再到各自的「Mappers」新增類型為「Hardcoded Role」的 mapper，角色選 `EMPLOYEE`，sync mode 沿用「Inherit」。其他設定值可對照 realm 設定檔。

## 6. 事件與 AI 流程

本章是摘要；完整規格與設計理由見 [`docs/architecture.md`](docs/architecture.md)（5.1 RAG、5.2～5.4 Jev、3.2 自動結案、9.6 事件總表）。

### 6.1 事件總表

所有事件走同一個 topic exchange `ticket.events`；消費失敗的訊息走死信 exchange `ticket.events.dlx`（direct）。

| routing key | 發布端 | 觸發時機 | 消費端 → 佇列 | 死信佇列 |
|---|---|---|---|---|
| `ticket.status.changed` | ticket-service | 每次狀態轉移提交後，含系統動作（自動分派、啟動補分派、7 天自動結案） | notification-service → `notification.ticket-status-changed`；dashboard-service → `dashboard.ticket-events` | `notification.ticket-status-changed.dlq`；`dashboard.ticket-events.dlq` |
| `ticket.reassigned` | ticket-service | 轉派提交後 | dashboard-service → `dashboard.ticket-events` | `dashboard.ticket-events.dlq` |
| `ticket.created` | ticket-service | 建單提交後 | ai-assist-service → `ai-assist.ticket-created` | `ai-assist.ticket-created.dlq` |
| `ticket.jev.result` | ai-assist-service | Jev 判斷完成 | ticket-service → `ticket.jev-result` | `ticket.jev-result.dlq` |
| `ticket.closed` | ticket-service | 轉為 `CLOSED` 提交後，含 7 天自動結案 | kb-service → `kb.ticket-closed` | `kb.ticket-closed.dlq` |

共通規則：

- **命名**：佇列為 `<消費服務>.<事件>`；死信 routing key 為 `<佇列>.dead`，死信佇列為 `<佇列>.dlq`。各消費端宣告自己的佇列、綁定與死信佇列，發布端只宣告 exchange。
- **訊息**：JSON（camelCase），每則帶 `eventId`（UUID，同時設為 AMQP `messageId`），有 request id 時帶 `X-Request-Id` header；時間為 Asia/Taipei 當地時間；不帶 Token 與密碼。不在任何請求內執行的系統動作（7 天自動結案、啟動補分派）沒有 request id。
- **發布**：ticket-service 的事件一律在交易提交後才發布；發布失敗只記 `ERROR`，不回滾業務交易，該筆事件不補送。
- **消費失敗**：重試 3 次（間隔 1s、2s、4s）後進死信佇列；毒訊息（無法解析、型別不符）不重試，直接進死信佇列。死信佇列的訊息不會自動重放，細節見「[6.2 異步通知](#62-異步通知)」。notification-service、dashboard-service、ticket-service 的重試參數可由設定調整；kb-service、ai-assist-service 固定為 3 次（間隔 1s、2s、4s），沒有設定項。
- **消費端忽略未知欄位**：事件日後新增欄位時，既有消費端不會把訊息當成毒訊息。
- **log**：只記事件 id、工單 id 與失敗類型，不記工單內容。

漏事件的影響（以下都不另做補送，列為已知限制）：

| 事件 | 漏掉時的影響 |
|---|---|
| `ticket.status.changed` | 漏通知（notification）；dashboard 由同一張工單的下一則事件補正 |
| `ticket.created` | 該工單沒有 Jev 標記與分數 |
| `ticket.closed` | 該工單不會進入相似工單檢索 |

### 6.2 異步通知

工單狀態轉移成功後，ticket-service 發布一則事件到 RabbitMQ，notification-service 消費後寫入通知歷程（`notification_db` 的 `notification_histories`）。通知不阻塞轉移的主交易（architecture.md 4）。同一則事件也由 dashboard-service 消費，用來更新讀取模型（見 [`docs/architecture.md`](docs/architecture.md) 8.4）。

- **發布時機**：轉移的資料庫交易**提交成功之後**才發布；回滾（例如併發衝突、資料不一致）不發布。發布失敗（例如 RabbitMQ 連不上）只在 ticket-service 記一筆 `ERROR`，轉移照常成功、不回滾，該筆通知不會補送。連不上 RabbitMQ 時最多多等 3 秒（`spring.rabbitmq.connection-timeout`）。
- **事件內容**（JSON，不含 Token 或其他敏感資料）：`eventId`（UUID）、`ticketId`、`fromStatus`、`toStatus`、`changedBy`、`changedAt`（Asia/Taipei 當地時間）、`requestId`，以及提交後的工單快照 `ticket`（`priority`、`status`、`assignedTeam`、`assigneeId`、`createdAt`、`respondedAt`、`resolvedAt`、`responseBreached`、`resolutionBreached`、`version`，不含 title、description；供 dashboard-service 使用）。訊息同時帶 `X-Request-Id` header。
- **佇列拓樸**（宣告式，主佇列與死信佇列皆 durable；以下以 notification-service 為例，其他消費端的命名見「[6.1 事件總表](#61-事件總表)」）：

  | 名稱 | 類型 | 說明 |
  |---|---|---|
  | `ticket.events` | topic exchange | ticket-service 發布；notification-service 綁定 routing key `ticket.status.changed`（exchange 由發布端與各消費端宣告，內容相同） |
  | `notification.ticket-status-changed` | queue | notification-service 的主佇列，由 notification-service 宣告；設有 `x-dead-letter-exchange` |
  | `ticket.events.dlx` | direct exchange | 死信 exchange，routing key `notification.ticket-status-changed.dead` |
  | `notification.ticket-status-changed.dlq` | queue | 死信佇列：保存消費失敗的訊息 |

- **消費失敗的處理**：
  1. 處理失敗（例如資料庫暫時無法使用）時，消費者在本地重試 3 次，間隔遞增（1s、2s、4s），共最多處理 4 次。
  2. 仍失敗就不放回原佇列，改送死信佇列。原訊息內容不變，另加 header：`x-failure-reason`（失敗原因，本系統自訂文字）、`x-failure-type`（例外類別名稱）、`x-failed-at`（Asia/Taipei 時間）。不放例外原文與堆疊，避免夾帶敏感資料。若送往死信 exchange 失敗，改以 reject（不放回）交由 broker 轉入死信佇列（仍不遺失，只缺失敗原因 header）。
  3. 訊息無法解析（不是合法 JSON、缺少必要欄位）是毒訊息，不重試，第一次失敗就進死信佇列。
  4. 死信佇列的訊息**不會自動重放**；用 RabbitMQ 管理介面查看，處理原因後由人工決定是否重新發布。
  - notification-service 的重試次數與間隔可由設定調整：`notification.retry.max-retries`（預設 3）、`initial-interval`（預設 `1s`）、`multiplier`（預設 `2.0`）、`max-interval`（預設 `10s`）。
- **冪等**：以 `eventId` 判斷，同一個事件重複投遞只寫入一筆通知歷程（資料表對 `event_id` 有唯一鍵）。
- **request id**：消費時把事件內的 `requestId`（沒有則取訊息 header，再沒有就產生新的）放入 log 的 MDC，該則訊息處理期間每行 log 都帶同一個 id，可用 `find-log.ps1` 查詢（見「[8.1 日誌](#81-日誌)」）。
- **已知限制**：各服務只宣告自己消費用的佇列；某個消費端第一次啟動並宣告佇列之前發布的事件，因為沒有佇列可綁定而被 RabbitMQ 丟棄（例如 notification-service 首次啟動前的狀態轉移事件、kb-service 上線前已結案工單的 `ticket.closed`）。未啟用 publisher confirm，無法偵測 broker 收到後遺失的情況。

### 6.3 Jev 判斷結果

建單後，ticket-service 不等 AI，由 ai-assist-service 非同步呼叫 Jev 對工單做例外標記與打分，結果再經 RabbitMQ 寫回工單。流程：

1. 建單交易提交後，ticket-service 發布 `ticket.created`（工單 id、title、description、priority、category、request id）。發布失敗只記 `ERROR`，不讓建單失敗。
2. ai-assist-service 從佇列 `ai-assist.ticket-created` 消費，**一次請求**向 Jev 取得五項結果，並做型別與範圍檢查：
   - 兩個標記：需要主管介入（`needsEscalation`）、疑似資安事件（`securityIncident`）。`noul` 機率 ≥ `ai.jev.threshold`（0.7）存 `true`，否則 `false`。
   - 三個分數：處理難度、緊急程度、影響範圍（`difficultyScore`、`urgencyScore`、`impactScore`），1～5 分。
3. ai-assist-service 發布 `ticket.jev.result`，內容為上述五項；判斷失敗（逾時、回傳錯誤、題目缺漏、型別不符、超出範圍、未設定 `JEV_API_KEY`）的項目為 `null`，並記降級事件。
4. ticket-service 從佇列 `ticket.jev-result` 消費，以單一 UPDATE 寫入工單的標記與分數欄位：**不遞增 `version`**（避免與使用者的狀態轉移互相造成樂觀鎖衝突）、不更新 `updated_at`、不經狀態機、不寫轉移歷程、不發布事件。找不到工單時丟棄並記 `WARN`；重複收到同一張工單的結果時直接覆寫（冪等）。

補充：

- 死信佇列：`ai-assist.ticket-created.dlq`（ai-assist-service 消費失敗）、`ticket.jev-result.dlq`（ticket-service 消費失敗）。重試與毒訊息處理同「[6.1 事件總表](#61-事件總表)」。
- Jev 只做標記與打分，**不參與選組、不改派、不轉移狀態**；分派由規則式分派負責（見「[3.5 規則式自動分派與工作日曆設定](#35-規則式自動分派與工作日曆設定)」）。Jev 掛掉時只少了標記與分數，建單與分派照常。
- `null` 表示「未判斷」，不等於 `false`。標記與分數只有 `ENGINEER`、`ADMIN` 看得到（`EMPLOYEE` 的回應不出現這五個欄位），只供顯示與工單清單的篩選、排序，不影響優先級、SLA、分派與通知。
- 已知限制：`ticket.created` 發布失敗，或在 ai-assist-service 首次啟動前發布的，該工單不會有標記與分數，也不補判斷。
- 2026-12-10 已實測真實呼叫（見 `docs/architecture.md` 5.3）。

### 6.4 已結案工單收錄與 RAG 問答

**已結案工單收錄**：ticket-service 在工單轉為 `CLOSED` 的交易提交後發布 `ticket.closed`；kb-service 以佇列 `kb.ticket-closed` 消費，把標題、描述與解法摘要（最後一次轉為 `RESOLVED` 時的轉移 `reason`）寫入向量庫（`sourceType=TICKET`）。先刪除該工單既有的向量再寫入，重複收到事件結果相同。只有 `ENGINEER`、`ADMIN` 的搜尋與問答會引用歷史工單。kb-service 只保存檢索用的副本，不讀 `ticket_db`。上線前已結案的工單不會補收。

**向量索引與搜尋（kb-service）**：

- 文章新增、修改、刪除時，在交易提交後同步更新向量索引（OpenAI embedding）；索引失敗時文章 API 照常成功，另記 `ERROR`。
- `POST /api/kb/search`：依呼叫者角色做 Metadata Filtering，回傳依相關度由高到低的結果。
- `POST /api/kb/reindex`（限 `ADMIN`）：刪除全部文章向量後依資料庫重建，回 `{indexedArticles, failedArticles}`；工單向量不受影響。
- 啟動時向量庫沒有任何文章向量就在背景補索引（每 10 秒重試，最多 5 分鐘）。啟動與文章 API 不依賴 Chroma；Chroma 不可用時，文章 API 與健康檢查照常運作，搜尋回 503。

**RAG 問答（`POST /api/assistant/ask`，ai-assist-service）**：

1. 以使用者的 Token 呼叫 kb-service 搜尋（`topK` 預設 4，`ai.rag.top-k`）。
2. 沒有任何結果：`answered=false`、`judgedBy=NO_RESULTS`，不呼叫模型與 Jev。
3. 由 Jev 判斷全部 Top-K 結果是否足以回答（`judgedBy=JEV`）；足以回答時，交給模型與列為來源的是同一組結果；不足時回固定的「找不到」文字，不呼叫模型。
4. Jev 未設定金鑰、逾時（`ai.jev.ask-timeout`，5 秒）或失敗時，退回相關度門檻（`ai.rag.similarity-threshold`，0.4），`judgedBy=THRESHOLD`，並記降級事件。
5. 回應：`{answered, answer, sources: [{sourceType, sourceId, title, score}], judgedBy}`。`sources` 一律取自檢索結果，不採用模型輸出的 id；`answered=false` 時 `answer` 為固定文字、`sources` 為空陣列。
6. `useRag=false`（只限 `ADMIN`，供有無 RAG 的對照）：不檢索、不呼叫 Jev，模型直接回答，`sources` 為空，`judgedBy=DISABLED`。

`judgedBy` 的值：`JEV`、`THRESHOLD`、`NO_RESULTS`、`DISABLED`。kb-service 逾時、連不上或回 5xx 時，問答回 503 `KB_SERVICE_UNAVAILABLE`；模型失敗或逾時回 503 `AI_UNAVAILABLE`。問題、回答與檢索內容不寫進 log。

### 6.5 7 天自動結案

ticket-service 內的排程（不新增 API），每 10 分鐘（`ticket.auto-close.interval`）掃描一次：

- **對象**：狀態為 `RESOLVED`，且最近一次轉為 `RESOLVED` 的時間距今**超過** 168 小時（嚴格大於；剛好 168 小時仍可由負責工程師重開，因此不關閉）的工單。
- **執行**：依 Resolved 時間由舊到新，逐張以獨立交易轉為 `CLOSED`，`changed_by` 為 `SYSTEM`，`reason` 為「Resolved 超過 7 天自動結案」；照常發布 `ticket.status.changed` 與 `ticket.closed`（系統動作沒有 request id）。
- **失敗與併發**：單張失敗（含併發衝突）只記 `ERROR` 並繼續下一張，下次排程再試；與使用者重開同時發生時，由樂觀鎖決定先後，不會兩者都成功。
- 第一次掃描在服務啟動後一個間隔才執行；服務停機期間到期的工單，重啟後最多等一個間隔才會被結案。

## 7. 測試與覆蓋率

### 7.1 執行測試

在專案根目錄執行（需要 JDK 17 與 Maven，見「[2.1 前置需求](#21-前置需求)」）：

```bash
mvn -q test      # 執行測試並產生 JaCoCo 報告
mvn -q verify    # 測試 + 覆蓋率門檻檢查（jacoco:check），約 6 分鐘
```

- 測試使用 H2 與本機假伺服器（JDK 內建的 HTTP server），**不需要啟動 Docker，也不需要任何金鑰**。
- `mvn -q verify` 會逐模組檢查行覆蓋率門檻（60%），未達標則建置失敗。只排除 `*Application` 啟動類別。注意 `-q` 會濾掉 JaCoCo 的 `Rule violated` 警告行，失敗時只看得到 `Coverage checks have not been met.`；要看原文請不加 `-q`，對單一模組重跑（例如 `mvn -pl notification-service verify`）。
- 需要真實金鑰的整合測試（例如 `TicketTriageServiceOpenAiIT`）以 `*IT` 命名，無金鑰時跳過，也不在 `mvn verify` 的執行範圍內。
- JaCoCo 的執行資料寫在 `~/.jacoco-exec/<模組>.exec`（專案路徑含非 ASCII 字元時，寫在 `target/` 會失敗）；報告在各模組的 `target/site/jacoco/`。

### 7.2 JaCoCo 覆蓋率摘要

- **量測日期**：2026-12-10；**程式版本**：commit `214db98`。
- **指令**：`mvn -q verify`。
- **計算方式**：各模組 `target/site/jacoco/jacoco.csv` 的行覆蓋率 = Σ`LINE_COVERED` ÷ Σ（`LINE_COVERED` + `LINE_MISSED`）。報告已依 `pom.xml` 的設定排除 `**/*Application.class`，CSV 內沒有被排除的類別。
- **門檻**：每個模組行覆蓋率 ≥ 60%（`jacoco:check`，逐模組、`BUNDLE`、`LINE`）。

| 模組 | 行覆蓋率 | 已覆蓋行數 ÷ 總行數 | 門檻 | 結果 |
|---|---|---|---|---|
| ticket-service | 97.38% | 1750 ÷ 1797 | 60% | 達標 |
| kb-service | 93.75% | 1140 ÷ 1216 | 60% | 達標 |
| notification-service | 84.14% | 297 ÷ 353 | 60% | 達標 |
| ai-assist-service | 93.96% | 1353 ÷ 1440 | 60% | 達標 |
| dashboard-service | 95.20% | 773 ÷ 812 | 60% | 達標 |

- 報告位置：`<模組>/target/site/jacoco/index.html`（HTML）、`jacoco.csv`。
- 覆蓋率反映的是 H2 與假伺服器環境下的自動化測試，不涵蓋真實 MySQL、RabbitMQ、Chroma、Keycloak、OpenAI、Jev 的整合。

## 8. 維運

### 8.1 日誌

適用於 ticket-service、kb-service、notification-service、ai-assist-service 與 dashboard-service（notification-service 沒有業務 HTTP API，request id 來自消費的事件，見「[6.2 異步通知](#62-異步通知)」）。log 除了輸出到 console（`docker compose logs`），也寫成檔案並保存在 Docker Volume，容器重建後仍保留。

#### 用 request id 查詢

每個回應的 `X-Request-Id` header 就是該次請求的 request id。在專案根目錄用 PowerShell 執行（Windows PowerShell 5.1 可用）：

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\find-log.ps1 <request id>
```

- 同時搜尋五個服務的一般層與重要層（含已輪替的舊檔），列出完整紀錄與堆疊，並標示服務、層級與檔名。重要紀錄兩層各有一份，會列出兩次。
- request id 須完全相同（區分大小寫；查 `abc` 不會列出 `abc-1`）。
- 服務容器停止時也能查詢。腳本會用服務的映像檔啟動唯讀、不連網路、用完即移除的臨時容器讀取 Volume，所以需要 Docker 正在執行，且映像檔仍存在（`docker compose build` 可重建）。
- 結束代碼：`0` 找到紀錄；`1` 全部讀取成功但查無紀錄；`2` 參數錯誤，或 Docker 未啟動、Volume／檔案讀取失敗等，此時結果不完整，不能當作查無紀錄。
- 容器內 log 的時間是 UTC（時間結尾為 `Z`），台灣時間要加 8 小時。

#### 分層保存規則

| 層級 | 檔名 | 內容 | 保留天數 | 大小上限（每個服務） |
|---|---|---|---|---|
| 一般 | `general.log` | 所有 log | 30 天 | 500 MB |
| 重要 | `important.log` | 所有 `ERROR`（含 500 與資料不一致）、401、403、Jev 降級事件（ai-assist-service 以 `WARN` 加重要標記寫入） | 180 天 | 200 MB |

- 重要紀錄兩個檔案都寫。分層只看 log 層級與程式內的標記，不比對訊息文字。
- 每天輪替一次，單一檔案寫滿時也會輪替（單檔大小為上限的十分之一，最多 10 MB）。舊檔名稱如 `general.2026-12-01.0.log`。
- 超過保留天數，或總大小（含使用中的檔案）超過上限時，刪除最舊的檔案。服務啟動時、每次輪替時與之後每小時各清理一次。已刪除的紀錄查不到。
- 使用中的檔案如果超過保留天數都沒有新紀錄，服務啟動時或每小時檢查時會清空重開。
- 每個服務固定寫在 log 根目錄下以服務名為名的子目錄（`ticket-service/`、`kb-service/`、`notification-service/`、`ai-assist-service/`、`dashboard-service/`），共用根目錄也不會寫到或清掉彼此的檔案。

#### 日誌設定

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

#### 日誌已知限制

- 保留與大小清理都以整個檔案為單位：紀錄可能比保留天數多留不到一天；超過大小上限時一次刪掉整個最舊的檔案。
- 檔案寫滿後，下一筆紀錄寫入時才輪替，清理在背景執行，因此總大小可能短暫超出上限（通常約一筆紀錄的大小）。
- 定時清理每小時一次，過期紀錄最多可能多留約一小時。服務停止期間不會清理，這時仍可能查到已過期的紀錄。
- log 目錄無法建立或沒有寫入權限時，服務照常啟動，只輸出到 console，並在啟動輸出顯示「無法寫入 log 檔」的警告。執行中寫入失敗（例如磁碟已滿）也不會讓服務停止。
- 同一個服務的多個實例不能共用同一個 log 根目錄。
- 查詢腳本只查 Docker Volume；本機直接執行服務的 log 請直接開啟 `<LOG_DIR>/<服務名稱>/` 下的檔案。加入本功能前的 log 沒有寫入檔案，查不到。
- HTTP header 無法解析時（例如 header 過大），框架在產生 request id 前寫出的那行 log 沒有 id。

### 8.2 停止與清除

日常使用以下兩個指令，**都會保留資料與 log**：

```bash
# 停止容器（保留容器、資料與 log）
docker compose stop

# 移除容器與網路（資料與 log 仍保留在 Volume）
docker compose down
```

再次啟動用 `docker compose up -d`（不需要重新建置時）。

> **`docker compose down -v` 會永久刪除資料，僅在確定要完全重置時，由你本人執行。**
>
> 加上 `-v` 會刪除 `docker-compose.yml` 宣告的**全部** Volume，且無法復原：
>
> | Volume | 刪除後遺失的內容 |
> |---|---|
> | `mysql-data` | 全部資料庫：`ticket_db`（所有工單與歷程）、`kb_db`（知識庫文章）、`notification_db`（通知歷程）、`dashboard_db`（讀取模型）、`keycloak_db`（Keycloak 的 realm、使用者與角色指派） |
> | `rabbitmq-data` | 所有佇列與尚未處理的訊息，含死信佇列內的訊息 |
> | `chroma-data` | 全部向量。文章向量可由 `POST /api/kb/reindex` 或啟動補索引重建（需要 `OPENAI_API_KEY`）；已結案工單的向量只能由事件重建，沒有補收機制 |
> | `smart-ticket-ticket-logs`、`smart-ticket-kb-logs`、`smart-ticket-notification-logs`、`smart-ticket-ai-assist-logs`、`smart-ticket-dashboard-logs` | 五個服務的全部 log（含保留 180 天的重要層），刪除後 `find-log.ps1` 查不到 |
>
> 前三個 Volume 的實際名稱會加上 compose 專案名稱當前綴（例如 `<專案名稱>_mysql-data`）；五個 log Volume 的名稱固定。完全重置後須重新依「[2.2 啟動步驟](#22-啟動步驟)」啟動。
>
> 本專案的 Compose 驗收（以新的 compose 專案名稱啟動）與 AI agent 都**不使用**這個指令，也不刪除任何 Volume。

### 8.3 疑難排解

- **缺少環境變數**：`docker compose` 報「請在 .env 設定 XXX，不可為空」時，補上該變數後再執行。
- **查看容器狀態與原因**：`docker compose ps -a` 列出全部容器（含已結束的）；`docker compose logs <服務名稱>`（例如 `keycloak`、`ticket-service`）查看輸出；也可用「[8.1 日誌](#81-日誌)」的 `find-log.ps1` 依 request id 查詢。
- **Keycloak 長時間 `starting`**：第一次啟動要建立約百張資料表，可能需要約 5 分鐘（見「[2.2 啟動步驟](#22-啟動步驟)」）。
- **Git Bash（Windows）執行 `docker compose exec` 時路徑被改寫**：在該行前加上 `MSYS_NO_PATHCONV=1`。
- **某個資料庫或帳號不存在**：通常是 `mysql-data` 在較早的版本就已建立，MySQL 不會重跑 `init-db/`，見「[9. 既有環境的手動步驟](#9-既有環境的手動步驟)」。
- **健康檢查失敗**：先確認對應的容器是 `healthy`，再檢查主機連接埠是否被其他程式占用。

## 9. 既有環境的手動步驟

已經用較早版本啟動過、`mysql-data` Volume 或 Keycloak 的 `smart-ticket` realm 已存在時，新版本新增的資料庫、帳號、client 與角色**不會自動套用**。依序處理：

### 9.1 補上 `.env` 的新變數

compose 對整份檔案做變數代入，任何一個必填變數缺少，連單獨 `docker compose up -d mysql` 都會報錯停止，所以請先補齊。依功能對照：

| 功能 | 需要補的變數 |
|---|---|
| Keycloak | `KEYCLOAK_DB_PASSWORD`、`KEYCLOAK_ADMIN_PASSWORD` |
| 身分驗證的測試帳號 | `KEYCLOAK_TEST_EMPLOYEE_PASSWORD`、`KEYCLOAK_TEST_ENGINEER_PASSWORD`、`KEYCLOAK_TEST_ADMIN_PASSWORD` |
| 第三方登入 | `GITHUB_CLIENT_ID`、`GITHUB_CLIENT_SECRET`、`GOOGLE_CLIENT_ID`、`GOOGLE_CLIENT_SECRET` |
| notification-service | `NOTIFICATION_DB_PASSWORD` |
| dashboard-service | `DASHBOARD_DB_PASSWORD` |
| 服務帳號與 AI 分類 | `TICKET_SERVICE_CLIENT_SECRET` |
| AI 功能（選填） | `OPENAI_API_KEY`、`OPENAI_CHAT_MODEL`、`JEV_API_KEY` |

完整清單與說明見「[3. 環境變數與設定](#3-環境變數與設定)」。

### 9.2 `mysql-data` 已存在：手動建立資料庫與帳號

`mysql-data` Volume 已存在時，MySQL 不會重跑 `init-db/` 腳本，下列資料庫與帳號不會自動建立：

- `keycloak_db` 與帳號 `keycloak`
- `notification_db` 與帳號 `notification`
- **`dashboard_db` 與帳號 `dashboard`**（dashboard-service 使用，密碼為 `DASHBOARD_DB_PASSWORD`）

補好 `.env` 後，依序執行：

```bash
docker compose up -d mysql
# 等 mysql 顯示 healthy（docker compose ps）後，手動執行一次初始化腳本
docker compose exec mysql bash /docker-entrypoint-initdb.d/01-create-databases.sh
docker compose up -d --build
```

- 腳本使用 `IF NOT EXISTS`，重複執行不會影響既有的資料庫與帳號；帳號已存在時不會修改其密碼，因此 `.env` 的密碼須與當初建立時相同。
- 在 Windows 的 Git Bash 執行時，容器內路徑會被自動改寫成 Windows 路徑而失敗，請在該行前加上 `MSYS_NO_PATHCONV=1`，或改用 PowerShell 執行（2026-12-10 實測可用）。
- 完成後 `docker compose ps` 顯示 dashboard-service 為 `healthy`，表示 `dashboard_db` 與帳號可用。

### 9.3 Keycloak 已有 `smart-ticket` realm：手動套用新設定

realm 只在不存在時匯入，之後 `keycloak/smart-ticket-realm.json` 與 `.env` 的變更都不會套用到既有 realm：

| 想套用的變更 | 做法 | 會保留既有內容嗎 |
|---|---|---|
| 新增 client `ticket-service` 與角色 `SERVICE`（ticket-service 呼叫 AI 分類用，**必做**） | 在管理主控台手動新增，簡述：「Realm roles」建立 `SERVICE`；「Clients」建立 confidential client `ticket-service`，只啟用 service account；在該 client 的「Service accounts roles」指派 `SERVICE`；secret 與 `.env` 的 `TICKET_SERVICE_CLIENT_SECRET` 一致。詳細步驟見「[既有 realm 手動新增 ticket-service](#既有-realm-手動新增-ticket-service)」 | 保留 |
| 第三方登入（GitHub、Google） | 在管理主控台手動新增兩個 Identity Provider 與角色 mapper，見「[第三方登入的既有 realm 處理](#第三方登入的既有-realm-處理)」 | 保留 |
| 測試帳號固定的使用者 ID | 只能重新匯入 realm，見「[重新匯入 realm](#重新匯入-realm)」 | **不保留** |
| 整個 realm 重來（套用 `.env` 目前的所有值） | 重新匯入 realm | **不保留** |

> **警告：重新匯入 realm 會刪除該 realm 內所有手動建立或修改的內容**（帳號、第三方登入自動建立的帳號、角色指派、`engineer_id`、密碼、client 與手動調整的設定），無法復原。需要保留時請用上表的手動做法，或先自行記下內容。

### 9.4 RabbitMQ 與 Chroma

- **RabbitMQ**：不需要手動操作。新的消費端（ai-assist-service、dashboard-service、kb-service 等）首次啟動時自動宣告自己的佇列；佇列宣告之前發布的事件會被丟棄，不補送（見「[6.1 事件總表](#61-事件總表)」）。RabbitMQ 預設使用者只在 Volume 為空時建立，修改 `.env` 的 `RABBITMQ_PASSWORD` 不會改到既有密碼。
- **Chroma**：不需要手動操作。kb-service 發現向量庫沒有文章向量時會在背景補索引（需要 `OPENAI_API_KEY`）；也可由 `ADMIN` 呼叫 `POST /api/kb/reindex`。已結案工單的向量只能由新的 `ticket.closed` 事件累積。

### 9.5 升級後確認

```bash
docker compose ps
```

確認全部容器為 `healthy`，再依「[2.2 啟動步驟](#22-啟動步驟)」的健康檢查指令逐一檢查五個服務。
