package com.smartticket.ticket.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 轉派請求。只指定組別，工程師由系統挑選；不提供操作者欄位（architecture.md 9.3）。 */
public record AssignRequest(
        @NotBlank(message = "必填")
        @Size(max = 255, message = "長度不可超過 255 個字元")
        String team,

        @Size(max = 255, message = "長度不可超過 255 個字元")
        String reason) {
}
