package com.smartticket.ticket.service;

import java.util.Arrays;
import java.util.Optional;

/** 工單清單可排序的欄位（architecture.md 9.1）。 */
public enum TicketSortField {

    CREATED_AT("createdAt", false),
    UPDATED_AT("updatedAt", false),
    PRIORITY("priority", false),
    DIFFICULTY_SCORE("difficultyScore", true),
    URGENCY_SCORE("urgencyScore", true),
    IMPACT_SCORE("impactScore", true);

    private final String property;
    private final boolean jevScore;

    TicketSortField(String property, boolean jevScore) {
        this.property = property;
        this.jevScore = jevScore;
    }

    /** 查詢參數與實體共用的欄位名稱。 */
    public String property() {
        return property;
    }

    /** Jev 分數：限 ENGINEER、ADMIN 排序，且沒有分數（NULL）的一律排最後。 */
    public boolean isJevScore() {
        return jevScore;
    }

    public static Optional<TicketSortField> fromProperty(String property) {
        return Arrays.stream(values()).filter(field -> field.property.equals(property)).findFirst();
    }
}
