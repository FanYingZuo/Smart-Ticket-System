# 討論紀錄 — 智慧 IT 服務工單系統

> 每次聊天的摘要，用於追蹤決策過程與邏輯演變。新的一則加在最上面。

---

## 2026-12-10（四）討論記錄 #58

**本次完成：打 tag `m3`（【人工】）**
- 使用者打 tag 並推送；以 `git ls-remote` 確認遠端 `m3` 指向 `a7da652`。本紀錄與勾選在 tag 之後提交。
- 本次只改文件；程式碼與 `a7da652` 提交前通過 `mvn -q verify` 時相同，未重跑，未另送審查。

**未決事項：**
- 【人工】15 分鐘 Demo 演練尚未做（使用者決定先不做）；`demo.ps1` 與講稿放在專案外，腳本未實跑過。

---

## 2026-12-10（四）討論記錄 #57

**本次完成：Compose 驗收（【人工】）**
- 原專案停止後，以 `docker compose -p m3check up -d --build` 啟動（資料 Volume 為新的，log Volume 沿用），未刪除任何 Volume。
- 9 個容器約 3 分 31 秒全部 healthy（映像層有快取，up 指令 53 秒）；五個服務 health 皆 UP；種子工單與文章各 5 筆，啟動補索引完成。
- 主流程（使用者執行腳本、Claude 讀結果）12/12：開單（AI 分類 P3→P2、分派工程師 1）→ 擱置 → 恢復 → 解決 → 員工結單 → 結案工單 101 收錄並可搜尋 → 問答（Jev 判斷，附來源）→ 儀表板 SLA 與工程師負載。Jev 分數寫回，通知歷程寫入 7 筆，各佇列與死信佇列訊息數 0。
- 前兩次執行有 4 步失敗：工單分給工程師 2，而腳本以工程師 1 操作，回 403／409，屬權限規則正常運作；腳本改為取得分給工程師 1 的工單後通過。
- 真實 MySQL 上停表紀錄正確寫入；`paused_minutes` 為 0，因停表發生在上班時間前。
- 驗收後以 `docker compose -p m3check stop` 停止，容器與 Volume 保留。

**未決事項：**
- 「30 分鐘內從零跑起來」未在沒有映像快取的乾淨機器上量測。
- ai-assist 啟動初期有一筆 `Failed to check/redeclare auto-delete queue(s)` ERROR（RabbitMQ 尚未就緒），之後事件處理正常。
- 7 天自動結案仍未在真實 MySQL 上觀察。
- 剩餘【人工】：Demo 演練、推送並打 tag `m3`。

---

## 2026-12-10（四）討論記錄 #56

**本次完成：Jev 真實呼叫實測（【人工】）**
- Claude 在一次性 ai-assist 容器以容器內金鑰直接呼叫 Jev，10 筆自擬模擬工單（預期值先寫好），不寫入資料庫。全部 200。
- 主管介入、資安事件（門檻 0.7）各 10/10；分數平均絕對誤差：影響範圍 0.21、緊急程度 0.36、處理難度 0.44；延遲中位數 0.24 秒、最大 0.39 秒。
- 使用者授權後更新 `docs/architecture.md` 5.3 與第 7 節兩項；門檻與逾時不變。準備階段併入的兩項 Jev 項目一併勾選；已完成的「推送並打 tag `m2`」補勾。

**未決事項：**
- 樣本只有 10 筆、預期值自訂；(c) 問答把關的延遲與準確率未另外量測。
- 使用者其後授權「更新舊敘述」：README 的驗證狀態、3.2、Jev 段落、9.2，以及 architecture.md 5.4、11.6、13 節兩列已改為實測後的狀態（#53～#55 所記的過時敘述解除）。

---

## 2026-12-10（四）討論記錄 #55

**本次完成：RAG 效果比較（【人工】【文件】）**
- 使用者執行查詢（`test-admin` Token），總管整理成 `docs/rag-eval.md`：6 題各以有、無 RAG 問一次，另以 `/api/kb/search`（topK=10）比較門檻與 Top-K。
- 結論：維持 Top-K 4、門檻 0.4，沒有需要回寫 architecture.md 5.1 的數值變更。
- `test-admin` 在 Keycloak 的密碼已由使用者在管理主控台重設為 `.env` 的值（#53 未決事項解除）。
- 審查：reviewer 指出門檻 0.3 的筆數寫錯（應為 2 筆）與數處敘述過滿，已修正。

**未決事項：**
- chunk size 沒有做比較：現有文章只有 83～127 字，每篇一段，在大於文章長度的範圍內調整不影響索引。progress.md 該項要求記錄 chunk size 的調整，使用者選擇照現況提交。
- 服務啟動後第一次問答曾回 503 `KB_SERVICE_UNAVAILABLE`（kb-service 回應慢於 ai-assist 的呼叫逾時），推定冷啟動，重問成功。
- Jev 判斷可回答時，來源清單包含不相關的低分文章（5.4 既定行為）。

---

## 2026-12-10（四）討論記錄 #54

**本次完成：修正 Jev (b) score 題（#53 未決事項「Jev (b) 真實呼叫失敗」已查明）**
- 原因：`score` 題缺少必填的 `criteria` 陣列，Jev 對整個請求回 422，兩個 `noul` 標記也一起失敗；(c) 只有 `noul` 題所以正常。另外 Jev 的 `score` 由 0 起算（5 級為 0～4），與規格的 1～5 不同。以一次性 ai-assist 容器送假工單內容實測確認。
- 使用者授權後修改：`docs/architecture.md` 5.2、5.3 與修訂紀錄（以「加 1 換算」取代 2026-12-09「不做換算」）；ai-assist-service 的 `jev` 套件與測試（implementer）。
- tester：完整 `mvn -q verify` EXIT=0，1971 個測試、0 失敗、0 略過（`target/surefire-reports` 內一份 2026-12-09 的舊 `TicketTriageServiceOpenAiIT` 報告不是本次結果）。ai-assist 行覆蓋率 94.05%。
- reviewer：程式與測試無阻擋；兩處 5.2 的舊敘述已由總管修正。

**未決事項：**
- 已對真實 Jev 驗證（同日，重建容器後建工單 104，假的釣魚信情境）：`needs_escalation`、`security_incident` 皆 `true`，`difficulty_score` 3.92、`urgency_score` 4.15、`impact_score` 3.99，ai-assist-service 沒有降級或錯誤紀錄。這只確認格式與流程；準確率與逾時仍未實測，`progress.md`「Jev 真實呼叫實測」維持未勾選。
- 授權範圍（5.2、5.3）以外仍有過時敘述，未修改，需使用者同意：architecture.md 5.4（「先依概念格式實作」）、第 7 節 Jev 實測項、11.6、13.2；README.md 的 Jev／OpenAI「未實測」敘述。
- reviewer 建議補一個帶 `confidence`、`legend`、`probabilities` 的解析測試（程式忽略未知欄位），未做。

---

## 2026-12-10（四）討論記錄 #53

**本次完成：m2 的【人工】項目 5 項與 Swagger UI 截圖（使用者操作，Claude 引導與驗證）**
- m2 Demo 演練（同日接續完成）：
  1. 主流程：工單 102（請求 `P3`／`OTHER`，AI 改為 `P2`）自動分派到 `general` 組、工程師 1；test-engineer 擱置 → 恢復 → 解決，test-employee 結單，歷程與停表紀錄正確。為讓新工單分派到 test-engineer，演練前先將工單 3 解決。
  2. Function Calling：`POST /api/assistant/chat` 把工單 1 由 `network` 轉派到 `general`（歷程記「AI 助理依使用者指令轉派」）；同一指令再執行一次回 `REASSIGNMENT_NOT_ALLOWED`。
  3. RAG 問答：`answered=true`、`judgedBy=JEV`，附 4 筆來源。
  4. 失敗情境：停掉 ai-assist-service 後建工單 103，建單成功並保留 `P3`／`OTHER`、`suggestedTeam` 為空，ticket-service 記 `AI 分類失敗，改用建單請求的值：type=CONNECTION_ERROR`。
  5. Structured Output（工單 101、102 的 AI 分類）與 Swagger UI（ticket、kb、ai-assist、dashboard 四頁）。
- Swagger UI 截圖 4 張放在 `docs/images/`。
- 驗證：演練後以 `docker compose stop` 停止容器（資料保留），完整 `mvn -q verify` **EXIT=0**（408 秒）。先前一次背景執行在記憶體不足時被系統中止，非測試失敗。
- 方式：使用者依提供的指令逐步操作；Claude 只讀 repo 內的檔案，驗證時在容器內使用該容器的環境變數，只輸出 HTTP 狀態碼、長度或角色名稱。沒有讀取 `.env`、`.env.example`，也沒有輸出任何密碼、金鑰或 Token。
- `.env` 補齊必填變數：
  - 用只列出變數名稱的 PowerShell 指令比對 compose 的 15 個必填變數，缺少 `DB_APP_PASSWORD`、`KEYCLOAK_DB_PASSWORD`、`NOTIFICATION_DB_PASSWORD`、`DASHBOARD_DB_PASSWORD`、`KEYCLOAK_TEST_ADMIN_PASSWORD`。
  - `1_mysql-data` 已存在，而 `init-db` 用 `CREATE USER IF NOT EXISTS`，不會改既有帳號的密碼，所以 4 個 DB 密碼由使用者自行填入（使用者表示舊值都找得到）。`notification`、`dashboard` 帳號若原本不存在，則由本次執行的腳本以 `.env` 的值建立；Claude 無法確認執行前是否已存在。`KEYCLOAK_TEST_ADMIN_PASSWORD` 填了新值；它只在匯入 realm 時套用，既有 realm 中的 `test-admin` 仍是舊密碼。
  - 使用者另外填了 `OPENAI_API_KEY`、`JEV_API_KEY`；`.env.example` 由使用者自行更新。
  - 踩雷：貼進 `.env` 時連同 Markdown 的程式碼框標記（三個反引號）一起貼入，compose 回報 ``unexpected character "`" in variable name``，整份檔案拒讀。刪除後 `docker compose config -q` exit 0。
- 既有 MySQL：`docker compose up -d mysql` 變成 healthy 後，在 PowerShell 執行 `docker compose exec mysql bash /docker-entrypoint-initdb.d/01-create-databases.sh`，只出現 mysql 用戶端的密碼警告（README 9.2 原註記 PowerShell 做法未實測，這次實測可用）。`docker compose up -d --build` 後 9 個容器全部 healthy，確認 4 個 DB 密碼正確、`dashboard_db` 可用。
- 既有 Keycloak：不需要手動操作。在 ticket-service 容器內用 `TICKET_SERVICE_CLIENT_SECRET` 以 Client Credentials 取 Token，回 200；解開 Token，realm 角色含 `SERVICE`（另有 `offline_access`、`uma_authorization`、`default-roles-smart-ticket`）。推定 realm 先前已用含此 client 的設定檔重新匯入過。
- OpenAI 實測（使用 `test-engineer` 的 Token）：
  1. 建單 AI 分類：請求帶 `SOFTWARE`／`P3`，工單 101 採用 AI 結果 `NETWORK`／`P2`，自動分派到 `network` 組、工程師 3；ticket-service 沒有分類失敗的 log。
  2. 文章索引與搜尋：新增文章 100（VPN 連線逾時排除步驟）。`POST /api/kb/search` 查「在家 VPN 一直逾時怎麼辦」的 Top-4 為文章 100（0.713）、1（0.536）、4（0.298）、5（0.288）。這是自寫 `KbVectorStore`（直接呼叫 Chroma v2 REST）搭配 OpenAI embedding，在 compose 環境第一次真實的端到端索引與搜尋。Chroma 相容性已在 RAG (b) 實作時實測過（Spring AI 1.0.0 原生 Chroma 向量庫不相容，見 architecture.md 5.1「實作定案」），不需要補做。
  3. 問答：`POST /api/assistant/ask` 問「我在家連公司 VPN 一直逾時，該怎麼處理？」，回 `answered=true`、`judgedBy=JEV`，回答依文章 100 的四個步驟整理。sources 為文章 100（0.679）、1（0.565）、5（0.389）、4（0.343），含兩筆低於門檻 0.4 的結果，符合 5.4「Jev 判斷可回答時不再套用相關度門檻」。ai-assist-service 沒有降級事件，表示 Jev (c) 的真實呼叫成功。
- 過程中的失敗（可作為 Demo 失敗情境的素材）：
  - 第一把 `OPENAI_API_KEY` 長度 163，OpenAI 回 401。ai-assist-service 記 `AI 工單分類失敗：reason=CALL_ERROR ... status=401`，`/internal/triage` 回 503 `AI_UNAVAILABLE`；ticket-service 記 `AI 分類失敗，改用建單請求的值：type=HTTP_ERROR`，工單 100 採用請求值、`suggestedTeam` 為空。換成新金鑰（長度 164）後 `/v1/models` 回 200。
  - 換金鑰後，kb-service 啟動補索引時 OpenAI 回 429 `insufficient_quota`（`credit_balance_exhausted`），5 篇文章都記 `知識庫索引失敗 ... type=EMBEDDING`，最後仍記「啟動補索引完成」。約 3 分鐘後 embedding 回 200，重啟 kb-service 後補索引成功。

**未決事項：**
- **Jev (b) 真實呼叫失敗**：工單 100、101 建單後五題都記 `Jev 降級 ... 失敗類型=UPSTREAM_ERROR`（Jev 回非 2xx）。同一把 `JEV_API_KEY` 在 Jev (c) 成功，推測是 (b) 的請求格式與 Jev 不符。log 沒有記錄狀態碼與回應內容，所以限流（429）或暫時性 5xx 等原因也還沒排除。留給 m3「Jev 真實呼叫實測」查明，並回寫 architecture.md 5.2、5.3、第 7 節。
- 啟動補索引在全部文章都失敗時仍記「啟動補索引完成」；失敗後要等下次啟動，或由 `ADMIN` 呼叫 reindex 才會補。#38 已列為保留的審查建議，本次在真實環境重現；是否改善尚未決定。
- 以下「OpenAI 真實呼叫未實測」或「PowerShell 做法未實測」的敘述已經過時，待更新：README.md 文件開頭的驗證狀態、3.2 的「尚未實測」、Jev 判斷結果段落的「真實呼叫尚未實測」（Jev (c) 已成功一次，(b) 仍失敗）、9.2 的 PowerShell 註記；architecture.md 第 7 節「OpenAI 真實呼叫的實測」（未勾選）與 13.5。architecture.md 須使用者明確授權才能修改。
- **資料庫時間與 API 差 8 小時（觀察，未查明）**：工單 100 實際建單時間為台北 03:14，API 回 `createdAt` 2026-12-10T03:14:19.374012，但 MySQL 中 `tickets.created_at` 的原始值是 11:14:19.374012（微秒相同）。應用程式寫入與讀出互相抵銷，但 `data.sql` 直接寫入的種子資料（例如工單 3 的 `2026-11-10 14:00`）經 API 讀出時可能被減 8 小時，SLA 欄位也可能受影響（推論，未以 API 驗證）。可能與 JDBC 的時區設定有關，未檢查設定。可與 #52 提到的「真實 MySQL 上的 SLA 欄位未逐欄核對」一起在 Compose 驗收時查明。
- `test-admin` 在既有 realm 中仍是舊密碼，與 `.env` 的新值不同。需要 ADMIN Token 時（例如 reindex、dashboard API），須先在管理主控台重設密碼。
- PowerShell 5.1 的 `Invoke-RestMethod` 沒有以 UTF-8 解讀回應，中文會顯示成亂碼（資料本身正確）。改用 `Invoke-WebRequest -UseBasicParsing`，再以 UTF-8 解碼 `RawContentStream`，就能正確顯示；README 4.1 的範例沒有提到。
- m2 剩下的【人工】項目：推送並打 tag `m2`（期限今天 23:59）。
- 工單 100～103 與文章 100 是實測與演練留下的資料，保留在開發環境。
- `.env.example` 仍是使用者自己的修改，沒有納入本次 commit。

---

## 2026-12-10（四）討論記錄 #52

**本次完成（/dispatch）：【文件】架構文件 v2**
- 目前階段（里程碑三）可自動化的項目在 #51 已全部完成，剩下的是【文件】與【人工】。依 /dispatch，最前面未勾選且非【人工】的是「架構文件 v2」，需修改 `docs/`，因此先以一次 AskUserQuestion 取得授權，三題都選推薦選項：
  1. 授權把三節寫入 `docs/architecture.md`（含修訂紀錄）。
  2. 位置：新增第 11～13 節，修訂紀錄移到第 14 節（沿用 2026-12-07 把修訂紀錄往後移一節的做法）。
  3. 連帶修正（複選）：4.2 find-log 涵蓋範圍（#51 的未決事項）與 5.2 HALF_UP 字面衝突（#48 的建議）都修。
- 由總管撰寫，implementer 未參與。只修改 `docs/architecture.md`（約 +190／-7 行，LF）；程式碼、README、`.env*` 都沒動。變更範圍：
  - 文件開頭的狀態與最後更新日期。
  - 2.1 一句：已知弱點指向第 13 節的 13.2。
  - 4.2「查詢方式」：find-log 涵蓋 ticket、kb、notification、ai-assist、dashboard 五個服務（原寫「目前涵蓋 ticket、kb、notification」）。
  - 5.2「實作方式」：`score` 由「以 HALF_UP 換算為兩位小數」改為「四捨五入為兩位小數」（程式為 `RoundingMode.HALF_UP`，意思不變）。
  - 第 10 節「架構文件 v2」一句加註已新增為第 11、12、13 節。
  - 新增第 11 節「實作心得與踩雷」（7 小節）、第 12 節「資料一致性策略」（原則、11 列資料流表、順序與併發、資料不一致時會發生什麼）、第 13 節「已知弱點與改進方向」（5 張表）。
  - 原第 11 節「修訂紀錄」改為第 14 節，新增 2026-12-10 一列。
- 撰寫方式：素材取自 architecture.md 第 6、8、9 節與 docs/log.md 的實作與審查紀錄，只寫已發生或已定案的事，沒有新增規格、服務、資料表或依賴；推論或未實測處都已標註。寫入前先以程式與設定檔核對「現況」類的敘述：四個有資料庫的服務都是 `ddl-auto: update` 且沒有 Flyway／Liquibase、`Article` 沒有 `@Version`、臨時停班只檢查 `endsAt` 晚於 `startsAt`、compose 沒有 `restart:` 政策、連接埠綁定、五個服務各有 `logging` 套件、`data.sql` 工單 3、4 用 `hardware` 組別而設定只有 general／network／software、五個 Dockerfile 都沒有 `USER`。
- 本次新發現並寫入第 11 節：專案路徑含非 ASCII 字元（`里程碑1`）時，JaCoCo 的 destfile 在 forked JVM 內亂碼，agent 寫不出 exec，report 與 check 被略過，`mvn verify` 仍 exit 0，門檻等於沒生效（log 中已修正為改寫到 `${user.home}/.jacoco-exec/`，這是第一次整理進架構文件）。
- tester：完整 `mvn -q verify`，**EXIT=0**，約 364 秒（程式碼自上次通過後沒有變動，只改文件）。ticket 1109、kb 262、notification 64、ai-assist 363、dashboard 160，共 1958 個，皆 0 failures、0 errors、0 skipped；各模組 JaCoCo 行覆蓋率與 #51 完全相同（97.38%、93.75%、84.14%、93.96%、95.20%）；無 "Rule violated"、"[ERROR]"、"VM crash"，沒有新的 `hs_err` 檔。
- reviewer：無阻擋項目，建議可以 commit。審查範圍：diff 只在授權清單內，沒有改動既有規格的意思；逐項對照 log 與程式碼，第 11～13 節沒有誇大或編造；交叉引用與表格欄位數正確；無密鑰。reviewer 提出的精確度問題已全部修正：
  - 11.6 的「空字串金鑰會讓服務起不來」補註為依 Spring AI 的要求推定、未實測。
  - 13.4 的 RabbitMQ log 量估計補註僅針對 ticket-service，其他兩個服務為推論。
  - 12.3 的「事件版本嚴格遞增」補註目前只由程式路徑維持，並在 13.1 新增一列。
  - 11.4 的「停表資料不一致時拒絕轉移」限定為離開 Pending，或進入 Pending、Resolved 時殘留未結束紀錄；其他轉移不檢查。
  - 11.4 的「只在 H2 測過」補註 2026-12-01 曾在臨時 MySQL 跑過成功轉移但未逐欄核對 SLA 欄位。
  - 2.1 的指向改為「第 13 節的 13.2」；11.5 的 multipart 補上 ticket-service；11.1 的 JDK 只寫 17；13.3 補上 8081～8085 也綁所有網卡。
  - 與 5.2 的張力：13.1「佇列由消費端宣告」的改進方向改為「由部署腳本預先建立；若要改由發布端宣告須先更新 5.2、9.6 的定案」；第 13 節開頭補「涉及資料表、事件或服務拓撲的改動（例如 outbox）須先更新規格並經使用者決定」。
  - 依 reviewer 補入第 13 節的遺漏弱點（皆已對照 log 或程式）：事件版本遞增只靠程式路徑、隔離層級未固定（依賴 REPEATABLE READ）、容器以 root 執行、不檢查 `aud`／`azp` 與無暴力破解防護、`mysql:8.0` 版本、不相容 `Accept` 仍寫入資料、JaCoCo exec 檔不隨 `mvn clean` 清除。
  - 保留不補：ticket-service `LogFileTest` 曾因非同步 log 等待失敗過一次（已列於 11.1 的測試穩定性）。
  - 修正後沒有再做一次獨立審查，改以總管檢查表格欄位數（第 11～14 節 0 個不一致）與 `git diff` 範圍代替。

**未決事項：**
- 第 13 節的「改進方向」只是建議，不是承諾；其中 outbox、改由發布端宣告佇列等需要先更新規格並由使用者決定。
- 「`mysql:8.0` 已於 2026-04 停止支援」是 log 中 reviewer 的說法，本次未另行查證。
- 「真實 MySQL 上的 SLA 欄位是否正確」仍未逐欄核對（2026-12-01 的臨時環境只跑過轉移）；【人工】Compose 驗收時請順便檢查。
- 進入 m3 前，里程碑三剩下的都是【人工】或需要人工資料的項目：RAG 效果比較（`docs/rag-eval.md`，需 `OPENAI_API_KEY` 與使用者的 Token）、Compose 驗收、Swagger UI 截圖、Jev 真實呼叫實測、Demo 演練、推送並打 tag `m3`。總管沒有可自動化的下一項。
- **m2 期限是今天 2026-12-10 23:59**：m2 的【人工】項目（`.env` 與既有 Keycloak／MySQL 手動步驟、OpenAI 實測、Demo 演練、推送並打 tag `m2`）仍未勾選。
- `dashboard-service/hs_err_pid15428.log` 仍在（#51 提過，被 `.gitignore` 的 `*.log` 忽略）；刪除須先取得使用者同意。
- `.env.example` 仍為使用者自己的修改，未納入本次 commit（請手動加 `JEV_API_KEY=` 假值行）。

---

## 2026-12-10（四）討論記錄 #51

**本次完成（/dispatch）：README 定稿**
- 規格沒有缺口，但 #22 留有一項未決：README「停止與清除」的 `docker compose down -v` 如何處理。已用一次 AskUserQuestion 詢問，使用者選「保留但加強警告」，只改 README.md，未改 `docs/architecture.md`（本次沒有任何其他 `docs/` 修改，除收尾的 progress 勾選與本則紀錄）。
- 只修改 `README.md`（由 1 個檔案改寫，約 460 行 → 1025 行，維持 CRLF，與 git 的 autocrlf 一致）。章節重新編排為 9 章，目錄在開頭：
  1. 系統概覽：服務與連接埠表（含資料庫、帳號）、兩張 Mermaid 架構圖（元件與同步呼叫、RabbitMQ 事件流）、技術棧、專案結構。
  2. 快速啟動：前置需求、啟動步驟、啟動後網址。
  3. 環境變數與設定：必填 15 個（逐一對照 compose 的 `${VAR:?...}`）、選填（`OPENAI_API_KEY`、`OPENAI_CHAT_MODEL`、`JEV_API_KEY`、`LOG_*_MAX_SIZE`）、compose 固定傳入的服務間變數、可調整的應用程式設定（`ai.jev.*`、`ai.rag.*`、`ticket.auto-close.interval`、`kb.index.chunk-size` 等）、規則式分派與工作日曆設定。
  4. 使用系統：取得 Token、Swagger UI（四個服務，補上 dashboard-service）、API 清單（ticket 11、kb 8、ai-assist 4、dashboard 3 個端點，含角色）。
  5. 身分驗證與授權（沿用既有內容）。
  6. 事件與 AI 流程：事件總表（routing key、發布端、消費端、佇列、死信佇列）、異步通知、Jev 判斷結果流程、已結案工單收錄與 RAG 問答、7 天自動結案。
  7. 測試與覆蓋率：JaCoCo 摘要。
  8. 維運：日誌（標題保留，compose 註解引用）、停止與清除（`down -v` 改為「僅在確定要完全重置時由你本人執行」，列出會被刪除的 Volume，註明 Compose 驗收與 AI agent 都不使用）、疑難排解。
  9. 既有環境的手動步驟：補 `.env`、`mysql-data` 已存在時建立 `dashboard_db` 等庫與帳號、Keycloak 既有 realm 新增 client `ticket-service` 與角色 `SERVICE`、RabbitMQ 與 Chroma、升級後確認。
- 已補上先前紀錄留給 README 定稿的項目：`ai.jev.ask-timeout` 與 `JEV_API_KEY` 的問答用途（#49）、`ticket.auto-close.interval`（#48）、`JEV_API_KEY` 與 ai-assist-service 的 RabbitMQ 變數（#47）、Jev 結果的消費流程與死信佇列、文章 API。
- JaCoCo 覆蓋率摘要（README 7.2，量測日期 2026-12-10，對應 commit `214db98`，來源為各模組 `target/site/jacoco/jacoco.csv`）：

  | 模組 | 已覆蓋 ÷ 總行數 | 行覆蓋率 |
  |---|---|---|
  | ticket-service | 1750 ÷ 1797 | 97.38% |
  | kb-service | 1140 ÷ 1216 | 93.75% |
  | notification-service | 297 ÷ 353 | 84.14% |
  | ai-assist-service | 1353 ÷ 1440 | 93.96% |
  | dashboard-service | 773 ÷ 812 | 95.20% |

  implementer、reviewer、tester 三方各自計算，數字一致，也與 #50 相同。
- tester：
  - 第一次完整 `mvn -q verify`：**EXIT=1**，約 367 秒。前四個模組通過；dashboard-service 的 surefire 測試 JVM 崩潰（`The forked VM terminated without properly saying goodbye`），`dashboard-service/hs_err_pid15428.log` 顯示 `EXCEPTION_ACCESS_VIOLATION`，位置在 JDK 內部 `LambdaForm.compileToBytecode()`（Temurin 17.0.21.1、jacoco agent 0.8.12、載入 `AuthorizationTest` 的 Spring context 之後）。不是測試或覆蓋率失敗。單獨 `mvn -q verify -pl dashboard-service` 通過（EXIT=0，160 個）。
  - 因 CLAUDE.md 要求通過驗證，另再完整重跑一次：**EXIT=0**，380 秒，無 "Rule violated"、"[ERROR]"、"VM crash"。ticket 1109、kb 262、notification 64、ai-assist 363、dashboard 160，共 1958 個，皆 0 failures、0 errors、0 skipped。
  - 本任務只改 README，沒有改程式碼，所以 JVM 崩潰與本次變更無關；但這是這個專案在 Windows 上第一次出現的 JVM 層級崩潰，列入未決事項。
- reviewer：無阻擋項目，建議可以 commit。逐項對照原始碼確認：必填變數 15 個、選填與 compose 固定變數、各 `application.yml` 的屬性與預設值、API 清單（四個服務共 26 個端點與角色）、事件總表與死信佇列名稱、Swagger UI 免 Token、兩張 Mermaid 圖沒有圖上有但程式沒有的元件、無真實密碼或金鑰、89 個內部錨點全部有效、未連結不存在的檔案、舊 README 的實質內容沒有遺失或改變語意。
  - 建議項目已處理 2 項（皆為描述不精確）：架構圖說明改為「同步呼叫（HTTP 或資料庫連線）」；`JEV_API_KEY` 未設定的降級說明改為「每次有檢索結果的問答」，並註明 `NO_RESULTS`、`DISABLED` 不呼叫 Jev、不產生降級事件（已對照 `AskService`）。其餘 3 項保留：圖一未畫四個服務連 Keycloak 取 JWK 的箭頭（文字已說明）、專案結構未列根目錄的 `派工模式使用說明.md` 與兩個 PDF、「約 5–10 分鐘」為舊 README 就有的估計。修正後只改 README 兩句，沒有再做獨立審查，由總管以 grep 確認兩句與 `git diff --stat` 相符。

**未決事項：**
- **Mermaid 兩張圖沒有實際渲染**：implementer 想安裝 mermaid 驗證被權限拒絕，reviewer 只能人工檢查語法。請在 GitHub 預覽或 VS Code 看一次。
- **dashboard-service 測試 JVM 崩潰一次**（見上）：若在 m3 前再出現，考慮升級 JDK 修補版或調整 surefire 的 `argLine`；目前不處理。`dashboard-service/hs_err_pid15428.log` 是崩潰留下的檔案，被 `.gitignore` 的 `*.log` 忽略，沒有進 commit；是否刪除由使用者決定（刪檔須先取得同意）。
- README 中以下都標為「尚未實測」，需靠【人工】項目補：全新 clone 30 分鐘啟動、Compose 全新環境驗收、OpenAI 與 Jev 真實呼叫、以第三方登入的 Token 呼叫 API、7 天自動結案的查詢在真實 MySQL 上的行為、Keycloak 管理主控台的欄位名稱。
- architecture.md 4.2 寫 `find-log.ps1`「目前涵蓋 ticket、kb、notification」，與同節「範圍」及腳本實況（五個服務）不一致；README 依腳本寫五個，未自行修改 architecture.md。架構文件 v2 時可一併修正。
- `ticket-service` 的 `data.sql` 種子工單 3、4 的組別為 `hardware`，但 `ticket.assignment` 設定只有 general、network、software（implementer 的順帶觀察，未驗證、非本任務範圍）。
- CLAUDE.md 的健康檢查清單沒有 notification-service（8083），README 已依 compose 列入。
- `.env.example` 仍為使用者自己的修改，未納入本次 commit（沿 #47～#50：請手動加 `JEV_API_KEY=` 假值行）。
- 里程碑三的可自動化項目到此全部完成；剩下的是【文件】（架構文件 v2、rag-eval）與【人工】項目。m2 的【人工】項目（`.env` 與既有 Keycloak／MySQL 手動步驟、OpenAI 實測、Demo、推送並打 tag `m2`）期限為今天 2026-12-10 23:59。

---

## 2026-12-10（四）討論記錄 #50

**本次完成（/dispatch）：測試覆蓋率門檻調為 0.60**
- 依 architecture.md 第 10 節（m3 每個模組行覆蓋率 ≥ 60%）實作，規格沒有缺口，未向使用者提問，`docs/architecture.md` 未修改。
- 變更只有兩處：
  - 根 `pom.xml` 第 105 行：`jacoco:check` 的 `<minimum>` 由 `0.40` 改為 `0.60`。其餘設定（逐模組 `BUNDLE`、`LINE`、`COVEREDRATIO`、只排除 `**/*Application.class`、destFile、三個 execution 與 phase）原封不動；沒有新增排除、沒有在各模組 pom 覆寫門檻，沒有 `skip` 之類的放寬手段（reviewer 以 grep 全部 pom 確認）。
  - `README.md` 第 341 行：「行覆蓋率門檻（40%）」的 `40%` 改為 `60%`，其餘文字不變。這是總管同意的最小同步：不改，README 會與實際門檻不符。README 定稿（版面、架構圖、環境變數表、API 清單、JaCoCo 覆蓋率摘要）仍是另一個任務，這一行定稿時會被整段審視，兩者不衝突。
- 沒有補測試，也沒有改任何程式碼：各模組實測覆蓋率都遠高於 60%。
- 門檻確實有效（implementer 的變異驗證）：暫時把門檻改成 0.90，`mvn -pl notification-service verify` 失敗，輸出 `Rule violated for bundle notification-service: lines covered ratio is 0.84, but expected minimum is 0.90`；改回 0.60 後通過；最終 pom 與備份相比只有該數值不同。
  - 注意：`mvn -q` 會濾掉 jacoco 的 WARNING（"Rule violated" 那行），失敗時只看得到 `[ERROR] ... Coverage checks have not been met.`；要看原文請不加 `-q` 對該模組重跑。
- tester：全專案 `mvn -q verify`，EXIT=0，約 5 分 40 秒，無 "Rule violated"、"[ERROR]"。ticket 1109、kb 262、notification 64、ai-assist 363、dashboard 160，共 1958 個，皆 0 failures、0 errors、0 skipped。JaCoCo 行覆蓋率與新門檻 0.60 的差距：

  | 模組 | 行覆蓋率 | 與 0.60 的差距 |
  |---|---|---|
  | ticket-service | 97.38% | +37.38 點 |
  | kb-service | 93.75% | +33.75 點 |
  | notification-service | 84.14% | +24.14 點 |
  | ai-assist-service | 93.96% | +33.96 點 |
  | dashboard-service | 95.20% | +35.20 點 |

  `LogFileTest`、`ModelFailureLogTest` 沒有偶發失敗。ai-assist 的 `TicketTriageServiceOpenAiIT`（3 個略過）是 `target/surefire-reports` 的舊報告，不計入。
- reviewer：無阻擋項目，建議可以 commit。建議項目為：commit 不帶入 `.env.example`、log 記錄 README 最小同步與覆蓋率餘裕（均已處理，見本則）。reviewer 另確認：全專案沒有其他與事實不符的 40% 或 0.40 門檻敘述（docs/architecture.md、docs/progress.md 里程碑二、docs/log.md 的相關字樣是規格原文或歷史紀錄，應保留）；CLAUDE.md、`.claude/agents/tester.md`、`.claude/commands/dispatch.md` 只寫「門檻設定前後」，沒有寫死數值，不需修改。

**未決事項：**
- 餘裕最小的是 notification-service（84.14%，餘 24.14 點）；日後在該模組大量新增程式碼而不補測試時才需留意，目前其他模組都超過 33 點。
- README 的 JaCoCo 覆蓋率摘要（各模組實測百分比）留給「README 定稿」，本次只同步門檻數字。
- 變異驗證與 tester 的覆蓋率都是在本機 H2 與假伺服器環境下取得；覆蓋率門檻不涵蓋真實 MySQL、RabbitMQ、Chroma、Keycloak 與 Jev 的整合，這些只能靠【人工】Compose 驗收。
- `.env.example` 仍為使用者自己的修改，未納入本次 commit（沿 #47～#49：請手動加 `JEV_API_KEY=` 假值行）。

---

## 2026-12-10（四）討論記錄 #49

**本次完成（/dispatch）：Jev (c) 問答把關（ai-assist-service）**
- 本輪接手上一輪中斷留下的草稿：工作樹已有主程式與測試，未驗證、未審查。implementer 先逐項盤點再補齊，之後才跑 tester 與 reviewer。依 architecture.md 5.4 實作，規格沒有缺口，未向使用者提問，`docs/architecture.md` 未修改。派工前已告知使用者：真實呼叫需要 `JEV_API_KEY`，派工本身不需要。
- 行為（`POST /api/assistant/ask`）：
  - 沒有檢索結果：`NO_RESULTS`，不呼叫 Jev 與模型。`useRag=false`：`DISABLED`，不檢索也不呼叫 Jev。
  - 其餘由 Jev 判斷全部 Top-K 結果（`answerable`，`noul`，≥ 0.7，與 (b) 共用 `ai.jev.threshold`）。可回答時，交給模型與列為來源的是同一組全部結果，不再套相關度門檻，`judgedBy=JEV`；不可回答時回固定的找不到文字，不呼叫模型，`judgedBy=JEV`。
  - Jev 失敗（未設定 `JEV_API_KEY`、逾時、非 2xx、連線錯誤、回應不合法、題目缺漏、型別不符、超出範圍）：退回相關度門檻（0.4，含等號），`judgedBy=THRESHOLD`，記一筆降級事件，問答照常運作。
  - 逾時 5 秒，由新增的 `ai.jev.ask-timeout` 設定，同步呼叫、不重試；(b) 的 10 秒不受影響。
  - 送給 Jev 的每筆檢索內容最多 500 字（以 Unicode 字元計，不切在代理對中間）；交給模型的 prompt 仍是完整內容。
- 新增與修改：
  - 新增 `JevAnswerabilityService`（唯一呼叫 Jev 的問答把關入口，不丟例外）、`JevAnswerableResult`、`JevEvidence`。
  - `JevConverter` 新增 `toAnswerableRequest`、`parseAnswerable`；(b) 的 `parse` 抽出共用的 `readRoot`、`readAnswer`，reviewer 對照被刪除的行確認行為等價。`answerable` 刻意不放進 `JevQuestion`，避免 (b) 的請求多出一題。
  - `JevClient` 新增 `call(body, timeout)`，逾時同時是連線、單次請求與整體等待上限，不跟隨 redirect；每種逾時值各用一個 `HttpClient`（以 `ConcurrentHashMap` 快取）。
  - `JevProperties` 新增 `askTimeout`（預設 5 秒，0 或負值啟動即失敗）；有兩個建構子，須以 `@ConstructorBinding` 指定綁定用的那一個（Spring Boot 3.3.5）。
  - `AskService`、`AssistantController`、`AskReply`、`JudgedBy` 與 Swagger 說明同步更新。
  - 沒有改動 pom.xml、docker-compose.yml（`JEV_API_KEY` 上一輪已傳入）與其他模組。
- 降級事件：WARN 加重要標記，內容只有題目（`answerable`）與失敗類型，request id 由 log pattern 的 MDC 帶入；成功時不記；每次問答最多一筆。測試以真實 logback 設定證明寫入 `important.log` 與 `general.log`，且不含問題、檢索內容、Jev 回傳原文、例外訊息與金鑰。
- 測試：ai-assist-service 233 → 363（新增 130 個）。以本機假伺服器替代 Jev，不需要金鑰。測試預設 `ai.jev.api-key=`（空），避免開發者環境的 `JEV_API_KEY` 讓測試真的呼叫 Jev，並有 `AiAssistContextTest` 證明。
  - implementer 做了 13 項變異驗證並已還原（reviewer 確認目前是原始版本）：`>=` 改 `>`、500 改 499／501、以 UTF-16 char 計字數、noul 上下界、移除數值型別檢查、Jev 可回答路徑又套 0.4、退回路徑 `>=` 改 `>`、降級 log 去掉重要標記、問答誤用 (b) 的 10 秒逾時、(b) 誤用 `askTimeout`、移除測試預設空金鑰。每項都有測試失敗。
- 自行決定（規格沒寫，implementer 決定，reviewer 接受，都在「先依概念格式實作」的範圍內）：
  - `state` 欄位命名：`question`、`results`（每筆 `sourceType`、`sourceId`、`title`、`content`）。規格只寫「使用者問題與檢索結果（文章 id、標題、內容片段）」。已在程式註解標明「規格未定，實測後調整」。
  - `title` 或 `content` 為 null 時送空字串。
  - 失敗類型沿用 (b) 的 `JevFailureType`，沒有新增類型；回應若帶 `type`，必須是 `noul`，否則為 `TYPE_MISMATCH`（與 (b) 共用 `readAnswer`）。
  - `JevAnswerabilityService.judge` 假設呼叫端已確認結果非空，由 `AskService` 負責。
- reviewer：無阻擋項目，建議可以 commit。建議項目的處理：
  - 已修正（測試微調，implementer 完成後重跑 tester）：
    - `AskJevFlowTest` 補「請求 body 不含 Jev 金鑰」斷言，並以變異驗證確認新斷言會失敗。
    - `failure_isNeverRetried` 的註解與內容不符，改為 5xx 與逾時（300 毫秒短逾時、無固定睡眠）各驗證一次。
    - `AskJevApiTest` 的 `ai.jev.ask-timeout` 由 1 秒改 3 秒，降低高負載環境偶發誤退回門檻的風險（此專案的 `ModelFailureLogTest` 已有兩次穩定性修正）；「經過時間 < 8 秒」的斷言維持，仍小於 (b) 的 10 秒，能擊殺「誤用 (b) 逾時」的變異。逾時測試因此多約 2 秒。
  - 保留不改，理由：
    - `JevProperties` 的 5 參數建構子：正式程式不使用，只有 6 個既有測試檔約 13 處呼叫；保留可避免改動既有測試，`JevAskTimeoutPropertiesTest` 以 Binder、application.yml、Spring context 三條路徑驗證綁定。
    - `JevClient` 的 `HttpClient` 快取理論上無上限：實際鍵只有 `timeout`、`askTimeout` 兩個設定值，沒有呼叫端傳入任意值；Java 17 的 `HttpClient` 無 `close()`，沒有資源問題。
    - `AiAssistContextTest` 新測試的註解「不受環境變數影響」只對 `JEV_API_KEY` 成立；relaxed binding 形式的 `AI_JEV_APIKEY` 優先權較高，仍可蓋過測試預設，影響可忽略。
    - Swagger 說明寫出內部設定鍵 `ai.jev.ask-timeout`：與實際行為一致，`OpenApiDocsTest` 有斷言。
  - 行為提醒（符合 5.4，只是重要層有雜訊）：未設定 `JEV_API_KEY` 時，每次問答都會記一筆 `NOT_CONFIGURED` 降級 WARN。既有的 `AskApiTest` 未修改：測試預設空金鑰，它現在實際測的是退回門檻路徑，`judgedBy=THRESHOLD` 的斷言仍成立；Jev 路徑由 `AskJevFlowTest`、`AskJevApiTest` 涵蓋。
- tester：`mvn -q verify` 共跑兩次（修正前後），皆 EXIT=0，無 "Rule violated"、"[ERROR]"。第二次（00:03 完成，約 6 分 20 秒）：ticket 1109、kb 262、notification 64、ai-assist 363、dashboard 160，皆 0 failures、0 errors、0 skipped。JaCoCo 行覆蓋率：ticket 97.38%、kb 93.75%、notification 84.14%、ai-assist 93.96%、dashboard 95.20%，皆高於 0.40。`AskJevFlowTest` 37 個、`AskJevApiTest` 8 個，皆通過；`LogFileTest`、`ModelFailureLogTest` 沒有偶發失敗。ai-assist 的 `TicketTriageServiceOpenAiIT`（3 個略過）是 `target/surefire-reports` 中的舊報告，不在 verify 的 include 範圍內，不計入。

**未決事項：**
- **Jev 真實請求與回應格式仍未實測**（【人工】「Jev 真實呼叫實測」，需 `JEV_API_KEY`）：
  - `state` 帶巢狀陣列 `results`，欄位名稱是自行擬定的；architecture.md 5.2 概念格式的 `state` 只有平面字串。
  - 風險：若真實 Jev 不接受巢狀結構，問答會一律回 `UPSTREAM_ERROR` 而退回相關度門檻，功能照常但不報錯，只有重要層的降級 WARN 看得出來。實測時請特別檢查，並確認 `answerable` 的 `instructions` 措辭與回應結構。
  - 實測後只改 `JevConverter.toAnswerableRequest`、`parseAnswerable` 與 architecture.md 5.2、5.4、第 7 節。
- `.env.example` 仍為使用者自己的修改，未納入本次 commit（沿 #47、#48：請手動加 `JEV_API_KEY=` 假值行）。
- README 的環境變數表尚未列 `ai.jev.ask-timeout` 與 `JEV_API_KEY` 的問答用途，留給「README 定稿」。
- 沒有 Jev 金鑰的環境（含 compose 預設）：問答一律走相關度門檻，且每次記一筆降級 WARN；要看到 `judgedBy=JEV` 須在 `.env` 設定 `JEV_API_KEY`，並由【人工】實測確認。
- 未執行 `docker compose up` 與真實 Jev 的端到端驗證（本次以假伺服器與測試替身）。

---

## 2026-12-09（三）討論記錄 #48

**本次完成（/dispatch）：7 天自動結案（ticket-service）**
- 依 architecture.md 3.2 實作，規格沒有缺口，未向使用者提問，`docs/architecture.md` 未修改。
- 新增：
  - `service/ResolvedTicketAutoCloser`：`closeExpiredResolved()` 為單次掃描（可用固定 `Clock` 直接呼叫），`runScheduled()` 為排程入口，接住所有 `RuntimeException`，只記 ERROR 與例外類型。
  - `autoclose/AutoCloseProperties`（`ticket.auto-close.interval`，`Duration`，預設 `PT10M`，0 或負值啟動即失敗）、`autoclose/AutoCloseConfig`（`@EnableScheduling` 加 `SchedulingConfigurer`）。
  - `TicketRepository.findAutoCloseCandidateIds(cutoff)`：JPQL `JOIN` 歷程、`GROUP BY t.id HAVING MAX(changedAt) < :cutoff ORDER BY MAX(changedAt), t.id`，只取 id；Resolved 時間取歷程中最近一次轉為 RESOLVED。
- 沿用既有 `TicketTransitionService.transitionWithoutPermissionCheck`（原本就預留給系統動作），停表、SLA、歷程與兩則事件都由既有 `apply` 處理，沒有複製轉移邏輯。`changed_by` 沿用 `AutoAssignmentService.SYSTEM`，`reason` 為「Resolved 超過 7 天自動結案」。
- `TicketTransitionService.REOPEN_WINDOW` 由 private 改為 package-private，自動結案與重開共用同一個 168 小時常數（單一來源）；轉移與重開邏輯未變（reviewer 以 diff 確認只有可見度與 javadoc）。
- 邊界：Resolved 後剛好 168 小時不關閉，多 1 微秒才關閉，與重開期限在同一瞬間互補（有測試）。implementer 做了變異驗證（`<` 改 `<=` 有 5 個測試失敗，`MAX` 改 `MIN` 有 2 個失敗，皆已還原；reviewer 確認目前程式碼為嚴格小於與 MAX）。
- 事件：沒有 HTTP 請求，因此 MDC 沒有 request id，`ticket.status.changed` 與 `ticket.closed` 的 `requestId` 為 null、AMQP 不帶 `X-Request-Id`；各發布一次、提交後才發布（測試以另一條連線證明）。
- log：每次掃描有候選才記一行 INFO（待結案與成功張數）；單張失敗記 ERROR（工單 id 與例外類型，不含堆疊、例外原文與工單內容）。
- 測試：50 個新測試（ticket-service 1059 → 1109）。
  - 邊界與最近一次 Resolved、排序、單張失敗以 H2 CHECK 約束讓 commit 時失敗並證明只回滾該張（同時證明 package-private 的 `@Transactional` 經代理確實生效）、使用者重開與自動結案的樂觀鎖衝突只有一方成功、`runScheduled` 不丟例外、排程確實觸發且無固定 sleep、屬性驗證。
  - `AutoCloseScheduledRunTest` 用專屬 H2 加 `@DirtiesContext(AFTER_CLASS)`，避免 50 毫秒的高頻排程掃到共用 `testdb`。
- 自行決定（規格沒寫，總管或 implementer 決定，reviewer 接受）：
  - 用 `SchedulingConfigurer` 取代 `@Scheduled`：後者的 `fixedDelayString` 只收 ISO-8601 或毫秒，不收 `10m` 簡寫，也無法在綁定階段驗證。
  - 固定延遲（上一輪結束後再等一個間隔），不會重疊；第一次執行延後一個間隔（initialDelay = interval），不新增 enabled 屬性，使既有測試不被新排程干擾。
  - 屬性與排程設定放新套件 `autoclose`，掃描與轉移呼叫放 `service`（才能呼叫 package-private 方法）。
  - RESOLVED 卻沒有任何「轉為 RESOLVED」歷程（資料不一致）的工單，查詢不會選中，也不記 log。重開路徑對同樣情況會丟 `TicketDataInconsistencyException`；規格未定義，維持靜默略過。
  - 掃描後、處理前使用者先把工單結案（變成非法轉移）：依規格只記 ERROR 並繼續，不另做靜默略過。
  - 不做批次上限、分頁；只考慮單一實例，沒有分散式鎖（已寫在類別註解）。
- reviewer：無阻擋項目；建議項目均保留不改：
  - ERROR 可再附 `BusinessException` 的 `errorCode`（自訂代碼不含敏感資料，可分辨 `INVALID_STATUS_TRANSITION` 與 `TICKET_NOT_FOUND`），不附也不違規。
  - 所有共用 `testdb` 的 `@SpringBootTest` context 現在都帶有 PT10M 的真實排程，context 快取期間若超過 10 分鐘就可能背景觸發；目前 ticket-service 測試總時間約 140 秒，不會發生，套件大幅變長時需留意。
  - 真實 MySQL 上，使用者重開與自動結案同時進行時可能是死鎖而不是樂觀鎖失敗；自動結案端接住所有 `RuntimeException`，「不會兩者都成功」仍成立；使用者端的行為與既有的並行轉移相同，不是本次引入。
  - 測試以 H2 專屬 DDL（`ALTER TABLE ... CHECK`）製造單張失敗，只在測試與 `try/finally` 內，測試環境本來就是 H2，可接受。
- tester：`mvn -q verify`，EXIT=0，約 7 分 22 秒。ticket 1109、kb 262、notification 64、ai-assist 233、dashboard 160，皆 0 failures、0 errors、0 skipped。JaCoCo 行覆蓋率：ticket 97.38%、kb 93.75%、notification 84.14%、ai-assist 93.87%、dashboard 95.20%，皆高於 0.40。LogFileTest、ModelFailureLogTest 與新增的排程測試都沒有偶發失敗。
  - 更正（影響 #47）：tester 發現 ai-assist 的 3 個 Skipped 是舊報告檔，不是 verify 的結果；#47 對應那一行已修正。

**未決事項：**
- 候選查詢只在 H2 驗證，MySQL 上是否合法只靠靜態判斷（標準 `JOIN / GROUP BY t.id / HAVING MAX / ORDER BY MAX`，符合 `ONLY_FULL_GROUP_BY`）；【人工】Compose 驗收時請在真實 MySQL 上觀察一次（例如把一張 Resolved 工單的歷程時間改到 8 天前，等排程或重啟後 10 分鐘看是否變為 Closed）。
- 持續失敗的工單（例如資料不一致）每個間隔會記一次 ERROR，沒有退避；這是規格「下次排程再試」的直接結果。
- `ticket.auto-close.interval` 尚未列入 README 的設定說明，留給「README 定稿」。
- 自動結案之後 `ticket.closed` 才有系統動作的觸發路徑；RAG (d) 上線前已結案的工單不補收（沿 #46，已知限制）。
- 第一次排程在服務啟動後 10 分鐘才執行；服務停機期間到期的工單，重啟後最多等一個間隔才會被結案。
- `.env.example` 仍為使用者自己的修改，未納入本次 commit（沿 #47：請手動加 `JEV_API_KEY=` 假值行）。

---

## 2026-12-09（三）討論記錄 #47

**本次完成（/dispatch）：Jev (b) ai-assist-service 端**
- 本輪接手上一輪中斷的工作：上一輪 dispatch 已定案兩項決定並寫入 architecture.md（`docs/` 修改在程式檔之前），程式與測試草稿已在工作樹但未驗證、未審查、未收尾。本輪由 implementer 先逐項盤點草稿再補齊，之後才跑 tester 與 reviewer。
- 已定案並寫入 architecture.md（上一輪，使用者決定）：
  - 分數原樣送出 Jev 的 1～5 刻度，不做刻度換算；超出 1～5 或缺漏為 null（5.2、5.3）。5.2「實作方式」的「以 HALF_UP 換算為兩位小數」只指四捨五入。
  - compose 的 ai-assist-service 以 `JEV_API_KEY: ${JEV_API_KEY:-}` 傳入（第 10 節）。
  - progress.md 的「目前階段」由里程碑二衝刺移到里程碑三（里程碑二剩下的都是【人工】項目）。
- ai-assist-service：
  - 消費 `ticket.created`（佇列 `ai-assist.ticket-created`，死信 `ai-assist.ticket-created.dead` → `ai-assist.ticket-created.dlq`），重試 3 次（1s、2s、4s）後進死信；毒訊息直進死信；容器在 RabbitMQ 連不上或帳密被拒時只在背景重連（5 秒起、上限 60 秒），不影響啟動。
  - 一個請求取得五題（兩個 `noul`、三個 `score`），`JevConverter` 為唯一知道 Jev 格式的類別；`noul` 範圍 0～1、`score` 範圍 1～5，先檢查原值再 HALF_UP 兩位小數；門檻 0.7（≥ 為 true）；逾時 10 秒、不重試、不跟隨 redirect。
  - 未設定或空白的 `JEV_API_KEY`：不發任何 HTTP 請求，五項為 null，各記一筆 `NOT_CONFIGURED` 降級事件。
  - 降級事件為 WARN 加重要標記，只含工單 id、事件 id、題目與失敗類型；測試以真實 logback 設定證明寫入 `important.log` 與 `general.log`，且不含 title、description、Jev 回傳原文與金鑰。
  - 發布 `ticket.jev.result`：新的 `eventId`（同時為 messageId），`X-Request-Id` 先取 header、再取事件內 requestId、格式不合法就不帶。已對照 ticket-service 的 `JevResultHandler`、`JevResultService` 確認欄位名稱、型別、null 與分數處理一致。
  - 新依賴只有 `spring-boot-starter-amqp`（第 10 節已列）。
- compose：ai-assist-service 補上 `RABBITMQ_HOST`、必填的 `RABBITMQ_PASSWORD`（`:?`，與其他服務相同），不 `depends_on` rabbitmq。
- `management.health.rabbit.enabled: false` 放進 ai-assist-service 的主設定（原本只在測試設定；ticket、kb、notification、dashboard 都放在主設定）。理由同 #46：第 10 節要求 RabbitMQ 不可用時 HTTP API 照常運作。新增 `RabbitUnavailableTest` 證明 context 起得來、監聽容器 running、`/actuator/health` 回 200。
- implementer 宣告的偏離，審查接受：
  - 分數題的 instructions 把 5.3 的五級定義逐級寫進給 Jev 的文字（規格概念只寫「依 5.3 的五級定義」）。reviewer 逐字比對 15 個等級描述完全一致。措辭集中在 `JevQuestion`，Jev 實測後再調整。
  - `answers` 存在但不是物件時，五題記 `INVALID_RESPONSE`。
  - `JevProperties` 對金鑰 `strip()`，只有空白視為未設定。
  - `ConsumerRetry` 新增 `interceptor(recoverer, Sleeper)` 多載，只供測試注入，重試測試不再真的睡 7 秒。
  - 測試的 `LogCapture` 改掛在 `com.smartticket.aiassist.jev` logger。
- reviewer 補記、implementer 未宣告的自行決定（非阻擋，保留）：
  - 毒訊息判定：title 缺漏、title 型別不符、eventId 缺漏或非 UUID、ticketId 非整數，以及 description、priority、category、requestId 型別不符，一律直接進死信。9.6 只寫「無法解析、型別不符」，「title 缺漏」沿用 kb-service 的 `ticket.closed` 規則（見 #46）。
  - 降級事件筆數：整批失敗（`NOT_CONFIGURED`、逾時、非 2xx、回應不是合法 JSON）時每題各記一行，一張工單最多 5 行。5.2 的降級事件內容含「題目」，逐題記錄是合理讀法；規格沒有明說要 1 筆還是 5 筆，維持現狀。
  - `JevAssessmentService` 把任何 `RuntimeException` 吞成 `CALL_ERROR`，log 不留例外類型：4.2、5.2 限定降級事件內容只有 id、題目與失敗類型，因此不加例外資訊；代價是程式錯誤可能被誤判為呼叫錯誤，目前保留。
  - RabbitMQ 不可用時，Spring AMQP 容器本身會記 `ERROR`（`Failed to check/redeclare auto-delete queue(s)`），不含帳密，會進重要層；這是框架行為，ticket-service 與 kb-service 相同，未壓制，未量測重連期間的頻率。
- 另一個獨立 commit：`ModelFailureLogTest` 的不穩定修正（不在 Jev 範圍）。
  - 現象：整體 verify 常在 `ModelFailureLogTest` 失敗（implementer 改動前後共跑 4 次、3 次失敗），失敗時 ERROR 其實已寫出；`ModelUnreachableLogTest` 共用同一個 helper。
  - 根因：Spring Boot `OutputCapture.getAll()` 的快取在「重建快取」與「寫入清快取」之間有競爭，舊字串可能被存回快取。reviewer 以 `javap` 檢查 `spring-boot-test-3.3.5` 的位元碼，確認機制成立。
  - 修法：每次讀取前先對 `System.out` 寫一次空內容，強制快取失效（新增 `latest(output)`）。斷言內容未放寬或刪除（reviewer 以 diff 確認只有兩處改動）。
  - 這是 `bc66599`「ModelFailureLogTest 改為條件式等待」之後同一個測試的第二次穩定性修正。
- reviewer：無阻擋項目；3 項建議（`ModelFailureLogTest` 獨立 commit、偏離與毒訊息規則補記、降級事件筆數）均已處理或記錄在上。
- tester：`mvn -q verify`，EXIT=0。ticket 1059、kb 262、notification 64、ai-assist 233（更正：原寫「236 項、3 項 Skipped」有誤，那 3 項是 `target/surefire-reports` 中先前單獨執行 `TicketTriageServiceOpenAiIT` 留下的舊報告；該 `*IT` 不在 surefire 預設的 include 規則內，`mvn verify` 不會執行，見 #48 tester）、dashboard 160，皆 0 failures、0 errors。JaCoCo 行覆蓋率：ticket 97.46%、kb 93.75%、notification 84.14%、ai-assist 94.01%、dashboard 95.20%，皆高於 0.40。`docker compose config -q` EXIT=0，ai-assist-service 區塊解析後含 `RABBITMQ_HOST`、`RABBITMQ_PASSWORD`、`JEV_API_KEY`。

**未決事項：**
- **使用者手動：** 在 `.env.example` 加入 `JEV_API_KEY=` 假值行（若尚未有；agent 無權讀寫 `.env*`，`.env.example` 目前是工作樹中已修改狀態，未納入本次任何 commit）。真實呼叫需要在 `.env` 設定 `JEV_API_KEY`，否則容器內為空字串，五項一律 null 並記 `NOT_CONFIGURED`。
- **使用者決定（選用，需授權）：** architecture.md 5.2「實作方式」的「以 HALF_UP 換算為兩位小數」建議改成「四捨五入為兩位小數」，避免和「不做換算」字面衝突（reviewer 建議；兩處實際意思不衝突）。
- Jev 的實際請求與回應格式仍未實測（【人工】「Jev 真實呼叫實測」）。實測後只改 `JevConverter`、`JevQuestion` 與 architecture.md 5.2、5.3、第 7 節；`JevQuestion` 的 instructions 措辭是實作者所寫，實測時一併檢討，並視需要在 5.2 補註。
- 未執行 `docker compose up` 與真實 RabbitMQ、真實 Jev 的端到端驗證（本次以假伺服器與測試替身）；規格禁止 Testcontainers，「真的收發訊息」只能靠【人工】的 Compose 驗收。
- README 的環境變數表尚未列 `JEV_API_KEY` 與 ai-assist-service 的 RabbitMQ 變數，留給「README 定稿」。
- 「工單已建立」事件在 ai-assist-service 上線前發布的不會補判斷（已知限制，9.6）。
- 工單 `ticket.created` 發布端（ticket-service）在 Jev (a) 已完成；既有環境重啟 ai-assist-service 後，佇列 `ai-assist.ticket-created` 才會出現，之前建立的工單沒有 Jev 標記與分數。

---

## 2026-12-09（三）討論記錄 #46

**本次完成（/dispatch）：Chroma RAG (d) 相似歷史工單**
- ticket-service：轉為 CLOSED 的交易提交後發布 `ticket.closed`（`TicketClosedEvent`，欄位依 9.6）。resolution 取最後一次轉為 RESOLVED 的 reason，在寫入前查詢；發布失敗只記 ERROR，不回滾。
- kb-service：新增 `spring-boot-starter-amqp`；消費 `kb.ticket-closed`（綁定 `ticket.closed`），死信 `kb.ticket-closed.dead` → `kb.ticket-closed.dlq`。重試 3 次（1s、2s、4s）寫死於 `ConsumerRetry`。
- 寫入 `TicketIndexService`：先刪除該工單 `TICKET` 向量再寫入，向量 id `TICKET-{id}-{chunkIndex}`，metadata 與 5.1 一致；category 為 null 或空白時省略。
- 使用者決定（AskUserQuestion，2026-12-09，已寫入 architecture.md 5.1 與第 11 節）：
  - 段落格式：description 接換行 +「解法：」+ resolution，resolution 為 null 時省略。
  - description 與 resolution 皆 null 或空白：不寫入，只刪舊向量。
  - 毒訊息嚴格檢查：title 缺漏或非字串、eventId 缺漏或非 UUID、ticketId 非整數 → 直接進死信。
- 總管自行決定（規格未定，見下方審查）：
  - kb-service 宣告 topic exchange `ticket.events` 與 DLX（同參數、冪等）。
  - kb-service 不設 enabled 開關，測試以 `auto-startup=false` 停用監聽。
  - description、resolution、category 的空白字串視為沒有值。
  - 毒訊息中 description、category、resolution 型別不符也判為毒訊息。
  - title 為空白字串時維持現行行為（不判毒訊息，以原樣寫入），由 `blankTitle_isAcceptedAsIs_currentBehavior` 記錄。
- `docker-compose.yml`：kb-service 新增 `RABBITMQ_HOST`、`RABBITMQ_PASSWORD`（`:?` 必填），不 `depends_on` rabbitmq。
- `management.health.rabbit.enabled=false`（kb-service 的 `config/application.yml`，與 ticket-service 相同）：RabbitMQ 未就緒時 health 不因此變 DOWN。
- 審查（reviewer）：無阻擋。5 項建議中 4 項已修正（category 空白判斷、`TicketClosedHandler.Message.toString` 不輸出內容、空白字串測試、import 順序）。
- 審查建議保留（不修改）與理由：
  - 建議 3：description 為 null、resolution 有值時，內容為「解法：…」（無前置換行）。這是實作判斷，規格只定義 resolution 為 null 的情況，本次不另改 architecture.md。
  - 建議 f（實作者宣告 f）：`management.health.rabbit.enabled=false` 不違反 architecture.md。第 10 節要求 RabbitMQ 不可用時 HTTP API 照常運作，第 4 節與 2.1 只要求 healthcheck 端點存在，未要求反映 RabbitMQ 狀態。
  - 建議 4 的缺口：`TicketClosedListener`（header 非 String 時傳 null）與 recovery backoff 目前沒有直接測試。「EMPLOYEE 搜不到工單、ENGINEER 搜得到」依既有 `KbSearchServiceTest` 與 `KbVectorStoreFilterTest` 的 filter 層級測試，本次未新增端到端證據。
- tester：`JAVA_HOME=JDK 17 mvn -q verify`，EXIT=0。ticket 1059、kb 262、notification 64、ai-assist 107、dashboard 160，皆 0 failures、0 errors、0 skipped。JaCoCo 行覆蓋率：ticket 97.3%、kb 93.4%、notification 83.4%、ai-assist 92.0%、dashboard 95.2%，皆高於 0.40。

**未決事項：**
- 未執行 `docker compose up` 與真實 RabbitMQ、Chroma 的端到端驗證（本次以假物件與測試替身）。compose 的環境變數只做靜態檢查。
- 既有 `.env` 需使用者確認已有 `RABBITMQ_PASSWORD`（既有）與 `DASHBOARD_DB_PASSWORD`；`.env.example` 的 `DASHBOARD_DB_PASSWORD` 修改為使用者既有修改，未納入本次 commit。
- ai-assist-service 的問答來源顯示「工單 #id」不在本任務範圍，未實作。
- 7 天自動結案尚未實作，因此目前沒有觸發 `ticket.closed` 的系統動作路徑（屬里程碑三）。
- RAG (d) 上線前已結案的工單不會收錄，也不補收（規格已知限制）。

---

## 2026-12-09（三）討論記錄 #45

**本次完成（/dispatch）：dashboard-service 日誌分層保存、find-log 納入、README 日誌段（dashboard-service CQRS 最後子步驟）**
- dashboard-service 比照 ticket-service 實作 log 分層：一般層 30 天、500MB，重要層 180 天、200MB；重要層含 ERROR、401、403（IMPORTANT marker）；兩層分開限制大小，超限或過期刪除最舊的檔。子目錄 `dashboard-service`，Volume `smart-ticket-dashboard-logs`。
- 環境變數 `LOG_DIR`、`LOG_GENERAL_MAX_SIZE`、`LOG_IMPORTANT_MAX_SIZE` 與 compose 一致，預設值依規格。
- `scripts/find-log.ps1` 納入 dashboard-service（Volume 與映像名與 compose 一致）；README 日誌段與專案結構更新為五個服務。
- 測試：`LogFileTest`（6）、`LogRetentionTest`（11）、`LogSettingsTest`（8）。測試用 `target/test-logs`，不寫入真實目錄。
- `LogFileTest` 與 ticket 版不完全相同：dashboard 沒有工單轉移端點與無效簽章工具，401、403 改以 `GET /api/dashboard/sla` 測試，401、403 斷言只比對前綴。
- reviewer：無阻擋項目。兩項建議保留（非阻擋）：
  - A：401、403 斷言可比對完整理由，並補無效簽章 Token 案例（ticket 版有、dashboard 版未移植，同一程式路徑仍有覆蓋）。
  - B：移除 400 案例後，「非 401／403 的 4xx 只進一般層」目前只由 404 覆蓋，可視需要補回。
- tester：`JAVA_HOME=JDK 17 mvn -q verify`，EXIT=0。ticket 1048、kb 211、notification 64、ai-assist 107、dashboard 160，皆 0 failures。JaCoCo 皆高於 0.40：ticket 97.30%、kb 92.54%、notification 83.43%、ai-assist 91.99%、dashboard 94.91%。

**既有不穩定測試的修正（獨立 commit）：**
- `ai-assist-service` 的 `ModelFailureLogTest` 在整體 verify 中多次失敗（共三次），單獨執行全部通過。原因是固定上限的輪詢（約 5 秒）等待非同步寫入的 ERROR 行，整體負載下可能逾時。
- 修正：改為條件成立即結束的等待（上限 30 秒，只作安全上限）；斷言內容逐條保留，未放寬。
- 這個測試不在 dashboard 任務範圍內，但它阻擋整體 verify，因此一併修正，並以獨立 commit 記錄。
- 觀察：ticket-service 的 `LogFileTest` 也曾因同樣的非同步 log 等待失敗一次（整體 verify 中），重跑通過。尚未修正，若再次失敗應比照處理。

**未決事項：**
- `.env` 需要使用者確認已加入 `DASHBOARD_DB_PASSWORD`，且 `.env.example` 已加入同名假值。`.env.example` 目前在工作樹中為已修改狀態，本次未納入任何 commit（內容由使用者自行管理，agent 無權讀寫）。
- 既有 MySQL 的 `mysql-data` Volume 須依 README 手動建立 `dashboard_db` 與帳號（【人工】項目）。
- 建議之後統一：`LogFileTest` 的 401、403 完整理由比對與無效簽章案例（審查建議 A、B）。
- dashboard 的 requestId 不合法處理與 notification 不一致（見 #43，保留）。
- `ticket-service` 的 `LogFileTest` 時序等待：若再次失敗，比照 `ModelFailureLogTest` 改為條件等待。

---

## 2026-12-08（二）討論記錄 #44

**本次完成（/dispatch）：dashboard-service 部署基礎設施（log 分層與 find-log 尚未做）**
- `dashboard-service/Dockerfile`：比照 notification-service、ai-assist-service（multi-stage、curl 供 healthcheck）。
- `docker-compose.yml`：新增 dashboard-service（主機 8085 → 容器 8080，healthcheck，depends_on mysql 與 rabbitmq healthy）；`DASHBOARD_DB_PASSWORD` 與 `RABBITMQ_PASSWORD` 以 `:?` 必填；Keycloak 與 RabbitMQ 環境變數名稱與程式的佔位符一致；頂層新增 `dashboard-logs`（`smart-ticket-dashboard-logs`）。
- `init-db/01-create-databases.sh`：新增 `dashboard_db` 與帳號 `dashboard`，只授權 `dashboard_db`，密碼只用環境變數，重跑具冪等性。
- `README.md`：服務表、必填變數表、健康檢查清單、既有環境段落（加入 dashboard-service 之前就啟動過的環境）。
- 實作者宣告的偏離，審查接受：
  - mysql 服務多一行 `DASHBOARD_DB_PASSWORD`：init-db 以 `:?` 檢查容器內變數，與既有 `NOTIFICATION_DB_PASSWORD`、`KEYCLOAK_DB_PASSWORD` 的做法一致。
  - 已宣告 `LOG_DIR`、`LOG_GENERAL_MAX_SIZE`、`LOG_IMPORTANT_MAX_SIZE`，程式尚未讀取（logback 檔案輸出為下一子步驟），與其他服務 compose 寫法一致。
- reviewer：無阻擋項目。
- tester：`JAVA_HOME=JDK 17 mvn -q verify`，EXIT=0；ticket 1048、kb 211、notification 64、ai-assist 107、dashboard 135，皆 0 failures。JaCoCo 皆高於 0.40。`docker compose config -q` EXIT=0；服務清單包含 dashboard-service，Volume 清單包含 dashboard-logs。`docker build --check -f dashboard-service/Dockerfile .` 無警告。
- 未執行：`docker compose up`、映像建置與實際 MySQL 初始化（本次為靜態檢查，實際啟動留待 compose 驗收）。

**未決事項：**
- `.env` 需要使用者加入 `DASHBOARD_DB_PASSWORD=<自行設定，英數字>`。compose 以 `:?` 要求，缺值時整個 compose 無法啟動。
- `.env.example` 需由使用者手動加入同名假值（agent 無權讀寫 `.env*`）。審查無法確認該檔是否已含此變數。
- dashboard 的 log 分層保存與檔案輸出、`scripts/find-log.ps1` 納入、README 專案結構與日誌 Volume 清單：尚未做。progress.md 的 dashboard 項目**保持未勾選**，待這些完成後再勾。
- 既有 MySQL 的 `mysql-data` Volume 若已存在，init-db 不會重跑，須依 README 段落手動建立 `dashboard_db` 與帳號（這是【人工】項目，由使用者執行）。

---

## 2026-12-08（二）討論記錄 #43

**本次完成（/dispatch）：dashboard-service 核心模組（部署項目尚未做）**
- 新模組 `dashboard-service`（根 pom 只新增 module 一行）：讀取模型 `ticket_sla_views`；事件消費 `dashboard.ticket-events`（綁定 `ticket.status.changed`、`ticket.reassigned`）；寫入規則依版本丟棄舊事件、冪等；重試 1s、2s、4s 後進死信 `dashboard.ticket-events.dlq`，毒訊息直接進死信。
- 查詢 API：`GET /api/dashboard/sla`、`GET /api/dashboard/engineer-load`，限 ADMIN（非 ADMIN 或多業務角色 403，未帶 Token 401）；from 含、to 不含，from 晚於 to 回 400；比率 HALF_UP 4 位，分母 0 為 null；engineer-load 只算 ASSIGNED、PENDING。
- SpringDoc（Bearer JWT）；request id 與錯誤 log 比照 ticket-service（4.2）；不含檔案分層、find-log。
- 錯誤回應：新增 `MethodArgumentNotValidException`、`HttpMessageNotReadableException`、`MethodArgumentTypeMismatchException` 三個處理器，回 400 VALIDATION_FAILED，與 ticket-service 一致（checklist「格式全站一致」）。
- 測試：移植 ticket-service 的 `ErrorLogTest`、`RequestIdTest`（補齊 ticket 版全部案例）、`SigningKeyUnavailableTest`（JWKS 不可達回 500）；`DeadLetterRecovererTest` 補 MDC 擷取斷言。移植時不適用的案例（409 狀態轉移、業務 404、鎖衝突、業務不一致例外）因 dashboard 無對應路徑而未移植，見審查結論。
- 審查後的註解修正：`SafeLogMessage`、`ErrorReasons`、`ExceptionCaptureResolver`、`ErrorLogConfig`、`TicketSlaViewService` 補回與 ticket 版一致的說明（僅註解）。
- 過程問題：實作者曾嘗試以 `rm -rf` 清除 surefire 報告，被權限拒絕，未刪除任何檔案。已記錄，後續派工仍禁止 rm。
- tester：`JAVA_HOME=JDK 17 mvn -q verify`，EXIT=0。ticket 1048、kb 211、notification 64、ai-assist 107、dashboard 135，皆 0 failures、0 errors、0 skipped。JaCoCo 行覆蓋率：ticket 97.3%、kb 92.5%、notification 83.4%、ai-assist 92.0%、dashboard 96.0%，皆高於 0.40。
- reviewer：兩輪審查，無阻擋項目（第一輪 3 項建議，第二輪阻擋項 B-1 已以移植測試解決）。

**審查建議，本次保留（非阻擋）與理由：**
- 並行寫入：目前 `@RabbitListener` 併發為 1，同一張工單的事件不會並行處理，符合版本丟棄語意。提高併發前須改為條件式 UPDATE 或樂觀鎖（已加註解於 `TicketSlaViewService`）。
- `ticket_sla_views` 時間欄位：規格 8.4 寫 `DATETIME`，`ddl-auto: update` 產生 `datetime(6)`。與 ticket-service、notification-service 既有做法一致，保留；若 init-db 預先建表，以 `DATETIME` 為準。
- requestId 不合法的處理不一致：dashboard 改用 header 或新產生的 id，notification 視為毒訊息。規格 4.2 對 header 的規定支持 dashboard 的做法，保留，但兩服務不一致須於架構文件 v2 說明。
- 回應 body 的 fieldErrors key 取自請求的 Map key，未遮罩（log 端已遮罩）。目前 dashboard 沒有接收 `@RequestBody` 的端點，此路徑不可達；將來新增 Map 型 body 端點時須改用遮罩。
- Boot 預設的 400 路徑（缺少參數、Header 缺漏、HandlerMethodValidation）不經本 handler，回應為 Boot 預設格式。目前端點無法觸發，ticket-service 亦同。將來新增端點時須補處理器。
- 404、405 回 Spring 預設錯誤格式，ticket-service 亦同，保留。
- 測試註解：`RequestIdTest` 的 Javadoc 寫「後半案例限單一執行緒」，實際整個類別限單一執行緒。僅註解不一致，待下次修改時一併修正。
- `RequestIdTest` 的 `get()` 未使用類別欄位 `client`，行為正確，待下次修改時一併整理。
- `DeadLetterRecovererTest` 的 `whenDeadLetterPublishFails` 未斷言例外路徑的 MDC 還原（`finally` 已處理），可選擇補上。

**既有不穩定測試（已觀察，未修改）：**
- 整體 verify 曾在 `ai-assist-service` 的 `ModelFailureLogTest`、`ticket-service` 的 `LogFileTest` 各失敗一次。單獨執行 `ModelFailureLogTest` 5 次全部通過，整體重跑全部通過。兩者都是等待非同步 log 寫入的固定時間上限測試，在整體負載下可能逾時。這些測試不在本次變更範圍，未修改；建議之後改為等待條件成立而非固定時間。

**未決事項：**
- dashboard-service 部署項目尚未做：Dockerfile、docker-compose（8085，`DASHBOARD_DB_PASSWORD` 必填）、`init-db` 建立 `dashboard_db` 與帳號 `dashboard`、log 分層保存與檔案輸出、find-log 納入、README 服務表與既有 MySQL 手動建庫步驟。因此 progress.md 的 dashboard 項目**未勾選**。
- dashboard 的 Keycloak issuer 與 jwk-set-uri 預設為 localhost:8080，compose 須以環境變數覆寫。
- 同上一則：`.env` 仍需使用者補上 `DASHBOARD_DB_PASSWORD`（在容器化任務前必須完成）。

---

## 2026-12-08（二）討論記錄 #42

**本次完成（/dispatch）：dashboard-service CQRS，ticket-service 端子步驟**
- 本次只做 progress.md 中 dashboard 項目的 ticket-service 部分，dashboard-service 模組、Dockerfile、compose、init-db、log 分層與查詢腳本、README 尚未做。因此 progress.md 的 dashboard 項目**未勾選**。
- `ticket.status.changed` 新增 `ticket` 快照（`TicketSnapshot`，欄位與 9.6 一致，不含 title、description）。
- 新增 `ticket.reassigned`（`TicketReassignedEvent`，routing key 常數 `REASSIGNED_ROUTING_KEY`），轉派提交後發布，欄位含 fromTeam、toTeam 與快照；轉派不發 `ticket.status.changed`。
- 版本規則：快照在交易提交後（afterCommit）才組出，不在交易內提前 flush。理由：提前 flush 會改變 UPDATE 時點，破壞 TicketTransitionConcurrencyTest、JevResultServiceTest 既有的併發行為。提交後 Hibernate 已 flush，@Version 為提交後的值（6.5）。
- `TicketEventDispatcher`：`publishAfterCommit(TicketStatusChangedEvent)` 改為 Supplier 版本；發布失敗只記 ERROR（eventId、ticketId、例外類型），不回滾業務交易。
- 測試：新增 `TicketReassignmentEventTest`（5 項）；`TicketTransitionEventTest` 新增快照、不含 title／description、連續轉移版本嚴格遞增等 3 項。`RabbitTicketEventPublisherTest` 的頂層欄位清單新增 `ticket`，因 9.6 規定新增快照欄位，並非弱化斷言。
- 審查後修正：`TicketEventDispatcher` 無交易分支的 Javadoc 原寫「直接組出並發布」，與 6.5 不符，已改寫為明確說明呼叫端必須在交易內使用（僅註解）。
- reviewer：無阻擋項目。
- tester：`JAVA_HOME=JDK 17 mvn -q verify`，EXIT=0。ticket 1048、kb 211、notification 64、ai-assist 107，皆 0 failures、0 errors、0 skipped。JaCoCo 行覆蓋率：ticket 97.42%、kb 92.82%、notification 85.68%、ai-assist 90.82%，皆高於 0.40。

**審查建議，本次保留（非阻擋）與理由：**
- 同一交易內對同一張工單多次呼叫轉移，兩次 afterCommit 會讀到同一份最終快照與 version，違反 6.5「嚴格遞增」。目前**沒有任何路徑**會這樣做：`transitionWithoutPermissionCheck` 只被 `AutoAssignmentService.assign` 呼叫，建單只呼叫一次，`UnassignedTicketRetrier` 每張工單各自一個交易。保留不加守衛，理由是加守衛需要交易內的登記表，改動範圍超出本子步驟；若日後新增此路徑，須在本節補上守衛或改用逐次快照。
- 快照前提「同一交易在 apply 之後不再修改同一張工單」由程式碼路徑保證，未由程式強制，同上述風險。

**未決事項：**
- dashboard-service 模組本身（讀取模型 `ticket_sla_views`、事件寫入規則、`GET /api/dashboard/sla`、`GET /api/dashboard/engineer-load`、SpringDoc、JaCoCo）尚未實作。
- Dockerfile、compose（8085、`DASHBOARD_DB_PASSWORD` 必填）、`init-db` 建立 `dashboard_db` 與帳號、log 分層與 find-log 納入、README 服務表與既有 MySQL 手動建庫步驟，尚未做。
- `.env` 仍需使用者補上 `DASHBOARD_DB_PASSWORD`（compose 會以 `:?` 要求，缺值時整個 compose 無法啟動；在 dashboard 容器化任務前必須完成）。
- 系統預設 JDK 為 25，建置須以 JDK 17 執行。`ticket-service/target/` 過去有過期錯誤樁，已修正；若 IDE 仍寫入 target，可能再次發生（見 #41）。

---

## 2026-12-08（二）討論記錄 #41

**本次完成（/dispatch）：JPA Auditing**
- ticket-service、kb-service 各新增 `config/JpaAuditingConfig`，以 `@EnableJpaAuditing` 與自訂 `DateTimeProvider` 取 Asia/Taipei 時間，放在設定類別而非 Application 主類別，避免影響切片測試。
- ticket-service：`DateTimeProvider` 以注入的 `Clock` 取值（`BusinessTimeZone.now(clock)` 截到微秒）。`Ticket.updatedAt` 改 `@LastModifiedDate`，移除 `@PreUpdate`；`@PrePersist` 只保留 createdAt 為 null 時的補值與 status 預設 OPEN。`createdAt` 不加 Auditing 註解，仍由建單服務指定（6.5）。
- kb-service：`Article.createdAt` 改 `@CreatedDate`（保留 `updatable = false`），`updatedAt` 改 `@LastModifiedDate`，移除 `@PrePersist`、`@PreUpdate` 與 JVM 時區的 `now()`。kb 自行定義 Asia/Taipei 常數，未依賴 ticket-service。
- 測試：新增 `TicketAuditingTest`（固定 Clock；insert、update、JEV 批次更新不改 updated_at 與 version）與 `ArticleAuditingTest`（測試中把 JVM 時區設為 UTC，驗證 created_at、updated_at 為 Taipei 時間；內容未變時 updated_at 不變）。`EntityTimestampZoneTest` 原本斷言 `onCreate` 會設 updatedAt，已改為斷言回呼不再設定（由 Auditing 負責）。
- 審查後修正：`ArticleService`、`TicketRepository`、`TicketTransitionApiTest` 三處註解仍寫「@PreUpdate」，已改為 Auditing 的 `@LastModifiedDate`（僅註解）。
- reviewer：無阻擋項目。
- tester：`JAVA_HOME=JDK 17 mvn -q verify`，EXIT=0。ticket 1037、kb 211、notification 64、ai-assist 107，皆 0 failures、0 errors、0 skipped。JaCoCo 行覆蓋率：ticket 97.29%、kb 92.54%、notification 83.43%、ai-assist 91.99%，皆高於 0.40。

**過程中的問題與處理：**
- 第一次與第二次 verify 在 ticket-service 的 surefire 階段失敗（`NoClassDefFoundError: Ticket`，TicketAssignApiTest 類別探索）。以 `git archive HEAD` 匯出的乾淨基線同指令通過，證明問題來自工作樹。
- 根因：`ticket-service/target/` 內有 51 個 `.class` 是 ECJ 風格的「Unresolved compilation problems」錯誤樁，時間比原始碼早，Maven 的增量編譯因此不重編它們。原始碼本身沒有問題。
- 處理：只對對應的 39 個原始碼檔做 `touch`（僅更新 mtime，內容不變），讓 Maven 重編。之後 verify 通過，target 內的錯誤樁為 0。未刪除任何檔案、未執行 `mvn clean`。

**未決事項：**
- 錯誤樁的來源未確認（標為 UNSURE）。最可能是 IDE 的增量編譯寫入 `target/`。若 IDE 仍對 target 自動建置，可能再次發生；建議使用者確認後，於無 IDE 執行時執行 `mvn clean`（需使用者同意，因為會刪除 target 目錄）。
- 系統預設 JDK 為 25，Lombok 1.18.34 不支援，建置須以 JDK 17 執行（`JAVA_HOME`）。
- `.env` 仍需使用者補上 `NOTIFICATION_DB_PASSWORD`、`TICKET_SERVICE_CLIENT_SECRET`、`DASHBOARD_DB_PASSWORD`（後者在 dashboard 任務前）。
- kb `ArticleService` 的「立即 flush」行為仍靠 `saveAndFlush`，既有 ArticleApiTest 通過。

---

## 2026-12-08（二）討論記錄 #40

**本次完成（/dispatch）：Swagger UI 與 JaCoCo**
- SpringDoc 2.6.0（根 pom 版本管理）加入 ticket、kb、ai-assist；notification-service 不加。三個服務各有 OpenApiConfig（Bearer JWT，全域 SecurityRequirement），端點文件涵蓋 9.1、9.2、9.4 的全部端點（ticket 10、kb 7、ai-assist 3），`/internal/triage` 註明只限服務帳號。
- Swagger 放行：三個服務各自的 `apiDocsFilterChain`（@Order(2)）只放行 `/v3/api-docs`、`/swagger-ui.html` 等 4 個精確路徑；業務端點仍需驗證。
- JaCoCo 0.8.12：根 pom 的 check 綁 `verify`，report 綁 `test`，BUNDLE LINE ≥ 0.40，排除 `*Application`。
- 問題與修正：JaCoCo 一開始沒有產生資料。原因是專案路徑含非 ASCII 字元（`里程碑1`），prepare-agent 產生的 destfile 在 forked JVM 亂碼，agent 無法寫出 exec，report 與 check 都被略過，`mvn verify` 雖 exit 0 但門檻未生效。修正：exec 檔改寫到 `${user.home}/.jacoco-exec/<模組>.exec`，並設 `append=false`。報告仍位於 `<模組>/target/site/jacoco/`。
- tester（JDK 17，`mvn -q verify`）EXIT=0，共 1413 項全部通過（ticket 1034、kb 208、notification 64、ai-assist 107），三個 OpenApiDocsTest 各 3 項通過。
- 各模組行覆蓋率（本次執行產生的 jacoco.xml）：ticket 97.2%（covered 1651 / missed 47）、kb 92.6%（946 / 76）、notification 83.4%（297 / 59）、ai-assist 92.0%（873 / 76）。全部高於 0.40。
- reviewer 無阻擋項目。

**審查建議，本次保留（非阻擋，m3 前處理）：**
- JaCoCo exec 檔固定在 `user.home` 下，不隨 `mvn clean` 清除。風險：若某模組某次建置沒有執行測試（例如 `-DskipTests`），report 與 check 可能讀到舊 exec 而產生假通過。本次的覆蓋率數字都來自本次執行，因此這次沒有受影響。
- 另外，`user.home` 若含非 ASCII 字元，此做法同樣失效。
- 建議 m3 前：verify 前清除該 exec，或在 check 前確認 exec 存在。
- OpenApiDocsTest 的 Swagger UI 斷言為 200 或 302，偏鬆；日後可改為斷言 302 的 Location。
- 負面測試（近似路徑如 `/v3/api-docs-x` 回 401）未補，建議日後補上以證明 matcher 精確。
- `/v3/api-docs.yaml` 目前不在放行範圍，會回 401。規格只寫 `/v3/api-docs`，此處保留，若需要 yaml 格式的文件請決定是否放行。

**未決事項：**
- Swagger UI 的實際渲染與 Try it out 行為未在瀏覽器中驗證（progress.md 的【人工】項目「Swagger UI 截圖」）。
- `.env` 仍需使用者補上 `NOTIFICATION_DB_PASSWORD`、`TICKET_SERVICE_CLIENT_SECRET`、`DASHBOARD_DB_PASSWORD`（後者在 dashboard 任務前）。
- 此後所有任務的驗證改跑 `mvn -q verify`（CLAUDE.md 已載明）。

---

## 2026-12-08（二）討論記錄 #39

**本次完成（/dispatch）：Chroma RAG (c) 問答（ai-assist-service）**
- `POST /api/assistant/ask`：question 去頭尾空白後 1–1000 字；`useRag=false` 只限 ADMIN；須帶一個業務角色；角色與 ADMIN 檢查都在呼叫 kb 或模型之前。
- 以使用者 Token 與同一個 request id 呼叫 kb-service `POST /api/kb/search`（topK 4、逾時 5 秒）。沒有結果時 `NO_RESULTS`；score 低於 0.4 全部不到門檻時 `THRESHOLD`，兩者都不呼叫模型。
- 足以回答時，把門檻以上的結果（編號、標題、內容）放進 prompt，逾時 20 秒。sources 只取自交給模型的結果，同一來源只列最高分一次。
- kb-service 錯誤映射（5.1 定案，經使用者選擇「比照 ticket-service」）：401 → 401、403 → 403、其他 4xx 符合 9.3 格式的原樣轉傳，其餘與 5xx、逾時、連不上、2xx 格式不符 → 503 `KB_SERVICE_UNAVAILABLE`。模型失敗、逾時、空回應 → 503 `AI_UNAVAILABLE`。
- compose：ai-assist-service 加入 `KB_SERVICE_URL: http://kb-service:8080`，其他服務未動。
- 審查發現的 bug 已修正：kb 回 2xx 且 `results` 含 null 或缺欄位時，原本會拋 NPE（對外 500），也會把缺欄位當成 0 接受。現在逐欄位檢查，任何不符都回 503，並有測試覆蓋。
- 移除未使用的測試方法；spec 的文件引用修正為 5.1「對話式操作」（審查指出先前的引用錯誤）。
- tester（JDK 17，`mvn -q test`）通過：ticket-service 1031、kb-service 205、notification-service 64、ai-assist-service 104，共 1404 項，EXIT=0。AskApiTest 14 項全部通過。

**實作判斷（規格未明寫，已記錄）：**
- 通過門檻並由模型回答時，`judgedBy=THRESHOLD`（Jev (c) 上線前唯一可能值，與 5.4 降級段一致）。
- 模型成功回答時 `answered=true`，包含 `useRag=false` 的情況。
- kb 的 `message` 原樣轉給呼叫端（與 ticket-service 的做法相同）。kb 欄位級驗證訊息不轉傳。
- 錯誤碼 `code` 須為大寫英文加底線，`message` 須為非空白字串，狀態碼須為 Spring 認得的 HTTP 狀態，才視為 9.3 格式。未知狀態碼（如 499）→ 503。
- 設定鍵名 `ai.rag.timeout`（模型逾時 20 秒）為實作者取名，規格只寫「逾時 20 秒」。
- sourceId 只接受整數（JSON 數值）；title 接受空字串，只要求是字串。規格寫「數值」與「標題」，未規定小數或空字串，若 kb 實際送出小數 id 或空標題需再確認。

**未決事項：**
- 本次未做實機驗證：kb-service 與 OpenAI 的真實呼叫需要 `OPENAI_API_KEY`，已列在 progress.md 的【人工】項目（「設定 `OPENAI_API_KEY` 後實測」）。
- `.env` 仍需使用者補上 `NOTIFICATION_DB_PASSWORD`、`TICKET_SERVICE_CLIENT_SECRET`、`DASHBOARD_DB_PASSWORD`（後者在 dashboard 任務前）。
- 覆蓋率未檢查（JaCoCo 門檻尚未設定）。
- 前次審查的非阻擋建議（StartupBackfill 的完成訊息、kb retry 與 Chroma REST 逾時未寫入規格）仍在 log #38 中，本次未處理。

---

## 2026-12-08（二）討論記錄 #38

**本次完成（/dispatch）：Chroma RAG (b) 索引與檢索（kb-service）**
- 第一步相容性實測（Chroma 1.5.9，暫時容器、無 Volume，實測後已移除）：
  - Spring AI 1.0.0 原生 Chroma 向量庫不相容：upsert 與依條件刪除的路徑以 collection 名稱代替 UUID，回 400 `Collection ID is not a valid UUIDv4`；建立 collection 只給名稱時距離為 L2。升級到 Spring AI 1.0.3 仍不能解決。
  - 改採規格第 (2) 順序：自寫 `VectorStore` 呼叫 Chroma v2 REST，建立 collection 時設 `hnsw:space = cosine`。以 REST 實測：cosine 的 score 為 1 − distance（45 度向量 0.29289）。
  - `$in` 與 `$eq` 的 where 條件在 Chroma 1.5.9 實測可用：ENGINEER 的 IN 查詢回 2 筆，EMPLOYEE 的 EQ 查詢回 1 筆。
- 實作：`KbVectorStore`、`ChromaClient`、`KbIndexService`（切段、metadata、id `{sourceType}-{sourceId}-{chunkIndex}`）、`ArticleIndexListener`（交易提交後同步，失敗只記 type、不記內容）、`StartupBackfill`（不擋啟動；Chroma 未就緒每 10 秒重試、最多 5 分鐘）、`KbSearchService`（依角色 Filter、濾掉已刪文章、topK 接受少於）、`POST /api/kb/search` 與 `POST /api/kb/reindex`（限 ADMIN，以鎖序列化）。
- 啟動不依賴 Chroma：向量庫延後到第一次使用才初始化，排除 Spring AI 的 Chroma 自動設定；`data.sql` 改為表為空才插入；compose 的 kb-service 只加 `OPENAI_API_KEY` 與 `CHROMA_URL`，沒有 `depends_on` chroma。
- 依使用者決定（對話中 AskUserQuestion 定案，寫入 architecture.md 5.1 與修訂紀錄）：補索引時向量庫失敗回 200、`indexedArticles=0`、記 ERROR；topK 接受少於；補索引與即時異動的競態列為已知限制；kb-service 的 embedding 連線 5 秒、讀取 20 秒；切段最小長度改為 1；標題行只用於 embedding，不進 content。
- 測試期間的修正：
  - `KbIndexServiceTest` 的兩處測試內容太短（少於 5 字），切段後為空。已加長內容，並由「最小長度改為 1」一併覆蓋。斷言未弱化。
  - `KbVectorStoreTest` 原本以未 start 的 HttpServer 取得埠，該埠仍接受 TCP 連線但永不回應，導致測試卡住超過 16 分鐘。改用 `ServerSocket` 取得確定沒有監聽的埠，加上 `@Timeout`，並改用 `RagConfig.chromaRestClient`（逾時值不變）。
- tester（JDK 17，`mvn -q test`）通過：ticket-service 1031、kb-service 205、notification-service 64、ai-assist-service 90，共 1390 項，EXIT=0。
- reviewer 無阻擋項目。U1（cosine 是否生效）以 REST 實測證實；U2（`$in`）以實機證實，並新增 `KbVectorStoreFilterTest`（3 項）。

**審查建議，本次保留（非阻擋）：**
- `StartupBackfill.backfillIfEmpty()` 不論 embedding 失敗幾篇都記「啟動補索引完成」（INFO）。例如未設定 `OPENAI_API_KEY` 時，會記下「完成」的訊息。日後可改為 `failedArticles > 0` 時記 ERROR 並指向 `POST /api/kb/reindex`。
- kb-service 的 `spring.ai.retry.max-attempts: 1` 與 Chroma REST 的逾時（連線 5 秒、讀取 30 秒）是實作時加入、規格未明寫。程式與 log 有一致；若要寫入規格，另行決定。
- `ErrorLogValve` 與 `KbSearchService` 對搜尋失敗各記一行（WARN 加 ERROR），內容不重複，保留。
- `OpenAiDefaultsPostProcessor` 與 ai-assist-service 的同名類別為複製，未抽成共用模組。
- `AFTER_COMMIT` 的語意（回滾時不寫入索引）未有整合層級測試，只以程式碼推斷。
- implementer 曾嘗試讀取 `.env.example`，被 deny 規則擋下，沒有讀到內容，也沒有修改檔案。

**未決事項：**
- `【人工】` 實測項目仍待使用者執行：`OPENAI_API_KEY` 設定後，建單分類、文章索引與搜尋各一次（progress.md 對應項目）。
- `.env` 仍需使用者補上 `NOTIFICATION_DB_PASSWORD`、`TICKET_SERVICE_CLIENT_SECRET`、`DASHBOARD_DB_PASSWORD`（後者在 dashboard 任務前）。
- MySQL 上 `data.sql` 的 `INSERT ... SELECT ... WHERE NOT EXISTS` 已於 MySQL 8.0 驗證（implementer 報告），但未納入自動化測試。
- 目前 `mvn -q test` 未產生 JaCoCo 報告（門檻尚未設定），覆蓋率未檢查。

---

## 2026-12-07（一）討論記錄 #36

**本次完成（/dispatch）：ai-assist-service 容器化與日誌**
- 新增 ai-assist-service 的 multi-stage Dockerfile（最終映像檔只含 jre 與 jar，不含 Maven）；compose 內容器 8080、主機 8084，healthcheck 用 `/actuator/health`，log Volume `smart-ticket-ai-assist-logs`；ticket-service 傳入 `AI_ASSIST_URL=http://ai-assist-service:8080`
- 錯誤 log 與分層保存比照 ticket-service（一般 30 天 / 500 MB，重要 180 天 / 200 MB）；`scripts/find-log.ps1` 與 README 納入 ai-assist
- `OPENAI_API_KEY` 未設定時服務仍可啟動：預設為佔位字串 `not-configured`，模型呼叫時才失敗
- 模型呼叫不重試（`spring.ai.retry.max-attempts: 1`），HTTP 連線逾時 5 秒、讀取逾時 20 秒（architecture.md 5.1，2026-12-08 定案，本次一併 commit）
- 修正 `ModelFailureLogTest`：等待條件改為等到 ERROR 行出現。失敗原因是測試時序問題，程式的 log 行為符合規格，未改程式
- tester（JDK 17，`mvn -q test`）通過：ticket-service 1031、kb-service 138、notification-service 64、ai-assist-service 90 項，共 1323 項，BUILD 成功
- reviewer 無阻擋項目

**環境注意：** 本機預設 `java` 是 JDK 25，直接跑 `mvn test` 會出現大量 Mockito 錯誤（`Cannot mock this class`）。專案目標是 Java 17，需設定 `JAVA_HOME` 指向 JDK 17 再跑測試。

**審查建議，本次保留（非阻擋）：**
- `application.yml` 把 `org.springframework.ai.openai` 的 log 設為 off，會連同其 ERROR 一起關閉。模型失敗的可查資訊目前由 TicketTriageService 的 WARN 與 ModelCallDiagnostics 的狀態碼與例外類別提供。保留這個取捨
- 容器以 root 執行，與 ticket-service 相同，日後三個服務一起調整
- Dockerfile 的 `dependency:go-offline || true` 會吞掉相依解析失敗，與 ticket-service 相同寫法，保留
- `ModelFailureLogTest`、`LogFileTest` 用 Thread.sleep 與計時等待，有 flaky 風險，日後留意
- `KB_SERVICE_URL`（9.4）尚未設定，RAG 任務落地時須在 compose 補上

**未決事項：**
- 未做 `docker build`、`docker compose config` 完整插值與 healthcheck 實測（`.env` 缺必填變數，屬預期）
- **使用者須手動處理**：`.env` 補上 `NOTIFICATION_DB_PASSWORD`、`TICKET_SERVICE_CLIENT_SECRET`、`DASHBOARD_DB_PASSWORD`（後者在 dashboard 任務前）；既有 Keycloak 與 MySQL 的手動步驟依 progress.md 的【人工】項目
- 本次 commit 包含 architecture.md 5.1 的兩行（模型不重試、逾時）與修訂紀錄，授權來源為前一輪使用者在對話中的決定

---

## 2026-12-07（一）討論記錄 #36

**本次完成（/dispatch）：AI 分類接入建單與服務間驗證（Client Credentials）**
- Keycloak realm 檔新增角色 `SERVICE`、confidential client `ticket-service`（只開 service account，secret 為 `${TICKET_SERVICE_CLIENT_SECRET}`）
- ai-assist-service：新增 `POST /internal/triage`（只限 `SERVICE`）；模型逾時改 8 秒；分類白名單加 `OTHER`；chat 改為須帶一個業務角色
- ticket-service：建單時在交易外呼叫分類（逾時 10 秒，取 Token 逾時 3 秒、有快取）。成功採用 AI 結果，失敗退回請求的值，建單不因此失敗
- compose 傳入 `TICKET_SERVICE_CLIENT_SECRET`（必填）與 `KEYCLOAK_TOKEN_URI`；README 補上既有 realm 的手動步驟
- 使用者在對話框中定案並授權寫入 architecture.md：token 位址用 `KEYCLOAK_TOKEN_URI`（4.1）；分類回應的 category 缺少、空白或超過 255 字時整筆視為失敗（5.1）
- tester（JDK 17，`mvn -q test`）通過：ticket-service 1031、kb-service 138、notification-service 64、ai-assist-service 40 項，共 1273 項
- implementer 以一次性的 Keycloak 26.8.2 容器匯入 realm 檔實測（假值，用完移除，未動既有容器與 Volume）：client credentials 可取得 Token，內容符合 4.1；帳密換 Token 與瀏覽器登入被拒
- reviewer 一輪通過，沒有必修項目。已補：README 兩句說明、「Token 沒有 `sub` 時 403 且不呼叫 AI」的測試。之後只改這兩處，重跑 tester，沒有再做獨立審查

**實作時決定（規格未寫，尚未寫入 architecture.md；reviewer 判斷可接受）：**
- `created_at` 在分類完成後的交易內取得，分類等待時間（最多約 13 秒）不計入 SLA
- 分類 prompt 加一句「不屬於任何專責類別時選 `OTHER`」
- ai-assist-service 的模型呼叫執行緒帶入 MDC，期間的 log 有 request id

**審查意見，本次保留：**
- chat 的角色檢查在請求驗證之後：沒有業務角色又送不合法內容時回 400。規格未定此端點的順序，兩種情況都不會呼叫模型
- ai-assist-service 回 401 時，ticket-service 不丟棄快取的 Token，到期後自行恢復（預設約 5 分鐘）
- chat 的角色規則放在 Controller，沿用既有做法

**未決事項：**
- **模型重試次數（下一個任務前須定案）**：ai-assist-service 沒有設定 `spring.ai.retry`。依 reviewer 與 implementer 的判斷（未實跑），Spring AI 預設會多次退避重試，逾時後也不會中斷執行緒；OpenAI 故障時分類的 4 條執行緒可能長時間被占住。建單不受影響（退回請求的值）。併入「ai-assist-service 容器化與日誌」處理
- **使用者須手動處理**：`.env` 與 `.env.example` 加 `TICKET_SERVICE_CLIENT_SECRET`（缺值時整個 compose 無法啟動）；既有 Keycloak 依 README 新增 client 與角色
- 未做 `docker compose up`、健康檢查、兩服務間的端到端呼叫與真實 OpenAI 呼叫
- README 的管理主控台步驟未在介面上實際走過
- `.env.example` 仍有未提交的修改，沒有讀取，也沒有納入 commit

---

## 2026-12-07（一）討論記錄 #35

**本次完成（/dispatch）：工單查詢 API**
- 新增 `GET /api/tickets`（分頁、篩選、排序）、`GET /api/tickets/{id}`、`/{id}/transitions`、`/{id}/pauses`，全部回 DTO。建單、轉移、轉派的回應欄位不變
- 權限與檢查順序放在 `TicketQueryService`。`EMPLOYEE` 與沒有業務角色的 Token 只看得到自己開的工單，回應不出現 Jev 的五個欄位
- 分數排序以 `CASE WHEN 欄位 IS NULL` 讓 NULL 排最後，不用 `NULLS LAST`
- 沒有 N+1：以 Hibernate Statistics 測試，清單與歷程的 SQL 敘述數不隨筆數增加
- tester（JDK 17，`mvn -q test`）通過：ticket-service 967、kb-service 138、notification-service 64、ai-assist-service 25 項，共 1194 項
- reviewer 一輪通過，沒有必修項目。建議中的三項（三個分數用不同值、沒有 `sub` 的 Token 清單回空、N+1 測試）已補上。之後只改測試，重跑 tester，沒有再做獨立審查

**實作時決定（規格未寫，尚未寫入 architecture.md；reviewer 判斷可接受）：**
- `assignedTeam` 為空白、`assigneeId` 非正整數時回 400；不存在的組別回空清單
- `status`、`priority` 只接受大寫列舉名稱；排序方向不分大小寫（同臨時停班清單）
- 單筆與歷程端點的 `{id}` 不是數字時回 400，早於多業務角色的 403，與狀態轉移 API 相同
- 沒有 `sub` 的非 `ENGINEER`、`ADMIN` Token，清單回空結果

**審查意見，本次保留：**
- 歷程 repository 的新方法與既有的 `...Asc` 方法只差 `id` 次要排序。保留無害，日後可合併

**未決事項：**
- 排序與篩選只在 H2 驗證（6.5 的定案），未對 MySQL 實測
- 未做 docker 實機驗證與健康檢查（`.env` 缺值的問題見 #33、#34；本次未確認是否已補上）
- 工作樹有一個 `.env.example` 的修改，不是本次任務產生的，沒有讀取，也沒有納入 commit，請使用者確認後自行處理

---

## 2026-12-07（一）討論記錄 #34

**本次完成：梳理架構與規劃**

盤點出的缺口（實作前未定案，或沒有對應任務）：
1. 沒有工單查詢 API（清單、詳情、轉移歷程、停表歷程），也沒有任務（#30）。
2. AI 分類（Structured Output）沒有接入建單，也沒有端點（#27）。
3. 沒有服務間的 Client Credentials，這是作業要求。
4. ai-assist-service 不在 compose：沒有 Dockerfile、沒有日誌分層，規格也沒寫連接埠（#27、#28）。
5. 沒有 JaCoCo 與覆蓋率目標；SpringDoc 沒有寫進規格。
6. 沒有 JPA Auditing，這是作業要求。
7. 7 天自動結案沒有實作，也沒有任務。
8. dashboard-service 沒有規格：狀態轉移事件缺少統計需要的資料，轉派也不發事件（#28）。
9. RAG (b)(c)(d) 的細節未定（#32）。另外，刪掉的種子文章重啟後會復活，種子文章也不會進索引（#29）。
10. 進度表沒有排入 m2、m3 的 tag 期限。
11. 已實作的決定沒有寫回 architecture.md：轉派 API、錯誤碼、chat 端點、8084、OpenAI 模型、notification_db（#26～#30）。
12. checklist 的「Jev 失敗時降級為規則式分派」與現行設計衝突。

使用者在兩個選擇題對話框中定案，全部採用推薦選項：
- **AI 分類**：由 AI 決定 category、priority、suggestedTeam，請求填的值作為失敗時的備援。在交易外同步呼叫，逾時 10 秒。
- **服務間驗證**：系統發起的呼叫用 Client Credentials（client `ticket-service`、角色 `SERVICE`）；代使用者的呼叫轉傳使用者的 Token。
- **任務順序**：m2 必做的項目優先（見 progress.md）。
- **Jev**：先依概念格式實作，實測後只改轉換類別。逾時：Jev (b) 10 秒、Jev (c) 5 秒。
- **RAG 索引與問答**：採用推薦規格，包括 collection、切段、搜尋 API、補索引 API、門檻 0.4、Top-K 4。
- **歷史工單**：只收已結案的工單，以 `ticket.closed` 事件送出內容。
- **儀表板**：事件帶工單快照與版本號；讀取模型 `ticket_sla_views`；兩個 API。
- **其餘全部採用推薦**：查詢 API、ai-assist 容器化、SpringDoc、JaCoCo（m2 40%、m3 60%）、JPA Auditing、7 天自動結案。

經使用者授權修改的文件：
- `docs/architecture.md`：
  - 寫入上述決定，並補記已實作的部分。
  - 新增 2.1、6.5、8.3～8.5、9.4～9.6 與第 10 節「品質、文件與部署」。
  - 修訂紀錄由第 10 節改為第 11 節。較早紀錄中的「第 10 節新增一行」指的是修訂紀錄。
- `docs/progress.md`：
  - 重排任務，新增「里程碑二衝刺（12/7–12/10）」作為目前階段，以及「里程碑三（12/11–12/20）」。
  - 補上【人工】項目與 tag 期限，新增【文件】標記。
- `docs/checklist.md`：改寫 Jev 降級那一項。
- `.claude/commands/dispatch.md`：
  - 步驟 1 改為派工前先找缺口；有缺口就用一次選擇題問完，回答後不再停下來。
  - 依審查意見補充：選項說明寫明會寫入 architecture.md，選擇即授權；「不再停下」只適用已回答的事項；步驟 4 告知 reviewer 哪些 docs 修改已獲授權。
  - 依第三個對話框的決定：步驟 3 改為執行 CLAUDE.md 規定的驗證指令。
- 依第三個對話框的決定修改：
  - `CLAUDE.md`「驗證」：JaCoCo 門檻設定後改跑 `mvn -q verify`；8084、8085 進入 compose 後加入健康檢查。
  - `.claude/agents/tester.md`：執行總管指定的驗證指令，並逐模組回報覆蓋率。

Chroma 相容性初步檢查（只讀 jar，未實際連線）：
- Spring AI 1.0.0 的 Chroma 客戶端使用 v2 API（`/api/v2/tenants/{tenant}/databases/{db}/collections...`），建立 collection 時帶 `hnsw:space`。
- 新增與刪除的路徑變數叫 `{collection_name}`，計數與查詢叫 `{collection_id}`。實際帶入的值須實測確認。

**reviewer 審查（一輪，只讀）：** 3 項必修、約 25 項建議，已全部修正或寫入規格。
- 必修 1：查詢 API 原寫「不透露工單是否存在」，與「先 404 再 403」矛盾。改為沿用 4.1 的檢查順序，可分辨工單是否存在列為已知限制。
- 必修 2：chat 寫成「須帶一個業務角色」，但實際上沒有業務角色也能呼叫。已問使用者，決定改為須帶一個業務角色。
- 必修 3：3.4 寫「選組由 suggestedTeam／category 負責」，與 8.1 的「suggestedTeam 只供顯示」相反。改為以 category 選組，與規則式分派的既有定案一致。
- 建議項中依既有慣例直接寫入規格的：
  - 查詢 API：檢查順序（限定參數的 403 先於 400），排序方向的預設值（同臨時停班清單）。
  - NULL 排序改用可攜寫法，H2 測試即可證明 MySQL 的行為。
  - 取 Token 的逾時 3 秒；服務帳號 Token 須通過現有 JwtDecoder，client scope 須含 basic、profile、roles。
  - ai-assist 容器內聽 8080，以及 compose 要傳入的環境變數。
  - chat 的 `action.code` 可能值（含 `INVALID_ARGUMENT`）。
  - 「未設定 `OPENAI_API_KEY` 仍可啟動」改註明尚未實作，由容器化任務處理。
  - 修正多處用詞：BeanOutputConverter 的註解、查詢腳本涵蓋的服務、事件的 `X-Request-Id` 只在有 request id 時才帶、dashboard 快照不含 title 與 description。
  - metadata 的 category 為 null 時省略。
  - Compose 驗收的做法：先停止既有專案，log Volume 會沿用。
  - progress.md：【人工】項目移到需要的位置；rag-eval 改標【人工】【文件】；Jev 實測取代準備階段的兩項。
  - ticket-service 與 kb-service 共用 `app` 帳號，列為已知弱點，留給架構文件 v2。
- 總管更正自己的錯誤：先前把 kb-service 寫成「compose 中等 Chroma healthy」，與使用者定案的「不依賴 Chroma」不符（審查項 D2 也指出 Spring AI 啟動時會連 Chroma）。改為不 `depends_on` chroma、向量庫延後到第一次使用時才初始化、啟動補索引時重試。
- 使用者在第三個對話框中定案，全部採用推薦選項：
  - 分類新增 `OTHER`，走預設組別。
  - chat 改為須帶一個業務角色。
  - Jev (c) 判斷與回答都用全部 Top-K，不再套門檻。
  - 驗證流程寫入 CLAUDE.md，條件式生效。
- 其他：
  - 審查期間有人移除了本則的「使用者要求」那一行，保留這個修改，只補回空行。
  - #27 中有一個 `sk-` 開頭的字串，經確認只有 18 個字元，出現在「請在 `.env.example` 加假值」的說明中，是示例假值，不是真金鑰。
  - 修正後沒有再做第二輪獨立審查，由總管自行檢查 diff。

**未決事項：**
- **Chroma 1.5.9 尚未實測**（新增、查詢、依條件刪除）。不相容時的替代順序見 architecture.md 5.1。
- **Jev 的請求與回應格式仍未實測**（準備階段的【人工】項目）。
- **docker 實機驗證仍卡住**：`.env` 仍缺 `NOTIFICATION_DB_PASSWORD`（#33）。
- **使用者要在 `.env` 與 `.env.example` 加入的變數**（後續任務需要）：
  - `TICKET_SERVICE_CLIENT_SECRET`（必填）
  - `DASHBOARD_DB_PASSWORD`（必填）
  - `OPENAI_API_KEY`（選填）

  既有環境另需手動新增 Keycloak client 與 `dashboard_db`，見 progress.md 的【人工】項目。
- **m2 時程**：期限 12/10 23:59，含今天只剩 4 天。若時間不夠，dashboard 與 RAG (d) 可能延到 m3，屆時再決定。
- **待實測的行為**：
  - RAG (b) 時確認：Chroma 元件延後初始化的做法；`initialize-schema` 建立的 collection 是否為 cosine。
  - AI 分類接入建單後的【人工】實測時確認：服務帳號 Token 的實際內容（`preferred_username`、`typ`、`realm_access`）。

---

## 2026-12-04（五）討論記錄 #33

**本次完成（/dispatch）：Jev (a) ticket-service 端**
- 建單交易提交後發布「工單已建立」事件（`ticket.created`）。`TicketCreatedEvent` 含 eventId、ticketId、title、description、priority、category、requestId；messageId 等於 eventId，並帶 `X-Request-Id`。分派成不成功都會發布，回滾時不發布；發布失敗只記 ERROR，建單照常成功
- 消費「Jev 判斷結果」：佇列 `ticket.jev-result`，死信走 `ticket.jev-result.dead` 進 `ticket.jev-result.dlq`，共用 `ticket.events.dlx`
  - 以單一 JPQL 更新只寫五個 Jev 欄位，不遞增 version、不改 updated_at、不寫轉移歷程；null 照寫為 NULL
  - 找不到工單時記 WARN 後丟棄；分數超出 1.00～5.00 時，該項存 NULL 並記 WARN
- 重試與死信比照 notification-service：重試 3 次（1s、2s、4s）後進死信。毒訊息直接進死信、不重試，包括：非 JSON、eventId 缺少或不是 UUID、ticketId 缺少、型別不符
- `tickets` 新增五個 Jev 欄位（8.1），由 `ddl-auto: update` 自動加欄位；不加入任何 API 回應
- 審查後修正：
  - 設定註解：更新 `ticket.events.enabled`、`default-requeue-rejected` 與 docker-compose 的相關註解
  - 重試設定移到 `config/application.yml`
  - RabbitMQ 帳密被拒時，ticket-service 不再啟動失敗：設定 `possibleAuthenticationFailureFatal=false`，並加上 5 秒到 60 秒的 recovery back-off
  - README 一句已知限制改為正確寫法
  - 一項測試斷言改為真正驗證行為
- tester（JDK 17，`mvn -q test`）通過：ticket-service 894、kb-service 138、notification-service 64、ai-assist-service 25 項，共 1121 項
- reviewer 共兩輪：第一輪通過，2 項建議修已修；修正輪複審通過，1 項建議修已修。最後一輪只改測試斷言與註解，由總管檢查 diff 並重跑全模組測試，沒有再做獨立審查

**實作時決定（規格未寫，尚未寫入 architecture.md）：**
- 防 lost update：五個 Jev 欄位設 `@Column(updatable = false)` 且不提供 setter，唯一的寫入途徑是 `TicketRepository.updateJevResult`。這是 JPQL 更新，不觸發 `@Version` 與 `@PreUpdate`。有測試證明轉移、分派等實體更新不會把 Jev 欄位覆寫回 NULL
- 「工單已建立」事件在分派之前登記 afterCommit，所以一定早於分派產生的狀態轉移事件
- 分數先以原值檢查範圍，範圍內再以 HALF_UP 四捨五入到兩位小數：4.995 存 5.00；5.004、0.995 存 NULL。Jev (b) 實作時應約定最多送兩位小數
- ticketId 為 0 或負數時視為找不到工單，記 WARN 後丟棄，不算毒訊息；未知欄位忽略，缺漏的欄位視為 null
- 消費端（監聽器、拓樸宣告、重試設定）與發布端共用 `ticket.events.enabled` 開關。Jev 使用專用容器工廠 `jevResultListenerContainerFactory`，不取代 Spring Boot 的預設工廠
- 死信訊息另加 `x-failure-reason`、`x-failure-type`、`x-failed-at` 三個 header；成功寫入時記一行 INFO（ticketId、eventId）

**審查意見，本次保留：**
- **RabbitMQ 帳密被拒時的 log 量。** 例如改了 `.env` 的 `RABBITMQ_PASSWORD`，但 RabbitMQ Volume 裡仍是舊帳密
  - 影響：ticket-service 照常啟動，但約每分鐘寫一筆附堆疊的 ERROR 進重要層（估計每天 4–7 MB，約一個月填滿 200 MB 上限）；rabbit 健康指標已關閉，所以 `/actuator/health` 看不出來
  - 保留理由：服務可用性優先，而且 log 量已比預設的每 5 秒一筆少 12 倍
  - 處理方式：發現後修正密碼並重啟，或調高 `LOG_IMPORTANT_MAX_SIZE`
- **broker 單純停機時的影響。**
  - 重要層每分鐘最多一行單行 redeclare ERROR，估計每天約 0.3 MB
  - broker 恢復後最多延遲 60 秒才重新消費；訊息留在 durable 佇列，不會遺失
  - spring-rabbit 重新連上後不重設 back-off，上限仍是 60 秒，重啟服務即重置
- MySQL 上，Jev 更新與狀態轉移理論上可能 deadlock，由既有機制處理：Jev 端會重試；使用者端回 409 `CONCURRENT_MODIFICATION`
- 兩個 Boolean 欄位在 MySQL 建成 `bit(1)`，與既有的 `response_breached` 等欄位一致；8.1 的 BOOLEAN 是邏輯型別
- 分數超出範圍的 WARN 不記數值，也不標為重要層：5.2 日誌規定只記工單 id、事件 id、失敗類型；「Jev 降級事件」屬於 ai-assist-service
- header 沒有或不合法時，每次重試會產生不同的 request id，與 notification-service 相同；正常流程一定帶 header
- 「找不到工單」以更新筆數判斷，依賴 Connector/J 預設的 `useAffectedRows=false`；日後若改成 true，最壞只是多一行誤判的 WARN，資料不受影響
- 送往死信 exchange 也失敗時，框架記的那行 WARN 沒有 request id，與 notification-service 相同
- `missingQueuesFatal` 維持預設：只有關閉 RabbitAdmin 時才可能觸發，正常部署不會發生
- 測試 `authenticationFailure_isNotFatal` 與其他測試重複，但無害

**未決事項：**
- **未做 docker 實機驗證與健康檢查。** 使用者的 `.env` 缺 `NOTIFICATION_DB_PASSWORD`，`docker compose` 無法解析設定
  - 須使用者補上後，依 README「既有 Volume」的步驟處理
  - 再執行 `docker compose up -d --build` 與兩個 `curl` 健康檢查，同時可確認 MySQL 已新增五個欄位、RabbitMQ 已出現 `ticket.jev-result` 與 `ticket.jev-result.dlq`
- **Jev (b) 上線前的事件會遺失。** 在 Jev (b) 宣告 `ai-assist.ticket-created` 之前，`ticket.created` 事件沒有綁定的佇列，會被丟棄；RabbitTemplate 未設 mandatory，丟棄時也不會有 ERROR。這段期間建立的工單不會有標記與分數，依 5.2 不補判斷
- notification-service 在 broker 停機時，推測也會每 5 秒在重要層記一行 redeclare ERROR（推論，未驗證，不在本任務範圍）
- README 尚未說明 Jev 結果的消費流程與死信佇列，留給 README 任務
- **下一個任務的前置條件。** Chroma RAG (b) 仍有三項待定（見 #32）；Jev (b) 實際呼叫 Jev 需要 `JEV_API_KEY`（測試用假伺服器）

---

## 2026-12-04（五）討論記錄 #32

**本次完成（只改文件，沒有改程式）：定案 Jev 訊息的事件 id 與佇列名稱**
- 使用者詢問 `/dispatch` 為何一直卡住：排在前面的 Chroma RAG (b)、Jev (a) 在文件中都還有「實作前須定案」的空白，依 CLAUDE.md 必須停下來問；本次改以選擇題一次問完
- 5.2 定案：兩種訊息比照狀態轉移事件，各帶 `eventId`（UUID，同時設為 AMQP messageId），並列出完整欄位
- 5.2 定案：佇列沿用 notification-service 的命名。ai-assist-service 消費 `ticket.created` 用 `ai-assist.ticket-created`；ticket-service 消費 `ticket.jev.result` 用 `ticket.jev-result`；死信 key 加 `.dead`、死信佇列加 `.dlq`，共用 `ticket.events.dlx`
- 使用者同意先把文件定案（含 #31 的修改）獨立 commit，再派工 Jev (a)
- #31 列的未決事項中，佇列名稱、eventId、文件未 commit 三項已於本次解決
- architecture.md 第 10 節新增一行

**未決事項：**
- 佇列由消費端宣告，發布端只宣告 exchange（與 notification-service 相同）。因此在 ai-assist-service 完成 Jev (b) 並宣告佇列之前，「工單已建立」事件沒有綁定的佇列，會被 RabbitMQ 直接丟棄
- Chroma RAG (b) 仍有三項待定：搜尋 API 的路徑與格式、補索引的觸發方式與權限、刪除文章時索引刪除失敗的處理；派工前須先定案
- progress.md 的排序：RAG (c)(d)、Jev (c) 是否延後，仍待使用者決定（沿自 #31）

---

## 2026-12-04（五）討論記錄 #31

**本次完成（只改文件，沒有改程式）：定案 Jev (a) 訊息格式，勾選 RabbitMQ 項目，整理紀錄編號**
- 使用者同意先做 Jev (a)，本次尚未派工（沒有執行 `/dispatch`）
- 5.2 定案：「工單已建立」routing key 為 `ticket.created`，「Jev 判斷結果」為 `ticket.jev.result`，沿用既有 topic exchange
- 5.2 定案：JSON 欄位用 camelCase；分數由 ai-assist-service 換算成 1.00～5.00 後才送出；ticket-service 遇到超出範圍的分數，該項存 `NULL` 並記 WARN，其餘欄位照常寫入（5.3 同步調整）
- 第 7 節「RabbitMQ 消費失敗處理策略」改為已勾選，依 2026-12-02 紀錄 #24 的使用者定案與已實作的 notification-service
- architecture.md 第 10 節新增本次變更一行
- 紀錄編號：定案 Jev 職責的那則由 #29 改為 #30，內容未改
- 以下兩項已完成，未在舊紀錄上改動：`.env.example` 的 `JEV_API_KEY`（commit `10523fb`）、`TicketTriageServiceOpenAiIT.java` 納入版控（commit `a14b1ba`）

**未決事項：**
- 佇列名稱（ai-assist-service 消費事件的佇列、ticket-service 消費結果的佇列）尚未定義；若要照 notification-service 的命名規則，須使用者確認後寫入 5.2
- 5.2 日誌規定要記「事件 id」，但事件欄位沒有列出 eventId，須確認是否新增
- progress.md 的排序未調整：RAG (c)(d)、Jev (c) 是否延後，待使用者決定
- Jev (a) 尚未派工；派工時須指定 `/dispatch Jev (a)`，否則總管會挑到 Chroma RAG (b)
- 文件修改尚未 commit，待使用者確認後再收尾

---

## 2026-12-04（五）討論記錄 #30

**本次完成（只改文件，沒有改程式）：定案 Jev 職責，解決 5.2 與 6.3 的矛盾**
- 使用者定案 Jev 做：工單打分（5.3）、問答把關（新增 5.4）、主管介入標記、資安事件標記；不做：選組與改派（列為日後可擴充）、疑似重複、優先級複核、挑工程師、結案確認
- Jev 不參與選組：分派一律由規則式負責，Jev 結果只寫標記與分數，不改變分派，也不自動執行不可逆的動作（3.4、6.3）
- 觸發：ticket-service 建單提交後發布「工單已建立」事件（新 routing key），組別沒人而停在 Open 的工單也會被判斷
- 寫回：ai-assist-service 將結果發成 RabbitMQ 訊息，由 ticket-service 消費寫入；不需要服務帳號、新角色或寫入 API；寫入不遞增 `version`
- 門檻：`noul` ≥ 0.7 為是，寫在設定檔；失敗存 `NULL`（未判斷），不等於否
- 主管介入、資安事件只標記不通知，`ENGINEER`、`ADMIN` 可見，清單可依標記篩選
- 問答把關 Jev 失敗時退回相關度門檻
- `tickets` 新增 `needs_escalation`、`security_incident`（8.1）；金鑰環境變數定為 `JEV_API_KEY`
- progress.md 原兩項 Jev 改為 Jev (a)(b)(c)，Jev (a) 不需要 API Key

**未決事項：**
- Jev `noul`、`Score` 的實際格式與逾時秒數須實測（需 Jev API Key，準備階段兩項【人工】仍未完成）
- 相關度門檻值仍待定（RAG 問答前）
- 目前沒有 `GET /api/tickets` 清單與詳情 API，progress.md 也沒有對應項目；分數排序與標記篩選須等清單 API 實作時套用
- 「工單已建立」事件發布失敗時該單不會有標記與分數，不做補判斷（已知限制）
- `.env.example` 需加 `JEV_API_KEY` 假值

---

## 2026-12-04（五）討論記錄 #29

**本次完成（/dispatch）：Chroma RAG (a)：kb-service 文章 CRUD API**
- 先定案 RAG 分工與文章 API 細節並寫入 architecture.md（5.1、7、9.2、9.3），progress.md 的 Chroma RAG 拆成 (a)–(d)（commit `6bfe712`）
- `POST／GET／PUT／DELETE /api/articles`：權限依 4.1（多業務角色與無業務角色回 403），回應 DTO，錯誤格式與 log 依 9.3、4.2
- 規格未寫、實作時決定（尚未寫入 architecture.md）：可排序欄位 id／title／category／createdAt／updatedAt，預設 createdAt 由新到舊；新增回 201；清單每筆回完整 content；title、content 全空白回 400；category 空白存 null，查詢參數 `category=` 空白回 400；PUT 內容相同時 updatedAt 不變
- tester（JDK 17，`mvn -q test`）通過：ticket-service 746、kb-service 138、notification-service 64、ai-assist-service 25 項。第一次執行時 `TicketAssignApiTest` 9 項錯誤（執行中途停頓近兩小時，研判電腦睡眠使 H2 記憶體資料庫消失，屬推論），未改程式重跑全數通過
- reviewer 沒有必須修正的項目

**審查建議，本次保留（規格未定或超出本次範圍）：**
- `data.sql` 以 `INSERT IGNORE` 固定插入 id 1–5 且每次啟動執行，刪除的種子文章重啟後會復活；做索引 (b) 前須定案
- `Article` 沒有版本欄位：併發更新後寫者覆蓋，更新途中被刪除可能回 500；9.3 未定義文章的併發錯誤碼
- POST／PUT 帶不支援的 `Accept` 時，資料已寫入卻回 406，重試會產生重複文章
- 測試只經由 interceptor 驗權限，未直接測 Service 層檢查；畸形 JSON 與非數字 id 的 log 不含輸入值沒有斷言
- 請求沒有總大小上限；`@Size` 以 UTF-16 單位計算（emoji 算 2）
- 文章時間取 JVM 預設時區，容器時區未設定（3.3 的時區規定只寫工單）

**未決事項：**
- 未啟動 docker compose 對真實 MySQL 驗證中文寫入，也未做健康檢查（僅 H2 測試）
- README 尚未列文章 API
- 做 (b) 前須定案：搜尋 API 路徑與格式、補索引的觸發方式與權限、索引刪除失敗的處理（architecture.md 第 7 節）
- `.env.example` 尚未加 `OPENAI_API_KEY`；`TicketTriageServiceOpenAiIT.java` 仍未納入版控

---

## 2026-12-03（四）討論記錄 #28

**本次完成：Spring AI Function Calling（`assignTicket`）與轉派 API**
- 使用者定案：負責工程師與 `ADMIN` 可轉派（architecture.md 4.1 已更新）；限 ASSIGNED、PENDING，系統在新組別挑未結案最少者，狀態不變、不重算 SLA，歷程寫入 `status_transitions`；入口為 ai-assist-service 的 REST 對話端點
- ticket-service：`PUT /api/tickets/{id}/assign`（body `team` 必填、`reason` 選填），歷程 from 與 to 為同一狀態；新增錯誤碼 409 `REASSIGNMENT_NOT_ALLOWED`（狀態不可轉派或已在該組）、409 `NO_ASSIGNEE_AVAILABLE`；組別不存在回 400
- ai-assist-service：`POST /api/assistant/chat`（body `message`，≤2000）；新增 JWT 驗證與 request id；函式白名單只有 `assignTicket`，驗證組別與工單編號（須出現在使用者訊息），每個請求最多一次；以呼叫者的 Token 與 request id 呼叫 ticket-service
- 回覆含 `action`（實際結果）；模型失敗且未執行任何操作回 503 `AI_UNAVAILABLE`；呼叫 ticket-service 逾時或 5xx 回 `TICKET_SERVICE_UNAVAILABLE`（結果不明）
- `mvn -q test`（JDK 17）通過：ticket-service 746、kb-service 82、notification-service 64、ai-assist-service 25 項
- reviewer 無阻擋問題；logger 遮蔽、未執行時的回覆標示、例外處理、工單編號驗證、逾時測試、併發訊息用詞、修訂紀錄順序已修正（修正後未再做一次獨立審查）

**已知限制：**
- 未以真實 OpenAI 與執行中的服務做端到端驗證（測試用本機假伺服器）
- 工單編號只接受 `#1234`、「工單 1234」等寫法；一次要求多張只處理第一張，回覆不提其餘
- 轉派與狀態轉移併發的 409 沒有專門測試（靠 `@Version`）
- 轉派不發布事件（狀態沒變），日後 dashboard-service 的工程師負載需要另外處理
- ai-assist-service 只有簡單的錯誤 log，沒有分層保存；4.2 的範圍目前只含 ticket-service、kb-service
- 對話不保留上下文，每個請求獨立

**未決事項：**
- architecture.md 尚未寫入：轉派 API 與錯誤碼（9.1、9.3）、對話端點、轉派歷程格式
- ai-assist-service 仍未納入 docker-compose.yml
- `TicketTriageServiceOpenAiIT.java` 仍未納入版控（本次未動）

---

## 2026-12-03（四）討論記錄 #27

**本次完成（/dispatch）：ai-assist-service 骨架＋Spring AI 工單分類（Chat／PromptTemplate／Structured Output）**
- 使用者定案：模型供應商用 OpenAI，金鑰只走環境變數 `OPENAI_API_KEY`，chat 模型預設 gpt-4o-mini（`OPENAI_CHAT_MODEL` 可調）；本次範圍為新增 ai-assist-service ＋ 三項，Function Calling 拆到下一輪；收尾時把 progress.md 的「目前階段」移到 AI 整合（以上尚未寫入 `docs/architecture.md`）
- 新增 `ai-assist-service` 模組（Spring AI 1.0.0）：`TicketTriageService.triage(title, description)` 以 `PromptTemplate` 組 prompt，`BeanOutputConverter` 解析 `TicketTriage`（category、priority、suggestedTeam、estimatedHours）；回傳 `TriageResult`，失敗（TIMEOUT、CALL_ERROR、PARSE_ERROR、INVALID_RESPONSE）不丟例外；驗證 priority、category／team 白名單、estimatedHours 範圍；WARN log 不含工單內容與金鑰，並關閉會輸出模型原文的 BeanOutputConverter logger
- 不新增 REST 端點，只有啟動類與 `/actuator/health`
- progress.md 原一項拆成兩行：本次勾選 Chat／PromptTemplate／Structured Output；Function Calling 留待下一輪
- tester（JDK 17，無 `OPENAI_API_KEY`，`mvn -q test`）通過：ticket-service 737、kb-service 82、notification-service 64、ai-assist-service 13 項
- reviewer 無阻擋問題

**審查意見，本次保留：**
- 以 Jackson 的 `@JsonClassDescription`／`@JsonPropertyDescription` 取代規格 5.1 寫的 `@Description`：Spring 的 `@Description` 不能用在 record 欄位，Jackson 註解為 Spring AI 的 JSON Schema 產生器所認得，效果等價
- 白名單（categories `NETWORK`、`SOFTWARE`；teams `general`、`network`、`software`）與 ticket-service 設定檔各自維護，需人工同步；AI 無法回傳「其他」類別
- Spring AI 1.0.0 官方對應 Spring Boot 3.4，專案為 3.3.5；實測編譯、Context 與測試皆通過，日後若出現相容問題可改 `spring-ai.version`
- 逾時只讓呼叫端立即返回，底層 HTTP 連線是否中斷取決於 OpenAI client

**未決事項：**
- `.env.example` 尚未加 `OPENAI_API_KEY`（該檔讀取被權限規則擋下，implementer 未修改）；請使用者手動加 `OPENAI_API_KEY=sk-fake-replace-me`
- ai-assist-service port 8084 為 implementer 的假設（`AI_ASSIST_PORT` 可覆寫），architecture.md 未定義；未納入 docker-compose.yml
- 未設 `OPENAI_API_KEY` 時 `application.yml` 預設空字串，實際執行時服務啟動或呼叫會失敗，尚未實測
- 分類結果尚未接入建單流程（建單目前由請求提供 priority）；規格 5.2 與 6.3 對 Jev 職責的矛盾仍待定案
- 專案仍無覆蓋率工具

---

## 2026-12-03（四）討論記錄 #26

**本次完成（/dispatch）：建單 API `POST /api/tickets`**
- 使用者定案 body：`title`（必填、≤255）、`description`（選填、≤5000）、`priority`（必填，P1／P2／P3）、`category`（選填、≤255）；`requester_id` 取自 Token 的 `sub`，body 不接受 requester_id、status、createdAt 等欄位（規格原本未寫，尚未寫入 `docs/architecture.md`）
- ticket-service 新增 `TicketCreationService`（`@Transactional`：以 `SlaCalculatorProvider` 算 due time、存單、同交易呼叫 `AutoAssignmentService.assign()`；組別無工程師時維持 Open 且不回滾）、`CreateTicketRequest`、`TicketCreateAccessInterceptor`／`TicketCreateWebConfig`（多業務角色 403 發生在 body 驗證之前）、`TicketController.create`（201，回 `TicketResponse`）
- Token 缺少 `sub` 或 `sub` 超過 36 字元回 403（規格未明說，保守處理）
- tester（JDK 17，`mvn -q test`）通過：ticket-service 737、kb-service 82、notification-service 64 項
- reviewer 無阻擋問題

**審查意見，本次保留：**
- `category` 為空字串或空白時原樣存入，分派落到預設組別：規格未規定、行為正確；日後依 category 篩選或統計時可能出現空字串與 NULL 兩種「無分類」
- 攔截器丟出的 403 是否經 4.2 的錯誤 log 與 request id，測試未直接斷言 log 行

**已知限制：** 建單本身不發布事件，只有自動分派成功時才發布既有的 OPEN→ASSIGNED 事件；回應不含 due time（既有 DTO 沒有該欄位）；AI 分類尚未接入，priority 由請求提供

**未決事項：**
- 停班長度沒有上限（見 #較早紀錄），仍未決定
- 本機已安裝 JDK 17（上一則記錄的 JDK 21 已不適用），專案根 pom 沒有 jacoco，覆蓋率工具與目標尚未設定
- 休假日與補班日實際日期、Jev 相關項目仍待處理

---

## 2026-12-02（三）討論記錄 #25

**本次完成（/dispatch）：系統自動分派邏輯（規則式備援）＋啟動時補分派**
- 先單獨提交 `.env.example` 補上 `NOTIFICATION_DB_PASSWORD`（46dcf66）
- 使用者定案六項規則（設定檔維護工程師名單與 category 對照、無分類用預設組別、同步執行、未結案只算 ASSIGNED／PENDING、平手挑最小 `engineer_id`、組別無人維持 Open）與「啟動時補分派」，已寫入 `docs/architecture.md` 3.4 與第 7 節
- ticket-service 新增 `AutoAssignmentService.assign(Ticket)`（沿用既有轉移邏輯，`changed_by` 為 `SYSTEM`）與 `UnassignedTicketRetrier`：`ApplicationReadyEvent` 時依 `created_at` 由舊到新補分派 OPEN 工單，每張獨立交易，單張失敗只記 ERROR
- tester（JDK 21，`mvn -q test`）通過：ticket-service 700、kb-service 82、notification-service 64 項
- reviewer 無阻擋問題，三項低嚴重度建議見下

**審查意見，本次保留：**
- 補分派對已有 `assignee_id`／`assigned_team` 的 OPEN 單會直接覆寫：正常流程 OPEN 單不帶這些值，屬資料異常才會碰到，覆寫以規則重新分派可接受
- `TicketRepository` Javadoc 孤兒段落與全名 `java.util.Collection`：僅格式問題，不影響行為，下次碰到該檔時順手整理
- `application.yml` 預設帶範例組別與工程師 ID 1～5：測試需要此設定，README 已提醒部署前替換

**已知限制：** 補分派與新單建立同時發生時可能讀到同一份計數而派給同一人，不加鎖；須等重啟才補分派

**未決事項：**
- 建單 API（`POST /api/tickets`）尚未實作，`assign()` 尚未接進任何建單流程；已新增 progress.md 待辦，須在同一交易內呼叫 `assign()`
- 本機 JDK 25 與 Lombok 1.18.34 不相容，測試須用 JDK 21（路徑在 JAVA_HOME 設定）
- 休假日與補班日實際日期、Jev 相關項目仍待處理

---

## 2026-12-02（三）討論記錄 #24

**本次完成（/dispatch）：RabbitMQ 異步通知流程與死信佇列**
- ticket-service 在狀態轉移交易提交後（afterCommit）發布事件；發布失敗只記 ERROR，不影響轉移。事件欄位：eventId、ticketId、fromStatus、toStatus、changedBy、changedAt、requestId
- 新增 notification-service（port 8083）：消費事件寫入通知歷程表 `notification_histories`，以 eventId 冪等；新增 `notification_db` 與專屬帳號 `notification`（`app` 不授權）
- 失敗策略：本地重試 3 次（間隔 1s、2s、4s，可設定，共最多處理 4 次）後送 DLX → DLQ，附失敗原因 header；毒訊息（解析失敗、事件內 requestId 不合法）不重試直接進 DLQ；不自動重放
- tester（JDK 21，`mvn -q test`）通過：ticket-service 679、kb-service 82、notification-service 64 項
- reviewer 的一項中度問題（事件內 requestId 未驗證即寫入資料表）與 RetryProperties 驗證已修正

**使用者定案（規格原本未寫，尚未寫入 `docs/architecture.md`）：**
- 消費失敗：重試 3 次後進 DLQ；觸發事件為狀態轉移；通知只寫歷程表；本任務新增 notification-service

**實作時自行決定（規格未寫）：**
- 「重試 3 次」解讀為首次失敗後再重試 3 次；死信以 republish 加 header 實作，失敗時退回 reject
- `notification_histories` 欄位：id、event_id(unique)、ticket_id、from_status、to_status、changed_by、changed_at、request_id、content、created_at
- `ticket.events.enabled` 開關（測試關閉）；ticket-service 不 `depends_on` rabbitmq；兩服務關閉 rabbit 健康指標
- `RetryProperties` 以 `InitializingBean` 驗證（未加 validation 依賴）
- `scripts/find-log.ps1` 納入 notification-service

**審查意見，本次保留：**
- 死信 republish 無 mandatory／confirm：DLQ 被手動刪除時可能遺失（拓樸會在連線時重建，風險低，README 已說明未啟用 confirm）
- 重試在消費執行緒 sleep：資料庫中斷超過約 7 秒時 prefetch 內訊息會進 DLQ，需人工重放（符合定案策略）

**未決事項：**
- `.env.example` 尚未補 `NOTIFICATION_DB_PASSWORD`（agent 與總管皆無權限修改此檔），須使用者手動補，否則 `docker compose up` 缺變數報錯
- 未做 docker 實機端到端驗證（真 RabbitMQ／MySQL、DLQ 實際入列、notification-service 映像與健康檢查）
- architecture.md 待補：notification-service 資料表、notification_db、port 8083、第 7 節 RabbitMQ 失敗策略可勾選
- 事件先於 notification-service 啟動時發布會因無佇列而丟失（README 已列已知限制）
- 本機預設 JDK 25 與 Lombok 1.18.34 不相容，跑 mvn 須用 JDK 21

---

## 2026-12-01（二）討論記錄 #23

**本次完成（/dispatch）：臨時停班登記**
- 新增 `work_closures` 表（8.1）與登記、查詢、取消三個 API（9.1，限 `ADMIN`）
- 工作時間扣除未取消停班時段的聯集；每次計算重讀資料庫，不快取。`SlaCalculator` bean 移除，改經 `SlaCalculatorProvider.current()` 取得，日後建單算 due time 也須走此路徑
- 併發取消以條件式更新處理，後到者回 409 `WORK_CLOSURE_ALREADY_CANCELLED`
- reviewer 必須修一項：非 ADMIN 送 multipart 回 500 或 413。已關閉 multipart（`spring.servlet.multipart.enabled: false`，日後新增上傳端點須重新處理檢查順序；狀態轉移端點收到 multipart 回 415）。另修正 `Accept: application/xml` 時業務錯誤回 500。修正後沒有再做一次獨立審查
- tester 執行 `mvn -q clean test`（JDK 21）通過：ticket-service 667 項、kb-service 82 項
- 重建後兩服務健康檢查 `UP`，未帶 Token 呼叫停班 API 回 401；implementer 確認既有 MySQL 已建出 `work_closures`（時間欄位 `datetime(6)`，同其他表）

**使用者定案（規格原本未寫，尚未寫入 `docs/architecture.md`）：**
- 查詢分頁：`page`、`size`，預設每頁 20、上限 100；預設依 `startsAt` 由新到舊，可用 `sort` 改；回應含總數與頁數
- 期間篩選：`from`、`to` 皆可省略，停班時段與查詢期間重疊即列出，端點相接不算；兩者都給時 `to` 須晚於 `from`；`includeCancelled=true` 才列已取消
- 停班 API 上非 `ADMIN` 一律先回 403，不檢查請求內容；取消不存在的紀錄也回 403

**實作時自行決定（規格未寫）：**
- `size` 超過 100、查詢參數重複或空字串回 400，未知參數忽略；`page` 從 0 起算；`sort` 只接受單一 `欄位[,asc|desc]`（`id`、`startsAt`、`endsAt`、`createdAt`、`cancelledAt`）
- 時間只接受 ISO 當地時間（帶時區回 400），年份 1000–9999；request body 多餘欄位忽略；登記回 201、取消回 200

**審查意見，本次保留：**
- 停班紀錄遇鎖等待逾時或 deadlock 時回 409 `CONCURRENT_MODIFICATION`，訊息寫的是工單。9.3 只定義工單轉移的併發衝突，停班的錯誤碼與訊息屬規格未定義；一般併發取消不會走到此處
- 管理者帶不相容的 `Accept`（如 `text/plain`）登記時回 406，但資料已寫入（框架既有行為；取消與轉移依同樣機制推斷也有，未實測）。直接加 `produces` 會讓非管理者先拿到 406，與「先回 403」衝突

**尚未實測：**
- 併發取消只在 H2 驗證，MySQL 未測；未用 Keycloak 真實 Token 呼叫開發環境的停班 API
- 轉移交易建立資料庫快照後才提交的停班，該次轉移推斷看不到（依 REPEATABLE READ 推斷）
- 超過 Tomcat 可丟棄上限（預設 2MB）的 multipart 請求，用戶端是否收得到 403
- implementer 測試時 kb-service `RequestIdTest.generatedIdIsNotRegeneratedOnErrorDispatch` 失敗過一次（本次未改 kb-service，之後皆通過，原因未查）

**未決事項：**
- 停班長度沒有上限（規格未規定）：年份誤打成遠期會讓工作時間長期歸零，且到期時間計算可能逐日迴圈很久或超出資料庫日期範圍。建單任務前須決定
- ADMIN 對停班 API 送 multipart 回框架格式的 415（9.3 未列）
- 上述使用者定案是否寫入 `docs/architecture.md`；README 是否補停班 API 說明
- 本機預設 JDK 25 仍無法編譯（既有問題）
- 下一個任務：RabbitMQ 異步通知流程（第 7 節死信佇列 / 重試上限策略尚未決定）
- 其餘維持 #22 的狀態

---

## 2026-12-01（二）討論記錄 #22

**本次完成（/dispatch）：第三方登入（GitHub、Google）**
- 以 Keycloak Identity Provider 串接，金鑰走環境變數（compose 設為必填）；首次建立帳號只給 `EMPLOYEE`。`docker-compose.yml` 與 realm 的初稿是任務開始前已在工作樹的修改，使用者指定納入
- 修正初稿錯誤：角色 mapper 類型 `hardcoded-realm-role-idp-mapper` 不存在，登入時發生 NullPointerException，改為 `oidc-hardcoded-role-idp-mapper`
- README 新增第三方登入說明與驗證狀態；新增 realm 設定的回歸測試；`.env.example` 檔尾追加四個假值
- tester 執行 `mvn -q clean test`（JDK 21）通過：ticket-service 514 項、kb-service 82 項。reviewer 的兩項必須修已處理（README 驗證狀態、`.env.example` 由使用者檢視）；審查後的修改沒有再做一次獨立審查
- 套用新 compose 後 keycloak `healthy`，兩服務健康檢查 `UP`

**實機驗證：**
- 一次性 Keycloak 容器（內建資料庫、`.env` 的金鑰；mapper 類型以管理 API 改正）：使用者實際以 Google、GitHub 登入成功，帳號自動建立並連結，業務角色只有 `EMPLOYEE`。GitHub 第一次因 `.env` 金鑰錯誤失敗，使用者更正後成功
- 以修正後的 realm 檔全新匯入（假金鑰，未登入）：兩個登入方式啟用、金鑰佔位字串有代換、兩個 mapper 類型存在、預設角色不含業務角色

- 現有開發環境重新匯入 realm（經使用者同意，由容器內指令使用其管理員密碼，未顯示）：刪除前列出內容，只有設定檔原有的帳號、角色與 client。匯入後三個測試帳號為固定 ID，兩服務健康檢查 `UP`
- 現有環境實際登入：使用者以 GitHub 登入成功；再以相同 Email 的 Google 登入，出現「Account already exists」，選擇加入既有帳號並以 GitHub 重新驗證後連結成功。查得只有一個第三方帳號，同時連結兩平台，業務角色只有 `EMPLOYEE`

**尚未實測：**
- 升級並移除 `EMPLOYEE` 後再次登入不被加回（只有 implementer 查閱 Keycloak 26.8.2 原始碼的依據）
- 連結到 `ENGINEER`、`ADMIN` 帳號時的角色（若多出 `EMPLOYEE` 會被 403）、與密碼帳號同 Email 的連結
- 以第三方登入取得的 Token 呼叫 API
- README 中 GitHub、Google、Keycloak 主控台的選單與欄位名稱未對照實際畫面

**未決事項：**
- `README.md`「停止與清除」原有 `docker compose down -v` 說明（非本次新增），是否調整待使用者決定
- 啟用 SMTP 時須重新檢查帳號連結流程
- 下一個任務：臨時停班登記（`work_closures` 表與管理 API）
- 其餘維持 #21 的狀態

---

## 2026-12-01（二）討論記錄 #21

**本次完成：GitHub、Google OAuth 用戶端（【人工】）**
- 使用者表示已建立兩個 OAuth 用戶端並要求勾選 `docs/progress.md` 的兩個項目。金鑰未提供給 Claude，回呼網址與登入流程尚未驗證

**未決事項：**
- 第三方登入實作時須確認：回呼網址指向 Keycloak（`http://localhost:8080/realms/smart-ticket/broker/github/endpoint`、`.../broker/google/endpoint`）、金鑰以環境變數提供、Google 同意畫面若為測試中須加入測試使用者
- `docs/architecture.md` 第 7 節的對應待確認項目未勾選（本次未要求修改）
- 其餘維持 #20 的狀態

---

## 2026-12-01（二）討論記錄 #20

**本次完成：一個帳號只能有一個業務角色（#19 的後續修正）**
- 使用者定案：Token 帶兩個以上業務角色時回 403，在查詢任何資料之前檢查；沒有業務角色的開單人維持可結案。取代 #19「同時帶多個業務角色時不拒絕」
- 依使用者要求將上述規則與狀態轉移 API 的檢查順序寫入 `docs/architecture.md` 4.1（#19 的對應未決事項已解決）
- tester 執行 `mvn -q clean test`（JDK 21）通過：ticket-service 504 項、kb-service 82 項。reviewer 無必須修
- 重建後現有環境兩服務健康檢查皆 `UP`

**補充：#19 提交後的實機驗證（臨時環境，早於本次修改，未含多角色規則）**
- 以隔離的臨時 MySQL（tmpfs）、Keycloak 與 ticket-service 容器（假密碼），用真實 Token 呼叫轉移 API，11 個案例（200、401、403、404、409）全部符合預期；資料庫只寫入成功轉移的歷程，被拒請求各有 log，未搜到 Token。#19「以真實 Token 呼叫現有 API」一項在臨時環境已驗證，使用者的現有環境仍未測

**審查建議，本次保留：**
- 多角色檢查由各 Service 方法自行呼叫（目前只有一個端點）。臨時停班 API 與 KB API 實作時須套用並附測試，屆時評估是否改為集中檢查；kb-service 是另一模組，需自行實作
- `architecture.md` 的「業務 API 一律回 403」未另註明在身分驗證與請求格式驗證之後：401 屬驗證層，400 順序已寫在狀態轉移 API 段落；其他 API 的順序規格尚未定義

**未決事項：**
- 第三方登入任務注意：若以 default role、default group 或 composite role 給首次登入的 `EMPLOYEE`，之後指派 `ENGINEER`、`ADMIN` 會形成多角色而被全部拒絕，須使用升級時可移除 `EMPLOYEE` 的指派方式
- 下一個任務：臨時停班登記（`work_closures` 表與管理 API）
- 其餘維持 #19 的狀態

---

## 2026-12-01（二）討論記錄 #19

**本次完成（/dispatch）：至少兩種角色權限區隔**
- 目前業務 API 只有工單狀態轉移，權限只套用在此端點；4.1 對照表的查詢、KB、停班、儀表板、Jev 分數，於對應 API 實作時套用。kb-service 未修改
- 使用者定案（規格原本未寫）檢查順序：找不到工單 404 → 非開單人也非負責工程師 403（不透露工單狀態）→ 有關係但轉移不合法 409 → 合法但身分不符 403 → 重開期限與資料一致性檢查
- 使用者定案：三個測試帳號用固定 ID，5 筆測試工單的 `requester_id` 填 test-employee 的 ID，既有開發資料庫由 `data.sql` 回填
- `tickets` 新增 `requester_id`（8.1）；權限判斷在 Service 層，不檢查權限的轉移方法為 package-private，保留給日後的系統動作（目前無呼叫端）
- tester 執行 `mvn -q clean test`（JDK 21）通過：ticket-service 487 項、kb-service 82 項。reviewer 無必須修
- 實際環境：`docker compose up -d --build` 後兩服務健康檢查 `UP`；既有 MySQL 成功新增欄位並回填 5 筆；未帶 Token 回 401
- 一次性 Keycloak 容器（內建資料庫、假密碼）實測：匯入後三個帳號的 `sub` 等於固定 ID，角色與 `engineer_id` 正確
- 尚未實測：現有環境的 realm 重新匯入、以真實 Token 呼叫現有 API 驗 403 與成功轉移、README 重新匯入步驟的主控台操作

**審查建議，本次保留：**
- 沒有測試比對 realm 檔與 `data.sql` 的固定 ID 是否一致：目前兩處一致且已實測；改其中一處時須一併修改
- 回填只補 id 1–5 的空值：定案範圍就是 5 筆測試工單，目前沒有建單 API；其他舊列維持空字串（README 已註明）
- 併發沒有針對權限的測試：目前由 `@Version` 保證一致。實作轉派時，`assignee_id` 須經 JPA 更新或遞增 version，並補「轉派與舊負責人同時轉移」的測試
- 404 與 403 可分辨工單 id 是否存在：為定案順序的結果

**實作時自行決定（規格未寫明）：**
- 沒有任何業務角色的開單人也能結案（依「開單人與角色無關」）
- Token 同時帶多個業務角色時不拒絕，只看是否含 `ENGINEER`

**未決事項：**
- 檢查順序尚未寫入 `docs/architecture.md`，是否補上待使用者決定
- 現有 realm 的測試帳號仍是隨機 ID，使用者依 README 重新匯入後（會刪除該 realm 手動建立的帳號與設定），test-employee 才能結案測試工單
- 下一個任務：臨時停班登記（`work_closures` 表與管理 API）
- 其餘維持 #18 的狀態

---

## 2026-12-01（二）討論記錄 #18

**本次完成（/dispatch）：Keycloak 整合（登入發 Token、API 驗證）**
- 使用者同意進入第 2 週（「目前階段」標記已移動）；準備階段兩個 `【人工】` 項目仍未完成
- 使用者同意的做法：realm 設定檔放 repo 並啟動時匯入；主要 client 走 Authorization Code + PKCE；帳號密碼直接換 Token 只給本機開發用 client；三角色各一個測試帳號，密碼走環境變數；本任務只做驗證與 401，角色權限與 403 留給下一任務
- 兩服務以 OAuth2 Resource Server 驗證簽章、issuer、有效期限（要求有 `exp`），只接受 `typ=Bearer` 的 access token；`/actuator/health` 免 Token；ticket-service 的 `changed_by` 改記 `preferred_username`，缺少時回 401
- 新增相依 `spring-boot-starter-oauth2-resource-server`
- Keycloak 8080 埠改為只綁 `127.0.0.1`；關閉 `smart-ticket` realm 內建 `admin-cli` 的帳號密碼換 Token（修改前實測可換）
- 審查後修正：拒收 ID Token（修改前實測可通過）、`admin-cli`、埠綁定、README 範例加註。修正後以 JDK 21 執行 `mvn -q clean test` 通過：ticket-service 352 項、kb-service 82 項。修正後沒有再做一次獨立審查
- 以一次性 Keycloak 容器（開發資料庫，未動現有環境與 Volume）實測：匯入、環境變數代換密碼、Token 內容、兩服務接受 access token 並拒絕 ID Token、README 的 PowerShell 取 Token 指令（改埠號與工單 id，互動式密碼視窗未測）
- 尚未實測：Docker 映像建置、套用新 compose、兩服務健康檢查、容器網路取得驗證金鑰、Docker 內重要層 log 寫入

**commit 後補充（同日）：**
- 使用者已在 `.env` 補上三個變數，並要求代為更新 `.env.example`：只在檔尾追加三個假值，未讀取檔案內容；提交前由使用者檢視差異。下方 `.env.example` 一項與「未決事項」第一項以本段為準
- 實際環境實測通過：`docker compose up -d --build` 建置成功、所有容器 healthy、兩服務健康檢查 `UP`、`smart-ticket` realm 匯入成功、Keycloak 埠只綁 `127.0.0.1`
- 兩服務對「未帶 Token」與「偽造簽章」的請求回 401（偽造簽章回 401 而非 500，推斷容器網路可取得驗證金鑰）；四筆紀錄在 Docker 的一般層與重要層都查得到（#17 的重要層未實測事項，401 部分已驗證）
- 尚未實測：以使用者的測試帳號取得 Token 後呼叫現有環境的 API

**審查指出、本次未修（保留理由）：**
- `.env.example` 尚未加入 `KEYCLOAK_TEST_EMPLOYEE_PASSWORD`、`KEYCLOAK_TEST_ENGINEER_PASSWORD`、`KEYCLOAK_TEST_ADMIN_PASSWORD`（審查列為必須修）：權限設定禁止讀取 `.env.*`，須由使用者補上
- 驗證金鑰取不到時（Keycloak 停止），帶 Token 的請求回 500、Spring 預設錯誤格式：不是 Token 的問題，9.3 也沒有對應錯誤碼；log 有一行 `ERROR`
- `engineer_id` 不可重複無法由 Keycloak 強制，只檢查正整數格式，由管理員確保（README 已註明）。角色權限會依賴此值
- 含分號、編碼換行等網址由 404 變 400（Spring Security 預設防護），log 仍記一行
- 服務不檢查 `aud`／`azp`：同一 realm 任何 client 的 access token 都接受
- realm 未開啟暴力破解防護（8080 已限本機）

**未決事項：**
- 使用者在 `.env` 補上三個測試帳號密碼（缺少時 `docker compose` 指令會直接報錯）後，執行 `docker compose up -d --build`，再驗上述尚未實測項目；realm 一旦匯入，改 `.env` 密碼不會生效
- 下一個任務：至少兩種角色權限區隔（含 403 與「誰能轉出狀態」）；目前任何通過驗證的帳號都能呼叫現有 API
- 準備階段兩個 Jev `【人工】` 項目待使用者處理
- 其餘維持 #17 的狀態（重要層在 Docker 內仍未實測）

---

## 2026-12-01（二）討論記錄 #17

**本次完成（/dispatch）：log 分層保存與查詢（ticket-service、kb-service）**
- 以 Logback 寫兩層檔案：一般（所有 log，30 天，預設 500 MB）、重要（`ERROR` 與 401、403，180 天，預設 200 MB）；401、403 以 SLF4J Marker 判斷，不比對訊息文字
- 兩服務各掛一個 log Volume，並固定寫到以服務名命名的子目錄；`LOG_DIR` 空白視同未設定
- 清理器與 rolling policy 為自訂（大小上限含使用中的檔案、每次掃描全部舊檔）；啟動、輪替與每小時清理，閒置服務的使用中檔案過期也會清除
- 新增查詢指令 `scripts/find-log.ps1`，用法寫入 README
- 審查兩輪，皆無必須修；建議項目已修正。最後一次小修（空白 `LOG_DIR` 測試與 README 一句話）沒有再審查
- 以 JDK 21 執行 `mvn -q clean test` 通過：ticket-service 318 項、kb-service 62 項
- Docker 實測（第二輪修正後）：寫檔、查詢、重建容器後仍查得到、服務停止時可查。收尾時兩服務健康檢查皆 `UP`

**已知限制，保留：**
- 清理以整個檔案為單位：紀錄可能比保留天數多留不到一天，過期的使用中檔案最多多留約一小時；超過大小上限時一次刪除最舊的整個檔案，總量可能短暫超出上限；服務停止期間不清理
- 清除過期使用中檔案後若重新開檔失敗，該層要重啟服務才恢復寫檔（console 不受影響）；發生條件罕見，不處理
- 自訂 rolling policy 與清除邏輯依賴 Logback 1.5.11 的內部行為（`lengthCounter`、`streamWriteLock`、`openFile`、特定警告訊息），升級 Spring Boot 或 Logback 時須重看
- 查詢指令只查 Docker Volume，需要 Docker 執行中且服務映像檔存在

**未決事項：**
- 重要層在 Docker 內尚未實測（目前沒有驗證層，無法從外部觸發 401、403 或 500），只有 JVM 測試驗證；Keycloak 整合時用實際的 401 驗一次
- `.env.example` 未讀取也未修改（權限設定禁止讀取）：大小上限的兩個選填變數 `LOG_GENERAL_MAX_SIZE`、`LOG_IMPORTANT_MAX_SIZE` 是否列入，待使用者決定
- 開發用的兩個 log Volume 根目錄可能留有第一版驗證產生的 `general.log`、`important.log`，新版不會讀取或清理
- 第 1 週任務已全部完成，下一個是第 2 週的 Keycloak 整合
- 其餘維持 #16 的狀態

---

## 2026-12-01（二）討論記錄 #16

**本次完成（/dispatch）：完整錯誤 log（ticket-service、kb-service）**
- 每個 400 以上回應記一行：方法、路徑、狀態、錯誤碼、原因；4xx 為 `WARN`、5xx 為 `ERROR`。500 附例外類型與堆疊
- 單一寫入點為 engine 層的 `ErrorLogValve`，不經 `@RestControllerAdvice` 的回應也會記到
- 堆疊保留類別、行號與 cause 鏈；例外訊息只寫實作 `SafeLogMessage` 的本系統例外，`SQLException` 另附 SQLState 與 errorCode
- 關閉或調高層級的 logger（避免寫出框架例外原文或重複記錄）：DispatcherServlet 的 Tomcat wrapper logger、Hibernate `SqlExceptionHelper` 關閉；`DefaultHandlerExceptionResolver` 調為 `error`；Coyote `Http11Processor`、Tomcat `Parameters`、`http.parser.Cookie` 調為 `warn`
- 審查發現並修正：`Accept` 不接受 JSON 時，`/error` 的二次例外蓋掉原始例外，原因與 500 堆疊記錯。另在回應已送出後的 5xx 紀錄加註
- 修正後以 JDK 21 執行 `mvn -q clean test` 通過：ticket-service 295 項、kb-service 39 項。修正後沒有再做一次獨立審查
- 沒有做 docker 健康檢查，沒有用 MySQL 實測

**審查建議，本次保留（不屬本任務或尚未實測）：**
- 帶 `Accept: text/xml` 的業務錯誤（例如找不到工單的轉移請求）回 500 空內容而非 404，並多一行框架的 `Failure in @ExceptionHandler` WARN。推斷是原本就有的行為，未在改動前的版本實測；建議另開小任務
- 仍可能寫出框架例外原文的路徑：Hikari `ProxyConnection`（H2 鎖逾時時實測會寫出例外訊息與參數化 SQL，未看到欄位值）、交易 rollback 失敗、Tomcat 在 `/error` 處理失敗時的紀錄（後兩者本次審查未觸發）。審查未發現實際洩漏敏感值，但 4.2 的要求涵蓋任何 log，尚未處理
- `SqlExceptionHelper` 關閉後，資料庫造成的錯誤看不出是哪個欄位或約束；之後的排程、RabbitMQ 消費端也會受影響
- 回應已送出（200）後的框架例外可能沒有任何 log；目前沒有串流端點
- 兩服務各有一份相同的錯誤 log 類別（沒有共用模組），修改時須兩邊同步
- `BusinessException`、`TicketDataInconsistencyException` 因 `SafeLogMessage` 依賴 `web` 套件，暫不調整

**未決事項：**
- 401、403 只用測試 filter 模擬，Keycloak 整合時再實測
- 本機預設的 JDK 25 重新編譯 ticket-service 時 Lombok 不執行、編譯失敗（既有問題），本次測試改用 JDK 21
- 實作過程誤在專案外產生空檔 `Desktop\adv.py`，依規定未刪除，待使用者處理
- log 寫檔與查詢是下一個任務；堆疊只有首行帶 request id，查詢指令須擷取整段
- 其餘維持 #15 的狀態

---

## 2026-11-30（一）討論記錄 #15

**本次完成（只改文件，沒有改程式）：依實際查錯需求改寫日誌要求，取代 #14 的版本**
- 使用者的需求：發生錯誤時只憑 request id 就能回頭查到並看懂，不需要知道時間或發生什麼事
- #14 只記錯誤碼與 HTTP 狀態，達不到這個需求；另外 log 只在容器輸出中，容器重建後查不到
- `architecture.md` 4.2：400 以上回應都記方法、路徑、狀態、錯誤碼、原因；分一般（30 天）、重要（180 天）兩層寫入 Docker Volume；提供查詢指令
- 分層依固定規則，不用分數或 Jev 判斷（結果可預測，也不必把 log 送到外部服務）
- 保留天數是依作品集規模的建議，使用者同意；大小上限預設值（一般 500 MB、重要 200 MB）是寫規格時補上的，可調整
- `progress.md`：原小任務換成「完整錯誤 log」「log 分層保存與查詢」兩項

**未決事項：**
- 框架與 Hibernate 自己寫的 log 可能含輸入值（例如測試中資料庫的欄位過長錯誤會印出該值），實作時需檢查是否符合敏感資料規定
- 401、403 的紀錄在 Keycloak 整合時才能實測；大量 401、403 是否占滿重要檔案需再觀察
- 其餘維持 #13 的狀態

---

## 2026-11-30（一）討論記錄 #14

**本次完成（只改文件，沒有改程式）：新增錯誤回應的日誌要求**
- 起因：檢查 request id 時發現，預期內的錯誤（例如找不到工單、驗證失敗）錯誤處理程式不寫 log，用回應中的 request id 可能查不到紀錄
- `architecture.md` 4.2：每個 9.3 格式的錯誤回應寫一行 `WARN`，只含錯誤碼與 HTTP 狀態
- `progress.md`：排入第 1 週（目前階段）的小任務，下次 `/dispatch` 可直接執行

**檢查結果（本機容器）：**
- ticket-service 的 405、415 請求，框架寫出的 WARN 帶有請求的 id
- 實測的 404、JSON 格式錯誤的 400，回應 header 帶 id，但沒有寫 log
- kb-service 只實測路徑不存在的 404，沒有寫 log，因此沒有在容器上看到它印出 id

**未決事項：**
- 框架預設處理的錯誤（路徑不存在、405、415、500）不在新要求內
- 401、403 的 log 在 Keycloak 整合時實作
- 其餘維持 #13 的狀態

---

## 2026-11-30（一）討論記錄 #13

**本次完成（只改文件，沒有改程式）：定案角色權限、新增 Jev 工單打分**
- 角色：`EMPLOYEE`、`ENGINEER`、`ADMIN`（兼主管），每個帳號一個角色；第三方登入首次只給 `EMPLOYEE`。權限對照見 `architecture.md` 4.1
- 開單人不限角色都能關閉自己已 Resolved 的單
- `tickets` 新增 `requester_id`；`assignee_id` 維持 `BIGINT`，以 Token 的 `engineer_id` 對應
- 自動分派完成前，API 仍禁止 Open → Assigned（回 403）。手動操作無法把新工單派出去，權限只能用已指派的資料驗證
- 新增 401 `UNAUTHORIZED`、403 `FORBIDDEN`；操作者記 Token 的 `preferred_username`
- Jev 打分：難度、緊急、影響三項，各 5 級。只供顯示與清單排序，不影響優先級、SLA、分派與通知；只有 `ENGINEER`、`ADMIN` 看得到
- 討論過分類能否改由 Jev 做：維持分類用 Spring AI（Structured Output 是課程要求，RAG 與 Function Calling 也仍需要它）

**依據與限制：**
- Jev `Score` 題型支援 2～10 級，來自網路搜尋結果摘要，沒有逐頁核對官方文件，也沒有實際呼叫 API

**未決事項：**
- Jev 打分的準確率與回應格式需實測
- 5.2 與 6.3 對 Jev 是否重新選組的描述不一致，Jev 整合前須定案
- 主管介入的通知方式、低信心（6.3 的人工複核佇列）由誰處理，Jev 整合時再定
- Keycloak 任務需處理：既有工單的 `requester_id` 補值（含本機資料庫與 `data.sql`）、工程師帳號的 `engineer_id` 設定
- 同時違反狀態機與權限時，回 409 還是 403 尚未定義
- 打分增加 AI 整合階段（11/30–12/6）的工作量，目前第 2 週待辦尚未完成
- `progress.md` 的「目前階段」標記仍在第 1 週，待使用者決定是否移動

---

## 2026-11-30（一）討論記錄 #12

**本次完成（以 `/dispatch` 流程：implementer → tester → reviewer）：主流程第 1 週「狀態轉移加樂觀鎖（`@Version`）」**
- `@Version` 欄位原本就存在，本次補上併發衝突的回應與測試
- 派工前與使用者定案：併發衝突回 409 `CONCURRENT_MODIFICATION`，使用者同意寫入 `architecture.md` 9.3 與修訂紀錄
- `ApiExceptionHandler` 只處理 `OptimisticLockingFailureException`、`PessimisticLockingFailureException`（含鎖逾時與 deadlock）；回應為固定訊息，不做自動重試。約束違反、停表資料錯誤等不受影響
- 新增 `TicketTransitionConcurrencyTest`（在 H2 上固定交錯順序，比對工單、轉移歷程、停表歷程確認失敗方整筆回滾）、`ConcurrencyExceptionMappingTest`（以合成的 `SQLException` 驗證 MySQL 錯誤碼的例外對映）
- 審查結論通過，沒有必須修正的項目。依建議修改註解（`transition` 的 Javadoc、併發測試的說明）

**查明 #11 留下的問題：**
- Pending → Resolved 一次轉移 `version` 加 2，其他合法轉移加 1；併發衝突可能在停表查詢觸發 auto flush 時就拋出，不影響衝突判定。以上只在 H2 驗證
- implementer 在本機 MySQL 8.0.46 以 SQL 手動實測（用暫存庫 `zz_lock_probe`，測完已移除，未操作 `ticket_db`）：兩個交易都先插入有外鍵的子表、再更新父表時，一方得到 deadlock（1213）。因此正式環境的併發轉移可能以 deadlock 呈現，兩種情況都回 409

**驗證：**
- JDK 21 執行 `mvn -q clean test`，結束碼 0：278 個測試（ticket-service 261、kb-service 17），0 失敗。註解修改前，併發相關兩個測試類別另外重跑 3 次皆通過。pom 沒有設定覆蓋率工具
- `docker compose up -d --build` 後，8081、8082 健康檢查回傳 `{"status":"UP"}`

**尚未實測：**
- 沒有透過本應用程式對真實 MySQL 做端到端併發測試。deadlock（1213）與鎖逾時（1205）在 Java 端的呈現、方法內 auto flush 時遇到鎖例外的路徑都未驗證
- H2 的鎖逾時若發生在方法內 auto flush，implementer 回報會回 500（推測是 Hikari 把連線標記為 broken，rollback 失敗蓋掉原例外）。推測 MySQL 不會如此，未實測

**審查發現但保留不修：**
- 409 依賴 MySQL 預設的 REPEATABLE READ，專案沒有明確指定隔離層級。若改為 READ COMMITTED，部分併發情況會改丟停表不一致的 `IllegalStateException`（回 500，交易仍回滾，資料不會壞）。目前只寫在 Javadoc，沒有固定隔離層級；換資料庫環境前需處理
- handler 是全域的，訊息寫「工單…本次轉移」。日後新增其他寫入端點（例如臨時停班）時，需限定範圍或改訊息
- 發生併發衝突時 handler 不寫 log，事後較難追查；規格沒有要求
- 併發測試中，部分由 Pending 轉出的案例，停表紀錄相等不一定證明「寫入後回滾」（依 flush 順序推斷）；同一交易回滾的整體結論不受影響

**未決事項：**
- 主流程第 1 週待辦已全部完成，`progress.md` 的「目前階段」標記需由使用者決定是否移到下一階段
- `GET /api/tickets/{id}/pauses`、`/transitions` 的排程，以及休假日與補班日清單、P1 解決時限基準、7 天自動關閉、本機 JDK 版本問題，維持 #11 的狀態

---

## 2026-11-30（一）討論記錄 #11

**本次完成（以 `/dispatch` 流程：implementer → tester → reviewer）：主流程第 1 週「Pending 停表與進出歷程」**
- `TicketTransitionService` 在狀態轉移的同一交易處理停表：
  - 進入 Pending：新增一筆 `pause_histories`，`reason` 取轉移請求的值，`paused_minutes` 不變
  - Pending → Assigned：寫入 `exited_at`，累加該段工作分鐘
  - Pending → Resolved：先寫入 `exited_at`，再依全部停表紀錄重算 `paused_minutes`，最後判定是否逾期
- 派工前與使用者定案：
  - 停表資料不一致時拒絕轉移（丟 `IllegalStateException`、交易回滾），不補建資料、不新增錯誤碼。適用於 Pending 工單沒有未結束紀錄的情況；依同一原則，非 Pending 工單進入 Pending 或 Resolved 時已有未結束紀錄也拒絕
  - `GET /api/tickets/{id}/pauses` 本次不做
- 測試調整：移除 `resolution_ignoresPauseThatHasNotEnded`（它的情境現在屬於資料錯誤，改為驗證會被拒絕；「重算時忽略未結束段」仍由 `SlaCalculatorTest` 覆蓋）；`PENDING → ASSIGNED` 的 `paused_minutes` 預期值依新行為更新
- 審查結論通過，沒有必須修正的項目

**驗證：**
- JDK 21 執行 `mvn -q clean test`，結束碼 0：243 個測試（ticket-service 226、kb-service 17），0 失敗。pom 沒有設定覆蓋率工具
- `docker compose up -d --build` 後，8081、8082 健康檢查回傳 `{"status":"UP"}`
- #10 提到的舊版不完整資料：唯讀查詢本機 MySQL 的 5 張工單，只有 Pending 中的工單 2 有一筆未結束紀錄，沒有不一致資料，不需處理。其他環境若有舊版 API 留下的這類資料，相關轉移會回 500，須人工修正資料
- 停表寫入只在 H2 測過，沒有在真實 MySQL 上實測。資料錯誤回 500 是依現有例外處理推斷，沒有 HTTP 層測試

**審查發現但保留不修：**
- 同一工單有多筆未結束停表紀錄時，丟出的是 `IncorrectResultSizeDataAccessException`，一樣會拒絕並回滾
- Open → Assigned、重開、Resolved → Closed 不檢查殘留的未結束紀錄；之後進入 Pending 或 Resolved 時仍會被擋下
- 停表 `reason` 的 255 字上限只在 API 的 `TransitionRequest` 驗證，直接呼叫 Service 超長時由資料庫拒絕並回滾

**留給下一個任務（樂觀鎖）：**
- 審查推斷（未實測）：Pending → Resolved 查詢停表紀錄時會觸發 auto flush，`version` 可能加 2，併發衝突也可能在這個查詢點就拋出。需在 MySQL 上驗證

**未決事項：**
- `GET /api/tickets/{id}/pauses`、`/transitions`（`architecture.md` 9.1）在 `progress.md` 沒有對應待辦，需決定排入時程
- 休假日與補班日清單、P1 解決時限基準、7 天自動關閉、本機 JDK 版本問題，維持 #10 的狀態

---

## 2026-11-30（一）討論記錄 #10

**本次完成（以 `/dispatch` 流程：implementer → tester → reviewer）：主流程第 1 週「兩個計時器（回應 / 解決）分開計算」**
- 派工前與使用者定案 SLA 工作日曆，寫入 `architecture.md`（使用者同意，獨立 commit `9063db6`）：
  - 1 工作天 = 540 工作分鐘。解決時限一律用工作時間（P1 240、P2 540、P3 2700），P3 回應用工作時間（540），P1、P2 回應用日曆時間（15、60 分鐘）
  - 時區固定 Asia/Taipei，工作時段為週一至五 09:00–18:00，不扣午休
  - 以設定檔維護休假日與補班日清單，不新增資料表或依賴，修改後須重啟。選這個做法是考量時程，日後可升級為資料庫假日表加管理 API
  - 停表分鐘改用工作時間分鐘
  - 逾期在事件發生時用當下的日曆判定，不比對 due time，讓颱風假這類事後補登的日期仍能生效。due time 只用於顯示
- ticket-service 新增 `sla/` 套件，用 `java.time` 手刻 `WorkCalendar`，另有 `SlaPolicy`、`SlaCalculator`、`WorkCalendarProperties`、`SlaConfig`，以及 `config/BusinessTimeZone`
- `TicketTransitionService` 在同一交易寫入 SLA 欄位：
  - 首次 Open → Assigned 寫入 `responded_at` 並判定回應是否逾期
  - 進入 Resolved 時，依已結束的停表紀錄重算 `paused_minutes`，寫入 `resolved_at` 並判定解決是否逾期
  - 重開時清空 `resolved_at`、`resolution_breached`
- 實作決定：
  - 耗時用精確的 Duration 比較，剛好等於時限算達成
  - `paused_minutes` 每段無條件捨去成整數分鐘後加總
- Clock、Service、Entity 回呼取時間都明確使用 Asia/Taipei，不依賴 JVM 預設時區；`createdAt`、`changedAt` 截到微秒。`Ticket.onCreate` 改成只在 `createdAt` 為 null 時補值
- `SlaCalculator.dueTimes` 提供給日後建單時呼叫，目前沒有接到端點
- 審查結論通過，沒有必須修正的項目。依建議修正：
  - 改寫 `pendingToResolved_writesResolutionFields`，不再把停表未實作時的逾期結果寫成正式預期
  - Entity 時間截到微秒

**驗證：**
- JDK 21 執行 `mvn -q clean test`，結束碼 0：224 個測試（ticket-service 207、kb-service 17），0 失敗。pom 沒有設定覆蓋率工具
- `docker compose up -d --build` 後，8081、8082 健康檢查回傳 `{"status":"UP"}`。容器預設時區是 UTC，程式用明確指定的時區
- 成功的 SLA 寫入只在 H2 測過，沒有在真實 MySQL 上實測。審查推論 MySQL `datetime(6)` 和 H2 一樣是微秒精度，未驗證

**留給下一個任務（Pending 停表）：**
- 從 Pending 直接 Resolved 時，最後一段停表的 `exited_at` 還是 NULL，不會被扣除，`resolution_breached` 可能被誤判為逾期並寫入 DB。例如種子資料的工單 2 現在轉成 Resolved，就會發生
- 驗收條件：在 Pending → Resolved、Pending → Assigned 的同一個交易內，先結束停表段，再重算 `paused_minutes`
- 這段期間經 API 轉移產生的資料，以及 #9 之前不完整的資料，需要一併處理

**審查發現但保留不修：**
- 同一天同時是休假日與補班日，或補班日不是週末時，啟動會失敗。3.3 把補班日定義為「落在週末」，但沒寫設定矛盾時怎麼處理。選擇快速失敗，避免悄悄算錯，待使用者確認
- 「轉派」還沒有獨立的操作，「轉派後 `responded_at` 不變」目前用 Pending → Assigned 與重開驗證。日後新增改負責人的操作時，要補測試
- `Ticket.createdAt` 有 setter，日後做建單 API 時，request DTO 不可以綁定 `createdAt`
- `EntityTimestampZoneTest` 會修改 JVM 全域預設時區，日後開平行測試時可能偶發失敗
- 種子資料 `data.sql` 的 due time 是用舊算法寫的，例如工單 3 的回應到期時間。due time 只用於顯示，所以沒有改
- `TicketResponse` 沒有列出 SLA 欄位，API 回應還看不到計時結果

**未決事項：**
- 休假日與補班日清單目前是空的。需要依人事行政總處公告，填入實際日期（如 2027 年行事曆），並由使用者確認（`architecture.md` 第 7 節）
- P1 的 4 小時解決時限依 3.3 用工作時間計算：週五 17:00 開的 P1，到期時間是週一 12:00。若希望 P1 改用日曆時間，需要修改規格
- 7 天自動關閉、本機 JDK 版本問題，維持 #9 的狀態

---

## 2026-11-29（日）討論記錄 #9

**本次完成（以 `/dispatch` 流程：implementer → tester → reviewer）：主流程第 1 週「五狀態機」與「非法轉移擋下，回傳明確錯誤碼」**
- 兩項合併成一次任務，是使用者同意的「一次一個任務」例外
- 派工前定案並寫入 `architecture.md`（使用者授權，獨立 commit `9cca747`）：
  - 重開不重算 SLA，清空 `resolved_at` 與 `resolution_breached`，再次 Resolved 時重新判定
  - 重開期限從最近一次轉為 Resolved 起算 168 小時，剛好 168 小時仍允許
  - 新增 9.3 錯誤回應；Keycloak 整合前 `changed_by` 固定寫 `UNAUTHENTICATED`，「誰能轉出」的檢查延到整合時
- ticket-service 新增轉移規則、`TicketTransitionService`、`PUT /api/tickets/{id}/transition`、DTO 與錯誤處理，狀態變更與歷程寫入在同一交易。未新增依賴或資料表
- 審查結論通過，無必須修正的違規。依建議補上成功回應的 `X-Request-Id` 與 `updatedAt` 斷言

**驗證：**
- JDK 21 執行 `mvn -q clean test` 通過：101 個測試（ticket-service 84、kb-service 17），0 失敗，含 5×5 全部狀態組合與 168 小時邊界。pom 未設定覆蓋率工具
- `docker compose up -d --build` 後，8081、8082 健康檢查回 `{"status":"UP"}`
- 真實 MySQL 只實測被拒絕的請求：非法轉移 409、逾期重開 409、找不到工單 404、缺 `toStatus` 400。成功轉移只在 H2 測過

**留給後續任務：**
- **兩個計時器：** 目前轉移不寫入 `responded_at`、`resolved_at`、breached；重開時清空 `resolved_at` 與 `resolution_breached` 也尚未實作
- **Pending 停表：** 目前不寫 `pause_histories`、不累加 `paused_minutes`。例如工單 2 離開 Pending 後，停表紀錄的 `exited_at` 仍為 NULL
- 上述兩項實作時，須處理這段期間經 API 轉移產生的不完整資料
- **樂觀鎖：** 併發轉移目前沒有專屬錯誤處理。審查推斷（未實測）MySQL 上可能先發生死結，而非樂觀鎖例外：歷程的 INSERT 先執行，工單的 UPDATE 到 commit 才執行。該任務應在 MySQL 上驗證，考慮先 flush 工單 UPDATE 再寫歷程

**審查發現但保留不修：**
- 415、405、500 維持 Spring 預設格式：9.3 未定義這些情況，不自行新增錯誤碼
- Resolved 工單若沒有任何轉為 Resolved 的歷程（資料錯誤），重開會丟 `IllegalStateException`、交易回滾、回 500。規格未定義，待使用者確認
- 欄位錯誤放在 `fieldErrors: {欄位名: 訊息}`，成功回應的 DTO 欄位不含 SLA 欄位與 `suggestedTeam`。兩者是實作時自訂的格式，尚未寫入 `architecture.md`

**未決事項：**
- **7 天自動關閉：** 需要排程，本次未做，`progress.md` 目前沒有對應的待辦項目。完成前，逾期的工單停在 Resolved，不能重開，仍可手動關閉
- 停表分鐘以日曆分鐘或工作時間分鐘換算、工作日曆的實作方式仍未定案（`architecture.md` 第 7 節），開始做計時器與停表前需決定
- 本機 JDK 版本問題未解（見 #8），本次仍在指令內暫時指定 JDK 21

---

## 2026-11-29（日）討論記錄 #8

**本次完成（以 `/dispatch` 流程：implementer → tester → reviewer）：主流程第 1 週「Request ID：ticket-service、kb-service 支援 `X-Request-Id`」**
- 兩個服務各新增 `web/RequestIdValve`、`web/RequestIdConfig`，未新增依賴或 Maven module
  - 用 engine 層的 Tomcat Valve，不用 servlet filter：`Servlet.service()` 的例外 log 與 `/error` dispatch 都在它的範圍內
  - 完全符合 `[A-Za-z0-9_-]{1,64}` 才沿用，否則產生 UUID；不合法的原始值不寫進 log
  - id 寫入回應 header 與 MDC，請求結束後清除；async dispatch 沿用同一個 id
- log 格式 `%5p [%X{requestId:-}]` 放在 `src/main/resources/config/application.yml`：測試的 `application.yml` 不會蓋掉它，測試驗到的就是正式設定
- 審查（無高嚴重度）後的修正：補 `Callable` 的 async 測試（反向驗證在 ticket-service 做過，移除對應邏輯測試會失敗）；log 斷言限定在處理請求的執行緒，避免背景執行緒造成偶發失敗；400 案例加驗 log

**驗證：**
- JDK 21 執行 `mvn -q clean test` 通過：36 個測試（ticket-service 19、kb-service 17），0 失敗。pom 未設定覆蓋率工具
- `docker compose up -d --build` 重建兩個服務：六個容器皆 healthy，8081、8082 健康檢查回 `{"status":"UP"}`
- 兩個服務實測：合法值沿用、不合法值被替換、404 帶 header；超大 header、非法 URI 字元、encoded slash 的 400 回應也帶 `X-Request-Id`
- ticket-service 容器 log：啟動時顯示 `[]`，請求期間顯示 `[check-8081]`

**審查發現但保留不修：**
- Tomcat 解析 header 失敗時（實測超大 header），回應有帶 `X-Request-Id`，但 `Http11Processor` 的 `Error parsing HTTP request header` 在進 Valve 前就寫出，該筆 log 顯示 `[]`。這屬於框架限制
- stack trace 是同一筆 log 事件，只有首行帶 id。目前把 4.2 的「每一行 log」解讀為「每一筆 log 事件」（維持文字格式），待使用者確認
- 自行開的執行緒不繼承 MDC，包含 `Callable`、`StreamingResponseBody`、`@Async`。目前正式程式沒有這些用法，日後引入時須一併傳遞 MDC
- async 只測了 `Callable`，`DeferredResult`、async timeout 與 async 錯誤路徑未測
- 之後若有程式呼叫 `response.reset()`，header 會被清掉；轉送下游回應時若 `addHeader` 同名 header，會出現重複值
- 服務間呼叫與 RabbitMQ 的 id 傳遞尚不適用（功能還不存在）

**未決事項：**
- **本機 JDK：** `JAVA_HOME` 未設定，Maven 用 JDK 25，`mvn -q clean test` 會在 ticket-service testCompile 失敗（找不到 entity 的 getter／setter，推測是 Lombok 的 annotation processor 沒有執行，根因未查）。本次驗證是在指令內暫時指定 JDK 21。需決定固定用 JDK 21／17，或另開任務修改 pom

---

## 2026-11-29（日）討論記錄 #7

**本次完成（以 `/dispatch` 流程：implementer → tester → reviewer）：「準備」階段「Docker Compose 骨架：MySQL、RabbitMQ、Chroma、Keycloak 能一鍵啟動」**
- 規格：使用者把 Keycloak 儲存位置定案為「共用 MySQL 實例，另建 `keycloak_db` 與專屬帳號 `keycloak`，`app` 不授權」。經使用者授權，總管更新 `architecture.md` 第 7 節與修訂紀錄，連同使用者新增的 Keycloak 段落（服務表一列、4.1 節）獨立 commit（`dd02b61`）
- `docker-compose.yml`：
  - 新增 `rabbitmq`：`rabbitmq:4.4.1-management`，固定 `hostname`，`rabbitmq-data` Volume，埠 5672／15672
  - 新增 `chroma`：`chromadb/chroma:1.5.9`，`chroma-data` 掛在 `/data`，埠 8000
  - 新增 `keycloak`：`quay.io/keycloak/keycloak:26.8.2`，`start-dev` 搭配 `KC_DB=mysql`，埠 8080，`depends_on` mysql healthy
  - 三個新容器都釘版號，也都有 healthcheck：
    - 三個映像檔都沒有 curl，Chroma、Keycloak 改用 bash `/dev/tcp`
    - RabbitMQ 要等 node 自己建好 `.erlang.cookie` 才呼叫 CLI。healthcheck 以 root 執行，若搶先建立 cookie 會讓 node 崩潰，已實測重現
  - keycloak 的 `start_period` 設為 600s：首次連真實 MySQL 實測 297 秒才 ready，原本的 180s 會在約 280 秒時被誤判為 unhealthy
- `init-db/01-create-databases.sh`：
  - 建立 `keycloak_db`，字元集 utf8mb4／utf8mb4_unicode_ci，依據 Keycloak 官方文件 https://www.keycloak.org/server/db
  - 建立 `keycloak@'%'`，只授權 keycloak_db
  - 新增 `KEYCLOAK_DB_PASSWORD` 非空檢查
- 新增必填環境變數 `RABBITMQ_PASSWORD`、`KEYCLOAK_ADMIN_PASSWORD`、`KEYCLOAK_DB_PASSWORD`，使用者已自行加入 `.env`。帳號名稱比照 `app` 寫在設定裡：RabbitMQ `app`、Keycloak 管理員 `admin`、DB `keycloak`
- `.env.example`：依使用者要求整份重寫，列出 5 個必填變數，範例值統一為 `user001`。`settings.json` 的 `Read(./.env.*)` 也涵蓋 `.env.example`，AI 讀不到原檔，所以改成整份重寫
- `README.md`：
  - 更新架構表與必填變數表，列出管理介面網址與帳號，補上 Keycloak 首次啟動時間
  - 補上既有 `mysql-data` Volume 需手動補跑 init 腳本的步驟。Git Bash 要加 `MSYS_NO_PATHCONV=1`，否則容器內路徑會被改寫

**驗證：**
- `mvn -q test` 通過：4 個測試，0 失敗；修正後又重跑一輪，結果相同
- 真實環境（沿用既有的 `mysql-data` Volume）：
  - 補跑 init 腳本後執行 `docker compose up -d`，六個容器皆 healthy
  - `curl http://localhost:8081/actuator/health`、`http://localhost:8082/actuator/health` 皆回 `{"status":"UP"}`
  - Keycloak `/realms/master`、Chroma `/api/v2/heartbeat`、RabbitMQ 管理介面皆回 200
- 權限：
  - `app` 只有 ticket_db、kb_db 的權限，查 keycloak_db 會被拒（ERROR 1142）
  - `keycloak` 只有 keycloak_db 的權限
  - Keycloak 建立 101 張表；既有 seed 筆數不變
- 帳密：RabbitMQ 的 `app`、Keycloak 的 `admin` 都實際登入成功。密碼只在容器內展開，沒有輸出
- 持久化：
  - 建立三個標記：RabbitMQ vhost、Chroma collection、Keycloak realm
  - 經過 `docker compose restart` 與 `up -d --force-recreate rabbitmq chroma keycloak`，三個標記都還在，RabbitMQ 的 node 名稱也沒變
  - 測完已刪除標記
- 啟動時間（映像檔已在本機，不是全新 clone）：業務服務 84 秒；Keycloak 首次 297 秒，當時有其他專案的容器佔用大量 CPU

**reviewer：** 兩輪皆通過。第一輪對字元集註解標 UNSURE，理由是它記得的文件版本寫 utf8mb4 不支援。總管查證官方頁面：目前版本對 MySQL/MariaDB 建議 utf8mb4，並列 MySQL 8.4、8.0 為支援版本。註解內容正確，已補上出處。

**保留的問題與理由：**
- reviewer 對 README 的兩項非阻擋建議暫不修改：
  - 建議內容：啟動時間那句可能被讀成「總共 5–10 分鐘」；建議補上 `docker compose ps -a`、`docker compose logs keycloak` 的除錯說明
  - 保留理由：兩段時間以分號分開，總時間仍在 checklist 的 30 分鐘內。精確時間待「Docker Compose 一鍵啟動驗收」以全新 clone 實測，README 在最終交付的 README 任務一併定稿
- 未實測的項目：
  - README 寫的「3 分鐘」下限
  - 用 PowerShell 執行補建指令。Git Bash 加 `MSYS_NO_PATHCONV=1` 的做法，implementer 實測時已實際使用

**未決事項：**
- `docker compose restart` 的啟動順序問題：
  - 現象：`restart` 不會等 mysql healthy，ticket-service、kb-service、keycloak 可能比 mysql 先啟動
  - 這次會自行恢復只是時序剛好；compose 沒有 restart 政策，輸掉競態的容器會停在 Exited
  - 候選做法：加 `restart: on-failure`，或在 README 建議先 `docker compose stop` 再 `docker compose up -d`，待使用者決定
  - 骨架階段就有這個問題，不是這次造成的
- 安全問題，併入 #6 的「3306 對主機所有網卡開放，暫不處理」：
  - 5672、15672、8000、8080 同樣綁在主機所有網卡
  - Chroma 本身沒有驗證
  - `.env.example` 的範例值全是同一組公開的 `user001`，複製後沒改就啟動，所有帳號都會用這組公開密碼
- Keycloak 26 的初始管理員是「暫時管理員」。正式管理員、realm、client、角色、第三方登入都屬於第 2 週的 Keycloak 整合任務
- Chroma 1.5.9 只支援 v2 API，與 Spring AI 的相容性待 AI 整合任務驗證
- reviewer 提醒：`mysql:8.0` 已於 2026-04 停止支援，但 Keycloak 26.8 官方仍列為支援版本；是否升級到 8.4 待決定
- 「準備」階段可自動化的項目已全部完成，只剩兩項【人工】；`progress.md` 的「目前階段」標示要不要往後移，待使用者決定
- 執行過程的副作用：
  - implementer 預演時用 `docker desktop start` 啟動 Docker Desktop，kd80 專案的容器因自動重啟設定一併啟動，沒有動它們
  - keycloak 容器內 `/tmp/kcadm.config` 留有 kcadm 的 token 快取，不含密碼，重建容器後就會消失
- 仍未定（同 #5、#6）：第三方登入二擇一、角色清單、停表分鐘計算基準、重開工單的 SLA 規則

---

## 2026-11-14（六）討論記錄 #6

**本次完成：里程碑一繳交前檢查，補強「全新 clone 後首次啟動」**
- 對照《專題實作作業說明書》里程碑一的四項交付，內容皆已具備；尚缺 push 與 `m1` tag（截止 11/15 23:59）
- 資安檢查：掃描全部 commit 歷史，未發現密碼、API Key、私鑰；`.env` 從未進版控；兩個服務目前沒有 Controller，Actuator 只開放 `health`、`info`
- `docker-compose.yml`：
  - `MYSQL_ROOT_PASSWORD`、`DB_APP_PASSWORD` 改用必填語法 `${VAR:?訊息}`，缺變數或為空時 `docker compose up` 直接報錯（原本只印警告並傳入空字串，會建立出空密碼帳號）
  - mysql 健康檢查由 `-h localhost` 改為 `-h 127.0.0.1` 並加 `start_period: 60s`：首次初始化的臨時伺服器只聽 socket，原寫法可能過早判定 healthy，服務在正式伺服器起來前連線失敗且不會重試
- `init-db/01-create-databases.sh`：執行 mysql 前檢查兩個變數為非空（第二道防線）
- 新增 `.gitattributes`（`*.sh text eol=lf`）：避免 Windows 上 clone 後 init 腳本變成 CRLF，在 MySQL 容器內執行失敗
- `README.md`：快速啟動補上「缺變數會報錯」「密碼只用英數字」兩點提醒
- `.claude/settings.json`：deny 清單加入 `Read(./.env)`、`Read(./.env.*)`（commit `a217623`）

**驗證：**
- `mvn -q test` 通過（4 個測試，0 失敗）
- 既有 Volume：`docker compose up -d --build` 後三個容器 healthy，`curl http://localhost:8081/actuator/health` 與 `http://localhost:8082/actuator/health` 皆回 `{"status":"UP"}`
- 全新空 Volume（以另一個 Compose 專案名稱 `m1fresh` 模擬助教首次啟動）：init 腳本執行成功，三個容器 healthy，兩個健康端點回 `UP`，seed 筆數正確（tickets 5、status_transitions 8、pause_histories 1、articles 5）
- 必填語法：在 `.env` 缺變數的情況下實測，Compose 以 exit 1 停止並顯示中文提示
- 未實測：在另一台 Windows 機器全新 clone 後 `.sh` 是否為 LF（僅以 `git check-attr` 確認屬性已套用）

**保留的問題與理由：**
- 兩個服務共用資料庫帳號 `app`（對 `ticket_db`、`kb_db` 皆有全部權限），資料邊界未由資料庫權限強制。本次曾實作「每個服務一個帳號」並通過 reviewer 的設計審查，但需要更動 `.env` 與 `.env.example`；使用者決定不做，理由是課程作業不需要帳號層級的隔離，里程碑一檢核也不涉及。已全部還原。服務間「不直接讀對方資料庫」目前靠程式自律
- MySQL 3306 對主機所有網卡開放、容器以 root 執行：不影響里程碑一檢核，暫不處理

**例外說明：** 帳號拆分以 implementer → tester → reviewer 流程進行；還原後保留的補強（compose、init 腳本、`.gitattributes`、README）由主 session 直接修改，再交 reviewer 審查。

**未決事項：**
- 【人工】`git push origin main`、打 `m1` tag 並 push（`.claude/settings.json` 禁止 AI 執行 `git push`）
- `architecture.md` 開頭仍寫「狀態：草案（規劃階段，尚未開始實作）、最後更新 2026-11-03」，與修訂紀錄的 v1 定稿不一致，待使用者決定是否修改
- 分派方式採系統自動指派，與題目說明「組長指派或工程師認領，擇一」不同，架構簡報時需說明理由
- repo 內含課程教材 PDF；若 repo 為公開，需確認是否適合公開
- 本機殘留測試用 Volume `m1fresh_mysql-data`（驗證首次啟動時建立），刪除需使用者同意
- 停表分鐘計算基準、重開工單的 SLA 規則仍未定案（同 #5）

---

## 2026-11-11（三）討論記錄 #5

**本次完成（以 `/dispatch` 流程：implementer → tester → reviewer）：**
- `architecture.md` ER 補 SLA 時間戳（`tickets.responded_at`、`resolved_at`），寫明 `paused_minutes` 來源：由 `pause_histories` 在離開 Pending 時累加，Pending 期間不變（commit `d80cf95`）
- `Ticket.java` 新增 `respondedAt`、`resolvedAt`
- `data.sql`：tickets 補兩個新欄位並與狀態轉移時間吻合；工單 #2（PENDING）`paused_minutes` 由 30 改為 0
- 新增 `TicketRelationRepositoryTest`（2 個測試）：驗證工單與狀態轉移歷程、暫停歷程的雙向關聯與排序，含 `exited_at` 為 NULL 的暫停紀錄
- 驗證：tester 回報 `mvn -q test` 全過（共 4 個測試）；reviewer 無問題；`docker compose up -d --build` 後兩個 health 皆 `{"status":"UP"}`；真實 MySQL 上 `ddl-auto` 已補上兩個欄位，工單與轉移／暫停歷程的關聯查詢結果正確
- `progress.md` 勾選骨架階段：「架構決策文件定稿」「核心 Entity 與 Repository」。骨架階段（11/9–11/15）四項至此全部完成

**注意：**
- 既有 MySQL Volume 的 seed 因 `INSERT IGNORE` 不會被覆寫，本機已用 UPDATE 一次性同步 5 筆 seed（內容與 `data.sql` 相同）；新 clone 的環境不受影響
- 測試使用 H2 且關閉 seed，`responded_at`、`resolved_at` 的讀寫僅在真實 MySQL 以查詢驗證，尚無自動化測試，待 Service 階段補

**未決事項：**
- 停表分鐘以日曆分鐘或工作時間分鐘換算尚未決定（已列入 `architecture.md` 第 7 節）
- 重開工單時 `resolved_at` 的處理，待 6.1 重開規則定案
- 「準備」階段的「Docker Compose 骨架」寫 MySQL、RabbitMQ、Chroma、Keycloak，與骨架階段範圍不一致，尚未決定，故未勾選
- `.claude/settings.json` 的修改仍未 commit

---

## 2026-11-11（三）討論記錄 #4

**本次完成（commit `4918b61`）：**
- `README.md`：快速啟動補上 `cp .env.example .env` 與填寫 `MYSQL_ROOT_PASSWORD`、`DB_APP_PASSWORD` 的步驟；修正專案結構段落中 `architecture.md` 的位置（實際在 `docs/`）
- 新增 `.dockerignore`（排除 `.git`、`.env`、`target/`、`docs/`、`.claude/`、文件與 PDF）
- `init-db/01-create-databases.sh` 在 git 中改為可執行（100755）
- 驗證：`mvn -q test` 通過；`docker compose up -d --build` 成功；`curl http://localhost:8081/actuator/health`（ticket-service）與 `curl http://localhost:8082/actuator/health`（kb-service）皆回 `{"status":"UP"}`
- 持久化實測：插入標記資料（`tickets.id = 9999`）後執行 `docker compose restart`，重啟後標記仍在、筆數不變，確認資料由 `mysql-data` Volume 保存（非 `data.sql` 重灌）；測完已刪除標記，兩個服務重啟後 health 皆 `UP`
- 過程處理：本機 3306 被非本專案的容器 `verify-clone-mysql-1` 佔用，經使用者同意後已停止（未刪除）；先前失敗的 `up` 留下網路不完整的舊容器（服務連不到 `mysql`），以 `docker compose up -d --force-recreate` 重建，未動 Volume
- `reviewer` 審查：無阻擋性問題；README 專案結構錯誤已修正

**例外說明：** 本次未以 `/dispatch` 啟動，由主 session 直接修改，`reviewer` 為事後補派。往後任務一律走 `/dispatch`。

**未決事項：**
- ER（`architecture.md` 第 8 節）尚缺 SLA 時間戳，且 `paused_minutes` 的來源未寫明；建議規則：每段暫停的 `exited_at` 寫入時，累加 `exited_at − entered_at`（分鐘），待使用者確認
- seed 工單 #2 資料不一致：狀態 PENDING 且 `paused_minutes = 30`，但對應 `pause_histories` 未結束（`exited_at = NULL`）；待上一項決定後修正
- 尚無 repository 測試驗證工單與轉移歷程的關聯（屬骨架階段，待使用者決定是否現在做）
- 根目錄重複文件已於 #3 移除，無需再處理
- `progress.md` 未勾選：「Docker Compose 骨架」寫 MySQL、RabbitMQ、Chroma、Keycloak，但骨架階段只要求服務與 DB，兩者範圍不一致，待使用者決定
- `.claude/settings.json` 的修改（#3 遺留）仍未 commit

---

## 2026-11-11（三）討論記錄 #3

**本次完成：**
- 建立 AI 派工模式：新增 `/dispatch` 指令（`.claude/commands/dispatch.md`）與 `implementer` agent，搭配既有 `tester`、`reviewer`
- 移除根目錄重複的 `architecture.md`、`checklist.md`、`progress.md`、`log.md`（與 `docs/` 內容相同），以 `docs/` 為唯一版本
- `progress.md`：勾選「建立 GitHub repo」，將 API Key 註冊與 Jev 測試標為【人工】
- `CLAUDE.md`：補上健康檢查指令，並註明 `/dispatch` 收尾更新 progress／log 視為已授權
- 新增 `派工模式使用說明.md`

**未決事項：**
- `.claude/settings.json` 的權限調整被自動模式安全檢查擋下，需使用者手動套用
- 本次為工具設定，未經 reviewer subagent 審查（agent 需重開 session 才會載入）

---

## 2026-11-03（三）討論記錄 #2

**定位調整：** 這份專案不再以「課程作業、需要老師審核」的角度處理，改以「可交付的實際專案 / 作品集」角度規劃。架構與邏輯要經得起之後跟別人介紹與被追問，不依賴外部審查節點。Jev 是確定要用的技術選型，不是待確認的加分項目。

**本次完成：**
- 重寫架構決策文件，移除「需跟老師確認」的措辭，改為直接決策並記錄理由
- 新增「邏輯盲點與容易出錯的地方」章節，涵蓋：
  - SLA 計時：停表歷程表設計、工作日曆邊界情況、重開工單的 SLA 規則（目前仍未定案）
  - 狀態機：併發轉移需要樂觀鎖、非法轉移需在 Service 層驗證
  - AI 整合：Jev confidence 不等於正確、回傳結果需型別檢查、Structured Output 與 Jev 的分工若沒切開會重工、AI 逾時不能卡住主流程
  - CQRS / 異步：事件亂序到達、消費失敗訊息的去向（死信佇列）
- 補上 Jev API 的具體 request/response JSON 結構草稿，供之後實作參考
- 更新檢查清單與進度表，拿掉教師審核相關項目

**目前未定案、需要在實作前決定的事：**
- 重開工單（Resolved → Assigned，7 天內）是否重算 SLA
- RabbitMQ 消費失敗的具體處理策略（死信佇列 vs 重試上限）
- 工作日曆計算要手刻邏輯還是用現成套件

**下一步：** 架構文件可以交給實作階段（例如 Claude Code）直接讀取開始建置骨架。

---

## 2026-11-03（三）討論記錄 #1

**討論內容：**
- 確認選題：智慧 IT 服務工單系統
- 部署方式決策：Docker Compose
- 分派方式決策：系統自動指派
- 說明主管儀表板的用途：SLA 達成率、工程師負載、逾期清單，採 CQRS 查詢端設計
- 研究 Jev（TypeSafe AI 的 System One 決策模型）：
  - 三種題型：是非題（noul）、單選題（choice，最多 255 選項）、打分題（score，最多 11 級）
  - API：`POST https://api.typesafe.ai/v1/systemone`，Bearer token 認證，不帶 token 可匿名存取
  - 有 Spring AI Community 整合專案（`typesafe-spring-ai`），也有純 Java HTTP Client 的實作文章
  - 計畫用途：工單分派決策，與 Spring AI 的 Structured Output（TicketTriage 分類）分工
- 建立四份文件：架構決策文件、驗收檢查清單、進度表、本討論紀錄檔

---
