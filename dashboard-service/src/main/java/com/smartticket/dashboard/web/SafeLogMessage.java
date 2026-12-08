package com.smartticket.dashboard.web;

/**
 * 標記「訊息可以寫入 log」的例外（architecture.md 4.2）。
 *
 * <p>只能加在本系統自己丟出、訊息由本系統組出且不含使用者輸入值與敏感資料的例外上。
 * 沒有此標記的例外（包含框架、第三方與 JDK 例外），錯誤紀錄只寫類型與堆疊，不寫訊息原文。
 */
public interface SafeLogMessage {
}
