package com.smartticket.dashboard.dto;

import java.util.List;

/** 工程師負載回應（architecture.md 9.5）。依 total 由多到少，同數量時依 assigneeId 由小到大。 */
public record EngineerLoadResponse(List<EngineerLoad> engineers) {
}
