package com.smartticket.kb.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 文章新增與更新的請求（architecture.md 9.2）；更新為整筆取代，兩者共用。
 * id、時間欄位一律由伺服器決定，這裡刻意不宣告；請求內多出的未知欄位沿用專案慣例：被忽略。
 */
public record ArticleRequest(
        // (?U) 讓全形空白等 Unicode 空白字元也視為空白；上限對應 articles.title 的欄位長度
        @NotNull(message = "必填")
        @Pattern(regexp = "(?Us).*\\S.*", message = "不可空白")
        @Size(max = 255, message = "長度不可超過 255 個字元")
        String title,

        // 上限在 articles.content（TEXT，65535 bytes）可容納的範圍內
        @NotNull(message = "必填")
        @Pattern(regexp = "(?Us).*\\S.*", message = "不可空白")
        @Size(max = 20000, message = "長度不可超過 20000 個字元")
        String content,

        @Size(max = 255, message = "長度不可超過 255 個字元")
        String category) {
}
