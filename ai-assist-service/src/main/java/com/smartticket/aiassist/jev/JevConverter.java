package com.smartticket.aiassist.jev;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Jev 格式的唯一集中處：組請求（architecture.md 5.2「Request 結構」）與解析回應（「Response 結構」）。
 * 格式有變動時只需修改本類別、{@link JevQuestion} 與 architecture.md 5.2。
 * 有兩組用途：(b) 工單的五題（{@link #toRequest}、{@link #parse}），與 (c) 問答把關的 {@code answerable} 一題
 * （{@link #toAnswerableRequest}、{@link #parseAnswerable}，architecture.md 5.4）。
 * {@code answerable} 刻意不放進 {@link JevQuestion}：該列舉代表 (b) 同一個請求的五題，
 * 加進去會讓 (b) 的請求與失敗項目多出一題。
 * <p>
 * 解析規則（architecture.md 5.2、5.3、6.3）：
 * <ul>
 *   <li>不直接 cast。題目缺漏或為 null → {@code MISSING}；不是 JSON 物件的值 → {@code TYPE_MISMATCH}。</li>
 *   <li>noul：必須是 JSON 數字，範圍 0～1（含端點），原值保留。</li>
 *   <li>score：必須是 JSON 數字，Jev 由 0 起算，原值範圍 0～4（含端點）；先檢查原值範圍，
 *       通過後加 1 換算為 1～5，再以 HALF_UP 取兩位小數（2026-12-10 定案）。</li>
 *   <li>回應若帶 {@code type}，必須與題型一致，否則 {@code TYPE_MISMATCH}；未帶則不檢查。</li>
 *   <li>回應不是合法 JSON 物件，或 {@code answers} 存在但不是物件 → 五題都是 {@code INVALID_RESPONSE}；
 *       {@code answers} 缺漏或為 null → 五題都是 {@code MISSING}。</li>
 * </ul>
 */
@Component
public class JevConverter {

    private static final BigDecimal NOUL_MIN = BigDecimal.ZERO;
    private static final BigDecimal NOUL_MAX = BigDecimal.ONE;
    /** Jev 回傳的 score 原值範圍：由 0 起算，五級為 0～4。 */
    private static final BigDecimal SCORE_MIN = BigDecimal.ZERO;
    private static final BigDecimal SCORE_MAX = BigDecimal.valueOf(4);
    /** 加在 Jev 原值上，換算為本系統的 1～5。 */
    private static final BigDecimal SCORE_OFFSET = BigDecimal.ONE;
    private static final int SCORE_SCALE = 2;
    /** 小於此值的原值四捨五入兩位後為 0。 */
    private static final BigDecimal SCORE_ROUNDS_TO_ZERO_BELOW = new BigDecimal("0.005");

    /** 問答把關的題目代碼（architecture.md 5.4），也是降級事件記錄的題目名稱。 */
    public static final String ANSWERABLE = "answerable";
    /** 題目文字取自 architecture.md 5.4；Jev 看得到 state 中的問題與檢索結果。 */
    static final String ANSWERABLE_INSTRUCTIONS = "以下檢索到的內容是否足以回答這個問題";
    /** state 中每筆檢索結果的內容字數上限（architecture.md 5.4，2026-12-07 定案）。 */
    static final int MAX_EVIDENCE_CONTENT_CHARS = 500;

    private final ObjectReader reader;

    public JevConverter(ObjectMapper objectMapper) {
        // 小數以 BigDecimal 讀入，保留原值供範圍檢查，不經過 double 誤差
        this.reader = objectMapper.reader()
                .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    /**
     * 組出 Jev 請求。描述與其他欄位缺漏時送 null；只有 score 題帶 {@code criteria} 陣列。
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
            if (question.valueType() == JevQuestion.JevValueType.SCORE) {
                spec.put("criteria", question.criteria());
            }
            questions.put(question.wireName(), spec);
        }

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("model", model);
        request.put("state", state);
        request.put("questions", questions);
        return request;
    }

    /**
     * 組出問答把關（Jev (c)）的請求（architecture.md 5.4，格式同 5.2）：只有 {@code answerable} 一題，
     * 題型 {@code noul}。{@code state} 帶使用者問題與全部檢索結果，每筆的 {@code content} 最多
     * {@value #MAX_EVIDENCE_CONTENT_CHARS} 字（以 Unicode 字元計，不會切在代理對中間）；title 或 content 為 null
     * 時送空字串。實測後若欄位命名不同，只改這個方法與 {@link #parseAnswerable}。
     * <p>
     * {@code state} 欄位命名：{@code question}、{@code results}
     * （每筆 {@code sourceType}、{@code sourceId}、{@code title}、{@code content}）。
     * 規格未定，實測後調整（architecture.md 5.4 只定義 state 帶「使用者問題與檢索結果（文章 id、標題、內容片段）」）。
     */
    public Map<String, Object> toAnswerableRequest(String model, String question, List<JevEvidence> evidences) {
        List<Map<String, Object>> results = new ArrayList<>(evidences.size());
        for (JevEvidence evidence : evidences) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("sourceType", evidence.sourceType());
            item.put("sourceId", evidence.sourceId());
            item.put("title", evidence.title() == null ? "" : evidence.title());
            item.put("content", truncate(evidence.content()));
            results.add(item);
        }
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("question", question);
        state.put("results", results);

        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("type", JevQuestion.JevValueType.NOUL.wireName());
        spec.put("instructions", ANSWERABLE_INSTRUCTIONS);
        Map<String, Object> questions = new LinkedHashMap<>();
        questions.put(ANSWERABLE, spec);

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("model", model);
        request.put("state", state);
        request.put("questions", questions);
        return request;
    }

    /** 內容最多 {@value #MAX_EVIDENCE_CONTENT_CHARS} 個 Unicode 字元（code point）；null 視為空字串。 */
    private static String truncate(String content) {
        if (content == null) {
            return "";
        }
        if (content.codePointCount(0, content.length()) <= MAX_EVIDENCE_CONTENT_CHARS) {
            return content;
        }
        return content.substring(0, content.offsetByCodePoints(0, MAX_EVIDENCE_CONTENT_CHARS));
    }

    /**
     * 解析 Jev 回應的原始內容。不會丟例外：無法解析的內容以 {@code INVALID_RESPONSE} 表示。
     */
    public JevAnswers parse(byte[] body) {
        Root root = readRoot(body);
        if (root.failure() != null) {
            return JevAnswers.allFailed(root.failure());
        }
        JsonNode answers = root.answers();
        Map<JevQuestion, BigDecimal> values = new EnumMap<>(JevQuestion.class);
        Map<JevQuestion, JevFailureType> failures = new EnumMap<>(JevQuestion.class);
        for (JevQuestion question : JevQuestion.values()) {
            Read read = readAnswer(answers, question.wireName(), question.valueType());
            if (read.failure() == null) {
                values.put(question, read.value());
            } else {
                failures.put(question, read.failure());
            }
        }
        return new JevAnswers(values, failures);
    }

    /**
     * 解析問答把關的回應，只讀 {@code answers.answerable.noul}，規則與 (b) 的 noul 完全相同
     * （0～1 含端點；缺漏、型別不符、超出範圍、整份回應不合法各有對應的失敗類型）。不會丟例外。
     */
    public JevAnswerableResult parseAnswerable(byte[] body) {
        Root root = readRoot(body);
        if (root.failure() != null) {
            return JevAnswerableResult.failed(root.failure());
        }
        Read read = readAnswer(root.answers(), ANSWERABLE, JevQuestion.JevValueType.NOUL);
        return read.failure() == null
                ? JevAnswerableResult.ok(read.value())
                : JevAnswerableResult.failed(read.failure());
    }

    /** 讀出回應的 {@code answers}；整份回應不合法時帶失敗類型。{@code answers} 缺漏或為 null 時回傳 null 的 answers。 */
    private Root readRoot(byte[] body) {
        JsonNode root;
        try {
            root = reader.readTree(body);
        } catch (IOException ex) {
            // 不帶原始例外：Jackson 的訊息會引用部分回應原文
            return Root.failed(JevFailureType.INVALID_RESPONSE);
        }
        if (root == null || !root.isObject()) {
            return Root.failed(JevFailureType.INVALID_RESPONSE);
        }
        JsonNode answers = root.get("answers");
        if (answers != null && !answers.isNull() && !answers.isObject()) {
            // answers 存在但不是物件：整份回應不合法，不是逐題缺漏
            return Root.failed(JevFailureType.INVALID_RESPONSE);
        }
        return new Root(answers, null);
    }

    private static Read readAnswer(JsonNode answers, String wireName, JevQuestion.JevValueType valueType) {
        JsonNode answer = answers == null ? null : answers.get(wireName);
        if (answer == null || answer.isNull()) {
            return Read.failed(JevFailureType.MISSING);
        }
        if (!answer.isObject()) {
            return Read.failed(JevFailureType.TYPE_MISMATCH);
        }
        JsonNode declaredType = answer.get("type");
        if (declaredType != null && !declaredType.isNull()
                && !(declaredType.isTextual() && declaredType.textValue().equals(valueType.wireName()))) {
            return Read.failed(JevFailureType.TYPE_MISMATCH);
        }
        JsonNode value = answer.get(valueType.wireName());
        if (value == null || value.isNull()) {
            return Read.failed(JevFailureType.MISSING);
        }
        if (!value.isNumber()) {
            return Read.failed(JevFailureType.TYPE_MISMATCH);
        }
        BigDecimal number = value.decimalValue();
        return switch (valueType) {
            case NOUL -> number.compareTo(NOUL_MIN) < 0 || number.compareTo(NOUL_MAX) > 0
                    ? Read.failed(JevFailureType.OUT_OF_RANGE)
                    : Read.ok(number);
            case SCORE -> number.compareTo(SCORE_MIN) < 0 || number.compareTo(SCORE_MAX) > 0
                    ? Read.failed(JevFailureType.OUT_OF_RANGE)
                    : Read.ok(toTicketScore(number));
        };
    }

    /**
     * 已通過範圍檢查的 Jev 原值（0～4）換算為 1.00～5.00。偏移量是整數，先捨入再加 1 與先加後捨入結果相同；
     * 先捨入是為了避免 {@code 1e-999999999} 這類極端指數在相加時展開成巨大的位數。
     */
    private static BigDecimal toTicketScore(BigDecimal raw) {
        BigDecimal rounded = raw.compareTo(SCORE_ROUNDS_TO_ZERO_BELOW) < 0
                ? BigDecimal.ZERO.setScale(SCORE_SCALE)
                : raw.setScale(SCORE_SCALE, RoundingMode.HALF_UP);
        return rounded.add(SCORE_OFFSET);
    }

    /** 回應的 answers 節點（缺漏或 null 時為 null）；整份回應不合法時 failure 不為 null。 */
    private record Root(JsonNode answers, JevFailureType failure) {

        static Root failed(JevFailureType failure) {
            return new Root(null, failure);
        }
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
