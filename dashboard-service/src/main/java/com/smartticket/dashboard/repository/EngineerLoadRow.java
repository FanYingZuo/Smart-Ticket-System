package com.smartticket.dashboard.repository;

/** 依工程師彙總的未結案工單數（查詢投影，欄位別名見 TicketSlaViewRepository）。 */
public interface EngineerLoadRow {

    Long getAssigneeId();

    Long getAssignedCount();

    Long getPendingCount();
}
