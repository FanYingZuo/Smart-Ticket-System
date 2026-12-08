package com.smartticket.dashboard.repository;

/** 依優先級彙總的 SLA 計數（查詢投影，欄位別名見 TicketSlaViewRepository）。 */
public interface SlaCountRow {

    String getPriority();

    Long getResponseTotal();

    Long getResponseMet();

    Long getResolutionTotal();

    Long getResolutionMet();
}
