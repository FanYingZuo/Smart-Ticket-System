package com.smartticket.kb.dto;

/**
 * 搜尋請求（architecture.md 9.2）。驗證刻意不用 Bean Validation 註解：必須先檢查權限，
 * 再依去頭尾空白後的內容驗證，見 KbSearchService。
 *
 * @param query 必填，去頭尾空白後 1–1000 字
 * @param topK 選填，預設 4，範圍 1–10
 */
public record KbSearchRequest(String query, Integer topK) {
}
