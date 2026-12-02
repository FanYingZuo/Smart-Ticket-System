package com.smartticket.ticket.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 建單請求（architecture.md 9.1）。只有這四個欄位；requester_id、status、created_at、assignee 等
 * 一律由伺服器決定，這裡刻意不宣告。請求內多出的未知欄位沿用專案慣例：被忽略，不會綁到任何地方。
 *
 * <p>priority 以字串接收再驗證：未知的值能回報欄位層級錯誤，也避免 Jackson 把數字當成 enum 序號。
 */
public record CreateTicketRequest(
        // 上限對應 tickets.title 的欄位長度
        @NotBlank(message = "必填")
        @Size(max = 255, message = "長度不可超過 255 個字元")
        String title,

        @Size(max = 5000, message = "長度不可超過 5000 個字元")
        String description,

        @NotNull(message = "必填")
        @Pattern(regexp = "P1|P2|P3", message = "必須是 P1、P2、P3 其中之一")
        String priority,

        @Size(max = 255, message = "長度不可超過 255 個字元")
        String category) {
}
