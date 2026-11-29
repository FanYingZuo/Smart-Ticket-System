package com.smartticket.ticket.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 狀態轉移請求。刻意不提供操作者欄位（architecture.md 9.3）。
 *
 * <p>toStatus 以字串接收再驗證：未知的值能回報欄位層級錯誤，
 * 也避免 Jackson 預設把數字當成 enum 序號接受。
 */
public record TransitionRequest(
        @NotNull(message = "必填")
        @Pattern(regexp = "OPEN|ASSIGNED|PENDING|RESOLVED|CLOSED",
                message = "必須是 OPEN、ASSIGNED、PENDING、RESOLVED、CLOSED 其中之一")
        String toStatus,

        // 上限對應 status_transitions.reason 的欄位長度
        @Size(max = 255, message = "長度不可超過 255 個字元")
        String reason) {
}
