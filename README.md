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

## 停止與清除

```bash
# 停止服務（保留資料）
docker compose down

# 停止服務並清除資料
docker compose down -v
```

## 專案結構

```
├── pom.xml                  # Maven 父 POM
├── docker-compose.yml       # 一鍵啟動
├── init-db/                 # MySQL 初始化腳本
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
