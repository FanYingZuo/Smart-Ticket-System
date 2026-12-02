package com.smartticket.aiassist.triage;

import com.fasterxml.jackson.annotation.JsonClassDescription;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;

/**
 * AI 分類結果（Structured Output）。欄位說明會被 BeanOutputConverter 寫進 JSON Schema 給模型參考。
 * 使用 Jackson 的描述註解（Spring AI 的 JSON Schema 產生器所認得的 @Description 等價物）。
 * estimatedHours 用 Double 以便偵測模型漏填（null）。
 */
@JsonClassDescription("IT 服務工單的分類結果")
public record TicketTriage(
        @JsonPropertyDescription("工單類別，必須是提示中列出的可選類別之一") String category,
        @JsonPropertyDescription("優先級，只能是 P1、P2、P3 其中之一（P1 最緊急）") String priority,
        @JsonPropertyDescription("建議處理組別，必須是提示中列出的可選組別之一") String suggestedTeam,
        @JsonPropertyDescription("預估處理工時（小時），必須為正數") Double estimatedHours) {
}
