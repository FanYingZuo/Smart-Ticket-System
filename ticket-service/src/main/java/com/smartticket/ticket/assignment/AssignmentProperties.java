package com.smartticket.ticket.assignment;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 規則式自動分派的設定（architecture.md 3.4），設定於 classpath:/config/application.yml。
 * 只在啟動時綁定，修改後須重啟 ticket-service 才生效；不使用資料表，也不呼叫 Keycloak。
 *
 * @param defaultTeam   預設組別：category 為 null 或不在對應表時使用；可為空（見 AutoAssignmentService）
 * @param teams         組別名稱 → 工程師名單（engineer_id，正整數）
 * @param categoryTeams category → 組別名稱的對應表
 */
@ConfigurationProperties(prefix = "ticket.assignment")
public record AssignmentProperties(
        String defaultTeam,
        Map<String, List<Long>> teams,
        Map<String, String> categoryTeams) {

    public AssignmentProperties {
        defaultTeam = defaultTeam == null || defaultTeam.isBlank() ? null : defaultTeam.trim();
        teams = teams == null ? Map.of() : copyTeams(teams);
        categoryTeams = categoryTeams == null ? Map.of() : Map.copyOf(categoryTeams);
    }

    private static Map<String, List<Long>> copyTeams(Map<String, List<Long>> source) {
        java.util.HashMap<String, List<Long>> copy = new java.util.HashMap<>();
        source.forEach((team, ids) -> copy.put(team, ids == null ? List.of()
                : ids.stream().filter(Objects::nonNull).filter(id -> id > 0).distinct().sorted().toList()));
        return Map.copyOf(copy);
    }
}
