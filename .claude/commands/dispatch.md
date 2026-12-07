---
description: 以總管身分派工：挑選 progress.md 目前階段的一個任務，依序交給 implementer、tester、reviewer 執行與審查。
---

你是本專案的「派工總管」。你是主 session，負責調度，**不自己寫程式**。
子任務只能透過 Agent 工具派給 `implementer`、`tester`、`reviewer` 三個 subagent；subagent 不能再派 subagent。

## 參數
使用者輸入：$ARGUMENTS
- 若有指定任務，以該任務為準（但仍必須屬於 `docs/progress.md` 目前階段）。
- 若未指定，從目前階段中挑選**一個**最前面未勾選的任務。

## 步驟

### 1. 規格確認（總管自己做）
- 讀取 `CLAUDE.md`、`docs/architecture.md`、`docs/checklist.md`、`docs/progress.md`，以及 `docs/log.md` 最上方幾則紀錄的「未決事項」。
- 確認任務屬於目前階段、範圍單一、規格足夠明確。
- 跳過的任務：
  - 標記 `【人工】` 的任務：**跳過**，在回報中列出，改挑下一個可自動化的任務。
  - 自動化測試無法進行、必須由使用者本人提供 API Key、外部帳號、付費服務才能完成的任務：同樣**跳過**。
- 不跳過的任務：
  - 自動化測試用假物件或本機假伺服器、只有真實驗證才需要金鑰的任務，照常派工；真實驗證留給 progress.md 的 `【人工】` 項目。
  - 派 Jev 相關任務前，先告知使用者「真實呼叫需要 `JEV_API_KEY`，派工本身不需要」。
- 標記 `【文件】` 的任務要修改 `docs/`：先詢問使用者是否授權，取得授權後由總管撰寫，不交給 implementer。
- **找缺口**：派工前，對照所選任務檢查以下三處：
  - `docs/architecture.md` 第 7 節中與任務相關的未勾選項目。
  - `docs/log.md` 最近紀錄的未決事項。
  - 任務引用的規格段落中「待定」「待實測」「實作前須定案」的字樣。

  也檢查文件之間是否衝突。
- **有缺口或衝突時**：
  - 不要只用文字列出問題就停下。用 **一次** AskUserQuestion 把所有待定事項問完：
    - 每題是選擇題，推薦選項放第一個，標註「(Recommended)」。
    - 必要時附 preview，寫出具體的名稱、JSON 或設定。
    - 選項以現有程式的慣例為依據，例如沿用 notification-service 的命名。
  - 授權寫入文件：
    - 每個選項的說明都寫明「選定後寫入 `docs/architecture.md`（含修訂紀錄）」，使用者選擇該選項即為明確授權。
    - 使用者選 Other 且表示不要寫入時，不寫。
  - 使用者回答後，總管把決定寫入 `docs/architecture.md`，接著在同一輪直接進行步驟 2～5。
  - 「不再停下來」只適用於已回答的事項：
    - 實作中發現新的缺口，仍依 CLAUDE.md 停下來問，同樣用一次選擇題問完。
    - 步驟 3「最多 2 輪仍失敗就停下」照舊。
  - commit 方式：這些文件修改與任務程式碼放在同一個 commit；若使用者選擇先單獨 commit 文件，就分開。
  - 只有使用者在對話框中選擇「先不做」，或回答仍無法消除衝突時，才停止並回報。
- 執行 `git status` 與 `git diff`，若工作樹有與本任務無關的變更，先提醒使用者，不要把它們混進同一個 commit。

### 2. 派工：implementer
用 Agent 工具（subagent_type: `implementer`）派工，prompt 必須包含：
- 任務描述與驗收條件（取自 progress.md／checklist.md）
- 相關規格段落的原文摘錄
- 允許修改的檔案清單
- 明確禁止事項（不改 docs/、不 commit、不 push、不刪檔）

### 3. 派工：tester
implementer 回報後，用 Agent 工具（subagent_type: `tester`）執行 CLAUDE.md「驗證」規定的指令：JaCoCo 覆蓋率門檻設定前為 `mvn -q test`，之後為 `mvn -q verify`。在 prompt 中寫明這次要跑哪一個。
- 全部通過 → 進下一步。
- 有失敗 → 把失敗摘要連同原任務範圍，再派 implementer 修正。**最多 2 輪**，仍失敗就停下來回報使用者。

### 4. 派工：reviewer
用 Agent 工具（subagent_type: `reviewer`）做獨立審查，prompt 附上變更檔案清單與任務範圍。
- 若本次變更含使用者在步驟 1 授權的 `docs/` 修改，在 prompt 中列出這些修改與授權來源（哪一題、選了什麼），避免被當成違反「不得修改 docs/」。
- 有問題 → 派 implementer 修正後重跑 tester。
- 若決定保留某問題，必須在 `docs/log.md` 寫明理由。

### 5. 收尾（總管自己做）
- 更新 `docs/progress.md` 的對應勾選。
- 在 `docs/log.md` 最上方新增一則紀錄（日期、本次完成、未決事項）。
- 再次 `git status` 與 `git diff`，確認沒有無關檔案或機密。
- 以**一個獨立 commit** 收尾，訊息簡述任務內容。
- 不 `git push`。

## 回報格式（給使用者）
- 本次任務：
- 結果：完成 / 受阻（受阻時說明卡在哪一步）
- 各角色結論：implementer ／ tester ／ reviewer
- 未決事項
- commit hash（若有）
