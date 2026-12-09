package com.smartticket.aiassist.jev;

import com.smartticket.aiassist.logging.LogMarkers;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 問答把關（Jev (c)，architecture.md 5.4）：請 Jev 判斷檢索結果是否足以回答使用者的問題。
 * <ul>
 *   <li>未設定 {@code JEV_API_KEY}：不呼叫 Jev，失敗類型 {@code NOT_CONFIGURED}。</li>
 *   <li>同步呼叫一次 Jev，逾時 {@code ai.jev.ask-timeout}；逾時、非 2xx、連線錯誤、回應不合法、題目缺漏、
 *       型別不符、超出範圍或其他例外，都是失敗。不重試，不用規則推算。</li>
 *   <li>成功：{@code answerable} ≥ 門檻（{@code ai.jev.threshold}，與 (b) 共用，含等號）為
 *       {@link Verdict#ANSWERABLE}，否則 {@link Verdict#NOT_ANSWERABLE}。</li>
 *   <li>失敗：回 {@link Verdict#UNAVAILABLE}，並記一筆降級事件（WARN 加重要標記，只含題目與失敗類型；
 *       request id 由 MDC 帶入）。呼叫端據此退回相關度門檻。</li>
 * </ul>
 * 本方法不丟例外：Jev 失敗不得讓問答失敗。log 不記問題、檢索內容、Jev 回傳原文與金鑰。
 */
@Service
public class JevAnswerabilityService {

    private static final Logger LOG = LoggerFactory.getLogger(JevAnswerabilityService.class);

    /** 判斷結果。 */
    public enum Verdict {
        /** 足以回答（answerable ≥ 門檻） */
        ANSWERABLE,
        /** 不足以回答（answerable < 門檻） */
        NOT_ANSWERABLE,
        /** Jev 無法使用（已記降級事件），呼叫端應退回相關度門檻 */
        UNAVAILABLE
    }

    private final JevProperties properties;
    private final JevClient client;
    private final JevConverter converter;

    public JevAnswerabilityService(JevProperties properties, JevClient client, JevConverter converter) {
        this.properties = properties;
        this.client = client;
        this.converter = converter;
    }

    /**
     * @param question  使用者問題
     * @param evidences 全部檢索結果（Top-K），呼叫端須已確認不是空的
     */
    public Verdict judge(String question, List<JevEvidence> evidences) {
        JevAnswerableResult result = askJev(question, evidences);
        if (result.failure() != null) {
            LOG.warn(LogMarkers.IMPORTANT, "Jev 降級（問答）：題目={} 失敗類型={}",
                    JevConverter.ANSWERABLE, result.failure());
            return Verdict.UNAVAILABLE;
        }
        BigDecimal threshold = BigDecimal.valueOf(properties.threshold());
        return result.probability().compareTo(threshold) >= 0 ? Verdict.ANSWERABLE : Verdict.NOT_ANSWERABLE;
    }

    private JevAnswerableResult askJev(String question, List<JevEvidence> evidences) {
        if (!properties.apiKeyConfigured()) {
            return JevAnswerableResult.failed(JevFailureType.NOT_CONFIGURED);
        }
        try {
            Map<String, Object> request = converter.toAnswerableRequest(properties.model(), question, evidences);
            return converter.parseAnswerable(client.call(request, properties.askTimeout()));
        } catch (JevCallException ex) {
            return JevAnswerableResult.failed(ex.failureType());
        } catch (RuntimeException ex) {
            // 任何非預期例外都視為呼叫失敗；例外訊息可能含請求內容，不寫入 log
            return JevAnswerableResult.failed(JevFailureType.CALL_ERROR);
        }
    }
}
