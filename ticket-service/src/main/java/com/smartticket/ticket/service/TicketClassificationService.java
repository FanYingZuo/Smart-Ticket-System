package com.smartticket.ticket.service;

import com.smartticket.ticket.assignment.AssignmentProperties;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.triage.TriageCallException;
import com.smartticket.ticket.triage.TriageClient;
import com.smartticket.ticket.triage.TriageFailure;
import com.smartticket.ticket.triage.TriageProperties;
import com.smartticket.ticket.triage.TriageResponse;
import com.smartticket.ticket.web.RequestIdValve;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.Optional;

/**
 * 建單時的 AI 分類（architecture.md 5.1「工單分類接入建單」）：呼叫 ai-assist-service 並再檢查一次結果。
 * 任何失敗都只回傳空值並記一行 log（只記失敗類型），不丟例外：建單不因分類失敗而失敗。
 * 呼叫外部服務，須在資料庫交易之外使用（6.5）。
 */
@Service
@RequiredArgsConstructor
public class TicketClassificationService {

    /** 對應 tickets.category 的欄位長度。 */
    private static final int CATEGORY_MAX_LENGTH = 255;

    private static final Logger LOG = LoggerFactory.getLogger(TicketClassificationService.class);

    private final TriageProperties properties;
    private final TriageClient client;
    private final AssignmentProperties assignmentProperties;

    /** @return AI 分類結果；停用或分類失敗時為空，由呼叫端採用請求的值 */
    public Optional<TicketClassification> classify(String title, String description) {
        if (!properties.enabled()) {
            return Optional.empty();
        }
        try {
            TriageResponse response = client.classify(title, description, MDC.get(RequestIdValve.MDC_KEY));
            Priority priority = Arrays.stream(Priority.values())
                    .filter(value -> value.name().equals(response.priority()))
                    .findFirst()
                    .orElse(null);
            String category = response.category();
            if (priority == null || category == null || category.isBlank()
                    || category.length() > CATEGORY_MAX_LENGTH) {
                return failed(TriageFailure.INVALID_RESPONSE);
            }
            String team = response.suggestedTeam();
            if (team != null && !assignmentProperties.teams().containsKey(team)) {
                team = null;
            }
            return Optional.of(new TicketClassification(priority, category, team));
        } catch (TriageCallException e) {
            return failed(e.failure());
        } catch (RuntimeException e) {
            return failed(TriageFailure.UNEXPECTED_ERROR);
        }
    }

    private Optional<TicketClassification> failed(TriageFailure failure) {
        String message = "AI 分類失敗，改用建單請求的值：type={}";
        if (failure.isConfigurationError()) {
            LOG.error(message, failure);
        } else {
            LOG.warn(message, failure);
        }
        return Optional.empty();
    }
}
