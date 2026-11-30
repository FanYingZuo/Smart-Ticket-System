package com.smartticket.ticket.sla;

import java.time.LocalDateTime;

/** 建單時依當時日曆算出的預估到期時間，只用於顯示，不作為逾期判定依據（architecture.md 8.1）。 */
public record SlaDueTimes(LocalDateTime responseDueAt, LocalDateTime resolutionDueAt) {
}
