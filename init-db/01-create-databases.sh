#!/bin/bash
# MySQL 容器首次啟動時執行。密碼由環境變數提供（見 .env），不寫進檔案。
set -euo pipefail

# set -u 擋不住「已設定但為空」的變數；明確要求非空，避免建立出空密碼帳號。
: "${MYSQL_ROOT_PASSWORD:?必須在 .env 設定 MYSQL_ROOT_PASSWORD（不可為空）}"
: "${DB_APP_PASSWORD:?必須在 .env 設定 DB_APP_PASSWORD（不可為空）}"
: "${KEYCLOAK_DB_PASSWORD:?必須在 .env 設定 KEYCLOAK_DB_PASSWORD（不可為空）}"
: "${NOTIFICATION_DB_PASSWORD:?必須在 .env 設定 NOTIFICATION_DB_PASSWORD（不可為空）}"
: "${DASHBOARD_DB_PASSWORD:?必須在 .env 設定 DASHBOARD_DB_PASSWORD（不可為空）}"

mysql -uroot -p"${MYSQL_ROOT_PASSWORD}" <<EOSQL
CREATE DATABASE IF NOT EXISTS ticket_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE DATABASE IF NOT EXISTS kb_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

CREATE USER IF NOT EXISTS 'app'@'%' IDENTIFIED BY '${DB_APP_PASSWORD}';
GRANT ALL PRIVILEGES ON ticket_db.* TO 'app'@'%';
GRANT ALL PRIVILEGES ON kb_db.* TO 'app'@'%';

-- Keycloak 專用庫：資料表由 Keycloak 自行建立與管理，業務服務帳號 app 不授權此庫。
-- 字元集依 Keycloak 官方文件（https://www.keycloak.org/server/db，Configuring Unicode support for the database）對 MySQL 的建議（utf8mb4 / utf8mb4_unicode_ci）；Keycloak 建表時沿用資料庫預設值。
CREATE DATABASE IF NOT EXISTS keycloak_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER IF NOT EXISTS 'keycloak'@'%' IDENTIFIED BY '${KEYCLOAK_DB_PASSWORD}';
GRANT ALL PRIVILEGES ON keycloak_db.* TO 'keycloak'@'%';

-- notification-service 專用庫與專屬帳號 notification（architecture.md 2：服務間不共用 schema）。
-- 只授權 notification_db；業務服務帳號 app 不授權此庫，notification 帳號也不授權其他庫。
CREATE DATABASE IF NOT EXISTS notification_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER IF NOT EXISTS 'notification'@'%' IDENTIFIED BY '${NOTIFICATION_DB_PASSWORD}';
GRANT ALL PRIVILEGES ON notification_db.* TO 'notification'@'%';

-- dashboard-service 專用庫與專屬帳號 dashboard（architecture.md 2.1）。
-- 只授權 dashboard_db；其他業務帳號與 dashboard 帳號互不授權。
CREATE DATABASE IF NOT EXISTS dashboard_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER IF NOT EXISTS 'dashboard'@'%' IDENTIFIED BY '${DASHBOARD_DB_PASSWORD}';
GRANT ALL PRIVILEGES ON dashboard_db.* TO 'dashboard'@'%';
FLUSH PRIVILEGES;
EOSQL
