package com.smartticket.aiassist.jev;

import static com.smartticket.aiassist.jev.JevQuestion.DIFFICULTY;
import static com.smartticket.aiassist.jev.JevQuestion.IMPACT;
import static com.smartticket.aiassist.jev.JevQuestion.NEEDS_ESCALATION;
import static com.smartticket.aiassist.jev.JevQuestion.SECURITY_INCIDENT;
import static com.smartticket.aiassist.jev.JevQuestion.URGENCY;

import com.smartticket.aiassist.logging.LogMarkers;
import java.math.BigDecimal;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 工單的 Jev 判斷業務規則（architecture.md 5.2、5.3、6.3）：
 * <ul>
 *   <li>未設定 {@code JEV_API_KEY}：不呼叫 Jev，五項都是 {@code NOT_CONFIGURED}。</li>
 *   <li>呼叫一次 Jev 取得五題；逾時、非 2xx、連線錯誤或其他例外：五項都是該失敗類型。不重試，不用規則推算。</li>
 *   <li>每個失敗的題目記一筆降級事件（WARN 加重要標記，只含工單 id、事件 id、題目與失敗類型）。</li>
 *   <li>noul 以門檻（{@code ai.jev.threshold}）換算為 true／false；分數直接採用轉換類別給的值。</li>
 * </ul>
 * 本方法不丟例外：Jev 失敗不算訊息消費失敗，結果照常送出含 null 的內容。
 */
@Service
public class JevAssessmentService {

    private static final Logger LOG = LoggerFactory.getLogger(JevAssessmentService.class);

    private final JevProperties properties;
    private final JevClient client;
    private final JevConverter converter;

    public JevAssessmentService(JevProperties properties, JevClient client, JevConverter converter) {
        this.properties = properties;
        this.client = client;
        this.converter = converter;
    }

    public JevAssessment assess(TicketCreatedMessage ticket) {
        JevAnswers answers = askJev(ticket);
        logDegradations(ticket, answers);
        BigDecimal threshold = BigDecimal.valueOf(properties.threshold());
        return new JevAssessment(
                flag(answers, NEEDS_ESCALATION, threshold),
                flag(answers, SECURITY_INCIDENT, threshold),
                answers.value(DIFFICULTY),
                answers.value(URGENCY),
                answers.value(IMPACT));
    }

    private JevAnswers askJev(TicketCreatedMessage ticket) {
        if (!properties.apiKeyConfigured()) {
            return JevAnswers.allFailed(JevFailureType.NOT_CONFIGURED);
        }
        try {
            Map<String, Object> request = converter.toRequest(properties.model(), ticket.title(),
                    ticket.description(), ticket.priority(), ticket.category());
            return converter.parse(client.call(request));
        } catch (JevCallException ex) {
            return JevAnswers.allFailed(ex.failureType());
        } catch (RuntimeException ex) {
            // 任何非預期例外都視為呼叫失敗：Jev 失敗不應讓訊息進入重試或死信
            return JevAnswers.allFailed(JevFailureType.CALL_ERROR);
        }
    }

    /** 降級事件：只記工單 id、事件 id、題目與失敗類型，不記標題、描述與 Jev 回傳原文（architecture.md 4.2）。 */
    private static void logDegradations(TicketCreatedMessage ticket, JevAnswers answers) {
        for (Map.Entry<JevQuestion, JevFailureType> failure : answers.failures().entrySet()) {
            LOG.warn(LogMarkers.IMPORTANT, "Jev 降級：ticketId={} eventId={} 題目={} 失敗類型={}",
                    ticket.ticketId(), ticket.eventId(), failure.getKey().wireName(), failure.getValue());
        }
    }

    /** 機率 ≥ 門檻為 true；未判斷（null）維持 null。 */
    private static Boolean flag(JevAnswers answers, JevQuestion question, BigDecimal threshold) {
        BigDecimal probability = answers.value(question);
        return probability == null ? null : probability.compareTo(threshold) >= 0;
    }
}
