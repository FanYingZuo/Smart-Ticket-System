# 智慧 IT 服務工單系統

企業內部 IT 支援平台。員工開單描述問題，系統自動分類、分派；工程師處理工單直到結案；主管透過儀表板檢視 SLA 達成率。

## 架構

| 服務 | 說明 | 連接埠 |
|---|---|---|
| ticket-service | 工單生命週期、狀態機、SLA 計時 | 8081 |
| kb-service | 知識庫文章管理 | 8082 |
| MySQL 8.0 | 關聯式資料庫（ticket_db、kb_db、keycloak_db） | 3306 |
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
   | `RABBITMQ_PASSWORD` | RabbitMQ 使用者 `app` 的密碼 |
   | `KEYCLOAK_ADMIN_PASSWORD` | Keycloak 初始管理員 `admin` 的密碼 |

   - 任何一個變數缺少或為空，`docker compose up` 會直接報錯並停止。
   - 密碼請只用英數字；含單引號或反斜線會破壞資料庫初始化 SQL。
   - 這些密碼只在第一次初始化時套用（MySQL 帳號、RabbitMQ 使用者、Keycloak 管理員）；之後修改 `.env` 不會改到既有密碼。

3. 啟動所有服務：

   ```bash
   docker compose up --build
   ```

首次啟動需要下載與建置映像檔，約需 5–10 分鐘（視網路速度）；Keycloak 第一次啟動會在 MySQL 建立資料表，約需 3–5 分鐘才會顯示 `healthy`（期間為 `health: starting`，屬正常現象）。可用 `docker compose ps` 確認所有容器都顯示 `healthy`。啟動完成後：

- ticket-service 健康檢查：http://localhost:8081/actuator/health
- kb-service 健康檢查：http://localhost:8082/actuator/health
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

## 日誌

目前適用於 ticket-service 與 kb-service。log 除了輸出到 console（`docker compose logs`），也寫成檔案並保存在 Docker Volume，容器重建後仍保留。

### 用 request id 查詢

每個回應的 `X-Request-Id` header 就是該次請求的 request id。在專案根目錄用 PowerShell 執行（Windows PowerShell 5.1 可用）：

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\find-log.ps1 <request id>
```

- 同時搜尋兩個服務的一般層與重要層（含已輪替的舊檔），列出完整紀錄與堆疊，並標示服務、層級與檔名。重要紀錄兩層各有一份，會列出兩次。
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
- 每個服務固定寫在 log 根目錄下以服務名為名的子目錄（`ticket-service/`、`kb-service/`），共用根目錄也不會寫到或清掉彼此的檔案。

### 設定

| 環境變數 | 預設值 | 說明 |
|---|---|---|
| `LOG_GENERAL_MAX_SIZE` | `500MB` | 每個服務一般層的大小上限（`KB`、`MB`、`GB`，至少 `10KB`） |
| `LOG_IMPORTANT_MAX_SIZE` | `200MB` | 每個服務重要層的大小上限 |
| `LOG_DIR` | 系統暫存目錄下的 `smart-ticket-logs` | log 根目錄，檔案寫在 `<LOG_DIR>/<服務名稱>/`。未設定、空字串或全空白都使用預設值。Docker 內由 `docker-compose.yml` 固定為 `/var/log/smart-ticket` |

- `LOG_DIR` 請使用專門放本系統 log 的目錄：服務會刪除各服務子目錄內過期或超量的 `general*.log`、`important*.log`，不要在裡面放其他需要保留的檔案。
- 測試時服務的 log 固定寫到各模組的 `target/test-logs` 底下，不受 `LOG_DIR` 影響（由 `src/test/resources/config/application.properties` 指定）；清理規則的測試另用 JUnit 建立的獨立暫存目錄。測試不會寫入或清理上述預設目錄。
- Docker Compose：兩個大小設定同時套用到兩個服務（上限仍各自計算），可寫在 `.env` 或啟動前設定在 shell，修改後執行 `docker compose up -d` 才會生效。
- 保留天數固定，沒有設定項。大小設定格式錯誤或小於 `10KB` 時，服務會啟動失敗。
- 兩個 Volume 的名稱固定為 `smart-ticket-ticket-logs`、`smart-ticket-kb-logs`。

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
├── scripts/                 # 工具腳本（find-log.ps1：以 request id 查 log）
├── ticket-service/          # 工單服務
│   ├── Dockerfile
│   ├── pom.xml
│   └── src/
├── kb-service/              # 知識庫服務
│   ├── Dockerfile
│   ├── pom.xml
│   └── src/
└── docs/                    # 規格文件（architecture.md 等）
```

## 技術棧

- Java 17 + Spring Boot 3.3.5
- Spring Data JPA + MySQL 8.0
- Spring Boot Actuator（健康檢查）
- Docker + Docker Compose（multi-stage build）
- Lombok
