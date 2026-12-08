package com.smartticket.dashboard.dto;

/**
 * 單一工程師的未結案工單數（architecture.md 9.5）。只計 ASSIGNED、PENDING。
 *
 * @param assigneeId    工程師 ID（engineer_id）
 * @param assignedCount 狀態為 ASSIGNED 的工單數
 * @param pendingCount  狀態為 PENDING 的工單數
 * @param total         未結案工單總數（assignedCount + pendingCount）
 */
public record EngineerLoad(Long assigneeId, long assignedCount, long pendingCount, long total) {

    public static EngineerLoad of(Long assigneeId, long assignedCount, long pendingCount) {
        return new EngineerLoad(assigneeId, assignedCount, pendingCount, assignedCount + pendingCount);
    }
}
