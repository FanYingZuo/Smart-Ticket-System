package com.smartticket.aiassist.jev;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Jev 格式的唯一集中處：組請求（architecture.md 5.2「Request 結構」）與解析回應（「Response 結構」）。
 * 實測後只需修改本類別與 architecture.md 5.2（2026-12-07 定案）。
 * <p>
 * 解析規則（architecture.md 5.2、5.3、6.3）：
 * <ul>
 *   <li>不直接 cast。題目缺漏或為 null → {@code MISSING}；不是 JSON 物件的值 → {@code TYPE_MISMATCH}。</li>
 *   <li>noul：必須是 JSON 數字，範圍 0～1（含端點），原值保留。</li>
 *   <li>score：必須是 JSON 數字，範圍 1～5（含端點）；先檢查原值範圍，通過後以 HALF_UP 換算為兩位小數，不做刻度換算（2026-12-09 定案）。</li>
 *   <li>回應若帶 {@code type}，必須與題型一致，否則 {@code TYPE_MISMATCH}；未帶則不檢查。</li>
 *   <li>回應不是合法 JSON 物件，或 {@code answers} 存在但不是物件 → 五題都是 {@code INVALID_RESPONSE}；
 *       {@code answers} 缺漏或為 null → 五題都是 {@code MISSING}。</li>
 * </ul>
 */
@Component
public class JevConverter {

    private static final BigDecimal NOUL_MIN = BigDecimal.ZERO;
    private static final BigDecimal NOUL_MAX = BigDecimal.ONE;
    private static final BigDecimal SCORE_MIN = BigDecimal.ONE;
    private static final BigDecimal SCORE_MAX = BigDecimal.valueOf(5);
    private static final int SCORE_SCALE = 2;

    private final ObjectReader reader;

    public JevConverter(ObjectMapper objectMapper) {
        // 小數以 BigDecimal 讀入，保留原值供範圍檢查，不經過 double 誤差
        this.reader = objectMapper.reader()
                .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    /**
     * 組出 Jev 請求。描述與其他欄位缺漏時送 null。
     */
    public Map<String, Object> toRequest(String model, String title, String description, String priority,
                                         String category) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("title", title);
        state.put("description", description);
        state.put("priority", priority);
        state.put("category", category);

        Map<String, Object> questions = new LinkedHashMap<>();
        for (JevQuestion question : JevQuestion.values()) {
            Map<String, Object> spec = new LinkedHashMap<>();
            spec.put("type", question.valueType().wireName());
            spec.put("instructions", question.instructions());
            questions.put(question.wireName(), spec);
        }

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("model", model);
        request.put("state", state);
        request.put("questions", questions);
        return request;
    }

    /**
     * 解析 Jev 回應的原始內容。不會丟例外：無法解析的內容以 {@code INVALID_RESPONSE} 表示。
     */
    public JevAnswers parse(byte[] body) {
        JsonNode root;
        try {
            root = reader.readTree(body);
        } catch (IOException ex) {
            // 不帶原始例外：Jackson 的訊息會引用部分回應原文
            return JevAnswers.allFailed(JevFailureType.INVALID_RESPONSE);
        }
        if (root == null || !root.isObject()) {
            return JevAnswers.allFailed(JevFailureType.INVALID_RESPONSE);
        }
        JsonNode answers = root.get("answers");
        if (answers != null && !answers.isNull() && !answers.isObject()) {
            // answers 存在但不是物件：整份回應不合法，不是逐題缺漏
            return JevAnswers.allFailed(JevFailureType.INVALID_RESPONSE);
        }
        Map<JevQuestion, BigDecimal> values = new EnumMap<>(JevQuestion.class);
        Map<JevQuestion, JevFailureType> failures = new EnumMap<>(JevQuestion.class);
        for (JevQuestion question : JevQuestion.values()) {
            Read read = readAnswer(answers, question);
            if (read.failure() == null) {
                values.put(question, read.value());
            } else {
                failures.put(question, read.failure());
            }
        }
        return new JevAnswers(values, failures);
    }

    private static Read readAnswer(JsonNode answers, JevQuestion question) {
        JsonNode answer = answers == null ? null : answers.get(question.wireName());
        if (answer == null || answer.isNull()) {
            return Read.failed(JevFailureType.MISSING);
        }
        if (!answer.isObject()) {
            return Read.failed(JevFailureType.TYPE_MISMATCH);
        }
        JsonNode declaredType = answer.get("type");
        if (declaredType != null && !declaredType.isNull()
                && !(declaredType.isTextual() && declaredType.textValue().equals(question.valueType().wireName()))) {
            return Read.failed(JevFailureType.TYPE_MISMATCH);
        }
        JsonNode value = answer.get(question.valueType().wireName());
        if (value == null || value.isNull()) {
            return Read.failed(JevFailureType.MISSING);
        }
        if (!value.isNumber()) {
            return Read.failed(JevFailureType.TYPE_MISMATCH);
        }
        BigDecimal number = value.decimalValue();
        return switch (question.valueType()) {
            case NOUL -> number.compareTo(NOUL_MIN) < 0 || number.compareTo(NOUL_MAX) > 0
                    ? Read.failed(JevFailureType.OUT_OF_RANGE)
                    : Read.ok(number);
            case SCORE -> number.compareTo(SCORE_MIN) < 0 || number.compareTo(SCORE_MAX) > 0
                    ? Read.failed(JevFailureType.OUT_OF_RANGE)
                    : Read.ok(number.setScale(SCORE_SCALE, RoundingMode.HALF_UP));
        };
    }

    /** 單一題目的解析結果：成功時 failure 為 null。 */
    private record Read(BigDecimal value, JevFailureType failure) {

        static Read ok(BigDecimal value) {
            return new Read(value, null);
        }

        static Read failed(JevFailureType failure) {
            return new Read(null, failure);
        }
    }
}
