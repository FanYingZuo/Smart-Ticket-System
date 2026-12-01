package com.smartticket.ticket.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 臨時停班登記請求（architecture.md 9.1）。刻意不提供操作者欄位（9.3）。
 * 時間以字串接收再驗證，格式錯誤才能回報欄位層級錯誤；endsAt 須晚於 startsAt 由 Service 判斷。
 */
public record WorkClosureRequest(
        @NotNull(message = "必填")
        @IsoLocalDateTime
        String startsAt,

        @NotNull(message = "必填")
        @IsoLocalDateTime
        String endsAt,

        // (?U) 讓全形空白等 Unicode 空白字元也視為空白；上限對應 work_closures.reason 的欄位長度
        @NotNull(message = "必填")
        @Pattern(regexp = "(?Us).*\\S.*", message = "不可空白")
        @Size(max = 255, message = "長度不可超過 255 個字元")
        String reason) {
}
