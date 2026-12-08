-- 種子資料只在 articles 表為空時插入：刪除的種子文章在重啟後不會復活（architecture.md 5.1「種子資料」）。
-- 種子文章的向量由啟動補索引寫入向量庫。
INSERT INTO articles (id, title, content, category, created_at, updated_at)
SELECT v.id, v.title, v.content, v.category, v.created_at, v.updated_at
FROM (
    SELECT 1 AS id, 'VPN 連線問題排查指南' AS title,
           '步驟 1：確認 VPN 客戶端版本是否為最新版本\n步驟 2：檢查本機網路連線狀態（能否開啟外部網站）\n步驟 3：嘗試切換 VPN 伺服器節點\n步驟 4：清除 VPN 客戶端快取並重新連線\n步驟 5：若仍無法連線，提供錯誤截圖給 IT 團隊' AS content,
           'network' AS category, '2026-10-01 10:00:00' AS created_at, '2026-10-15 14:00:00' AS updated_at
    UNION ALL
    SELECT 2, '印表機常見問題與解法',
           '問題 1：無法列印 — 確認印表機電源與網路連線，重新安裝驅動程式\n問題 2：列印品質差 — 執行列印頭清潔程序\n問題 3：卡紙 — 依面板指示取出卡紙，避免用力拉扯',
           'hardware', '2026-10-05 09:00:00', '2026-10-20 11:00:00'
    UNION ALL
    SELECT 3, 'Office 365 安裝標準程序',
           '1. 開啟瀏覽器前往 portal.office.com\n2. 使用企業帳號登入\n3. 點選右上角「安裝 Office」\n4. 執行下載的安裝程式\n5. 安裝完成後開啟 Word 並登入啟用授權',
           'software', '2026-10-10 08:00:00', '2026-10-10 08:00:00'
    UNION ALL
    SELECT 4, 'Email 收發異常排查 SOP',
           '步驟 1：確認 Outlook 右下角連線狀態是否為「已連線」\n步驟 2：檢查垃圾郵件匣是否有誤判\n步驟 3：嘗試使用 OWA（Outlook Web App）收信\n步驟 4：若 OWA 也無法收信，聯繫 IT 檢查 MX Record 與郵件伺服器狀態',
           'network', '2026-10-12 13:00:00', '2026-11-01 09:00:00'
    UNION ALL
    SELECT 5, '新進員工 IT 環境設定清單',
           '1. 領取筆電與周邊配件（滑鼠、螢幕、轉接頭）\n2. 設定 Windows Hello 指紋或臉部辨識登入\n3. 安裝必要軟體（Office 365、Teams、VPN 客戶端）\n4. 設定 VPN 連線\n5. 加入部門 Teams 群組與共用信箱',
           'onboarding', '2026-10-15 10:00:00', '2026-10-28 16:00:00'
) AS v
WHERE NOT EXISTS (SELECT 1 FROM articles);

ALTER TABLE articles AUTO_INCREMENT = 100;
