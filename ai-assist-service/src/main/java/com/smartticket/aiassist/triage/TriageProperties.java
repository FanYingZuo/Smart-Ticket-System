package com.smartticket.aiassist.triage;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 分類設定：逾時、工時上限，以及 category／組別白名單（對應 ticket-service 設定檔）。 */
@ConfigurationProperties(prefix = "ai.triage")
public record TriageProperties(
        Duration timeout,
        Double maxEstimatedHours,
        List<String> categories,
        List<String> teams) {

    public TriageProperties {
        timeout = timeout == null ? Duration.ofSeconds(10) : timeout;
        maxEstimatedHours = maxEstimatedHours == null ? 200.0 : maxEstimatedHours;
        categories = categories == null ? List.of() : List.copyOf(categories);
        teams = teams == null ? List.of() : List.copyOf(teams);
    }
}
