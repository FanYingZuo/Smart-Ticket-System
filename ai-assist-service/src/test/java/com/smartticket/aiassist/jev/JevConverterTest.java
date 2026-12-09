package com.smartticket.aiassist.jev;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 組請求與解析回應（architecture.md 5.2、6.3）：型別與範圍檢查、HALF_UP、缺漏與無法解析的回應。 */
class JevConverterTest {

    private final JevConverter converter = new JevConverter(new ObjectMapper());

    private static byte[] json(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** 五題都正常的回應；覆寫單一題目時用 {@code overrides}（題目代碼 → 整段 JSON 物件）。 */
    private static String answers(Map<String, String> overrides) {
        Map<String, String> defaults = Map.of(
                "needs_escalation", "{\"type\":\"noul\",\"noul\":0.12}",
                "security_incident", "{\"type\":\"noul\",\"noul\":0.81}",
                "difficulty", "{\"type\":\"score\",\"score\":2}",
                "urgency", "{\"type\":\"score\",\"score\":3}",
                "impact", "{\"type\":\"score\",\"score\":1}");
        StringBuilder sb = new StringBuilder("{\"answers\":{");
        boolean first = true;
        for (String key : defaults.keySet()) {
            String value = overrides.getOrDefault(key, defaults.get(key));
            if (value == null) {
                continue;
            }
            if (!first) {
                sb.append(',');
            }
            sb.append('"').append(key).append("\":").append(value);
            first = false;
        }
        return sb.append("},\"usage\":{\"input_tokens\":260}}").toString();
    }

    @Test
    void toRequest_hasModelStateAndFiveQuestionsWithTypes() {
        Map<String, Object> request = converter.toRequest("jev-latest", "標題", "描述", "P2", "NETWORK");

        assertThat(request).containsEntry("model", "jev-latest");
        assertThat(request.get("state")).isEqualTo(Map.of(
                "title", "標題", "description", "描述", "priority", "P2", "category", "NETWORK"));
        @SuppressWarnings("unchecked")
        Map<String, Map<String, Object>> questions = (Map<String, Map<String, Object>>) request.get("questions");
        assertThat(questions.keySet()).containsExactly(
                "needs_escalation", "security_incident", "difficulty", "urgency", "impact");
        assertThat(questions.get("needs_escalation")).containsEntry("type", "noul");
        assertThat(questions.get("security_incident")).containsEntry("type", "noul");
        assertThat(questions.get("difficulty")).containsEntry("type", "score");
        assertThat(questions.get("urgency")).containsEntry("type", "score");
        assertThat(questions.get("impact")).containsEntry("type", "score");
    }

    /** 兩題例外標記的說明沿用 architecture.md 5.2「Request 結構」。 */
    @Test
    void toRequest_noulQuestionsCarryInstructionsFromSpecification() {
        Map<String, Map<String, Object>> questions = questionsOf(
                converter.toRequest("jev-latest", "標題", "描述", "P2", "NETWORK"));

        assertThat(questions.get("needs_escalation")).containsEntry("instructions", "是否需要主管立即介入");
        assertThat(questions.get("security_incident"))
                .containsEntry("instructions", "是否疑似資安事件（帳號遭盜用、釣魚、惡意程式等）");
    }

    /** 分數題的 instructions 只寫主題；architecture.md 5.3 的五級說明依序放在 criteria 陣列。 */
    @Test
    void toRequest_scoreQuestionsCarryTheFiveLevelsOfSection53AsCriteria() {
        Map<String, Map<String, Object>> questions = questionsOf(
                converter.toRequest("jev-latest", "標題", "描述", "P2", "NETWORK"));

        assertThat(questions.get("difficulty")).containsEntry("instructions", "處理難度").containsEntry("criteria",
                List.of("照標準步驟即可完成", "需要簡單排查", "需要分析多個可能原因", "需要跨系統或跨組合作",
                        "原因不明或需要外部廠商支援"));
        assertThat(questions.get("urgency")).containsEntry("instructions", "緊急程度").containsEntry("criteria",
                List.of("可以之後再處理", "稍有不便，工作可繼續", "部分工作受阻", "重要工作受阻，替代方法有限",
                        "工作完全停擺，不能等"));
        assertThat(questions.get("impact")).containsEntry("instructions", "影響範圍").containsEntry("criteria",
                List.of("只影響一人，有替代方法", "一人的工作受阻", "一個小組受影響", "一個部門受影響",
                        "多個部門或全公司受影響"));
    }

    @Test
    void toRequest_noulQuestionsHaveNoCriteria() {
        Map<String, Map<String, Object>> questions = questionsOf(
                converter.toRequest("jev-latest", "標題", "描述", "P2", "NETWORK"));

        assertThat(questions.get("needs_escalation")).doesNotContainKey("criteria");
        assertThat(questions.get("security_incident")).doesNotContainKey("criteria");
    }

    /** 請求序列化後是 JSON，五題都帶 type 與 instructions，欄位名稱與 5.2 相同。 */
    @Test
    void toRequest_serializesToTheShapeOfSection52() throws Exception {
        ObjectMapper mapper = new ObjectMapper();

        JsonNode json = mapper.readTree(mapper.writeValueAsBytes(
                converter.toRequest("jev-latest", "標題", "描述", "P2", "NETWORK")));

        assertThat(json.fieldNames()).toIterable().containsExactly("model", "state", "questions");
        assertThat(json.get("model").asText()).isEqualTo("jev-latest");
        assertThat(json.get("state").fieldNames()).toIterable()
                .containsExactly("title", "description", "priority", "category");
        assertThat(json.get("questions").size()).isEqualTo(5);
        json.get("questions").forEach(question -> {
            assertThat(question.get("instructions").asText()).isNotBlank();
            if (question.get("type").asText().equals("score")) {
                assertThat(question.fieldNames()).toIterable().containsExactly("type", "instructions", "criteria");
                assertThat(question.get("criteria").isArray()).isTrue();
                assertThat(question.get("criteria")).hasSize(5).allMatch(JsonNode::isTextual);
            } else {
                assertThat(question.fieldNames()).toIterable().containsExactly("type", "instructions");
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> questionsOf(Map<String, Object> request) {
        return (Map<String, Map<String, Object>>) request.get("questions");
    }

    @Test
    void toRequest_allowsNullDescriptionAndCategory() {
        Map<String, Object> request = converter.toRequest("jev-latest", "標題", null, "P1", null);

        @SuppressWarnings("unchecked")
        Map<String, Object> state = (Map<String, Object>) request.get("state");
        assertThat(state).containsEntry("description", null).containsEntry("category", null);
    }

    @Test
    void parse_validResponse_keepsNoulAsIsAndScoresAsTwoDecimals() {
        JevAnswers answers = converter.parse(json(answers(Map.of())));

        assertThat(answers.failures()).isEmpty();
        assertThat(answers.value(JevQuestion.NEEDS_ESCALATION)).isEqualByComparingTo("0.12");
        assertThat(answers.value(JevQuestion.SECURITY_INCIDENT)).isEqualByComparingTo("0.81");
        assertThat(answers.value(JevQuestion.DIFFICULTY).toPlainString()).isEqualTo("3.00");
        assertThat(answers.value(JevQuestion.URGENCY).toPlainString()).isEqualTo("4.00");
        assertThat(answers.value(JevQuestion.IMPACT).toPlainString()).isEqualTo("2.00");
    }

    @Test
    void parse_missingAnswersObject_allMissing() {
        JevAnswers answers = converter.parse(json("{\"usage\":{}}"));

        assertThat(answers.values()).isEmpty();
        assertThat(answers.failures()).hasSize(5).containsValues(JevFailureType.MISSING);
    }

    @Test
    void parse_missingQuestion_onlyThatQuestionIsMissing() {
        // 題目鍵整個省略（Map.of 不能放 null，因此直接寫 JSON）
        JevAnswers answers = converter.parse(json("{\"answers\":{"
                + "\"needs_escalation\":{\"type\":\"noul\",\"noul\":0.12},"
                + "\"security_incident\":{\"type\":\"noul\",\"noul\":0.81},"
                + "\"difficulty\":{\"type\":\"score\",\"score\":3},"
                + "\"urgency\":{\"type\":\"score\",\"score\":4}}}"));

        assertThat(answers.value(JevQuestion.IMPACT)).isNull();
        assertThat(answers.failures()).containsExactly(Map.entry(JevQuestion.IMPACT, JevFailureType.MISSING));
        assertThat(answers.value(JevQuestion.DIFFICULTY)).isNotNull();
    }

    @Test
    void parse_nullQuestion_isMissing() {
        JevAnswers answers = converter.parse(json(answers(Map.of("urgency", "null"))));

        assertThat(answers.failures()).containsExactly(Map.entry(JevQuestion.URGENCY, JevFailureType.MISSING));
    }

    @Test
    void parse_valueUnderWrongKey_isMissing() {
        JevAnswers answers = converter.parse(json(answers(Map.of("difficulty", "{\"type\":\"score\",\"noul\":3}"))));

        assertThat(answers.failures()).containsExactly(Map.entry(JevQuestion.DIFFICULTY, JevFailureType.MISSING));
    }

    @Test
    void parse_noulAsString_isTypeMismatch() {
        JevAnswers answers = converter.parse(json(answers(Map.of("needs_escalation",
                "{\"type\":\"noul\",\"noul\":\"0.9\"}"))));

        assertThat(answers.value(JevQuestion.NEEDS_ESCALATION)).isNull();
        assertThat(answers.failures()).containsExactly(
                Map.entry(JevQuestion.NEEDS_ESCALATION, JevFailureType.TYPE_MISMATCH));
    }

    @Test
    void parse_noulAsBoolean_isTypeMismatch() {
        JevAnswers answers = converter.parse(json(answers(Map.of("security_incident",
                "{\"type\":\"noul\",\"noul\":true}"))));

        assertThat(answers.failures()).containsExactly(
                Map.entry(JevQuestion.SECURITY_INCIDENT, JevFailureType.TYPE_MISMATCH));
    }

    @Test
    void parse_scoreAsString_isTypeMismatch() {
        JevAnswers answers = converter.parse(json(answers(Map.of("difficulty",
                "{\"type\":\"score\",\"score\":\"3\"}"))));

        assertThat(answers.failures()).containsExactly(
                Map.entry(JevQuestion.DIFFICULTY, JevFailureType.TYPE_MISMATCH));
    }

    @Test
    void parse_answerNotAnObject_isTypeMismatch() {
        JevAnswers answers = converter.parse(json(answers(Map.of("impact", "2"))));

        assertThat(answers.failures()).containsExactly(Map.entry(JevQuestion.IMPACT, JevFailureType.TYPE_MISMATCH));
    }

    @Test
    void parse_declaredTypeDiffersFromQuestion_isTypeMismatch() {
        JevAnswers answers = converter.parse(json(answers(Map.of("difficulty",
                "{\"type\":\"noul\",\"score\":3}"))));

        assertThat(answers.failures()).containsExactly(
                Map.entry(JevQuestion.DIFFICULTY, JevFailureType.TYPE_MISMATCH));
    }

    @Test
    void parse_noulBoundaries_zeroAndOneAreAccepted() {
        JevAnswers zero = converter.parse(json(answers(Map.of("needs_escalation",
                "{\"type\":\"noul\",\"noul\":0}"))));
        JevAnswers one = converter.parse(json(answers(Map.of("needs_escalation",
                "{\"type\":\"noul\",\"noul\":1}"))));

        assertThat(zero.value(JevQuestion.NEEDS_ESCALATION)).isEqualByComparingTo("0");
        assertThat(one.value(JevQuestion.NEEDS_ESCALATION)).isEqualByComparingTo("1");
        assertThat(zero.failures()).doesNotContainKey(JevQuestion.NEEDS_ESCALATION);
        assertThat(one.failures()).doesNotContainKey(JevQuestion.NEEDS_ESCALATION);
    }

    @Test
    void parse_noulOutOfRange_isOutOfRange() {
        JevAnswers above = converter.parse(json(answers(Map.of("needs_escalation",
                "{\"type\":\"noul\",\"noul\":1.01}"))));
        JevAnswers below = converter.parse(json(answers(Map.of("needs_escalation",
                "{\"type\":\"noul\",\"noul\":-0.01}"))));

        assertThat(above.failures()).containsExactly(
                Map.entry(JevQuestion.NEEDS_ESCALATION, JevFailureType.OUT_OF_RANGE));
        assertThat(below.failures()).containsExactly(
                Map.entry(JevQuestion.NEEDS_ESCALATION, JevFailureType.OUT_OF_RANGE));
    }

    /** Jev 由 0 起算：加 1 換算為 1～5，兩位小數。 */
    @ParameterizedTest
    @CsvSource({"0,1.00", "4,5.00", "1.95,2.95", "0.0,1.00", "4.000,5.00"})
    void parse_scoreIsShiftedByOneAndShownAsTwoDecimals(String raw, String expected) {
        JevAnswers answers = converter.parse(json(answers(Map.of("difficulty",
                "{\"type\":\"score\",\"score\":" + raw + "}"))));

        assertThat(answers.failures()).isEmpty();
        assertThat(answers.value(JevQuestion.DIFFICULTY).toPlainString()).isEqualTo(expected);
    }

    /** 範圍檢查以 Jev 原值（0～4）為準，在捨入之前：4.004 捨入後雖為 4.00，仍視為超出範圍。 */
    @ParameterizedTest
    @CsvSource({"-0.01", "4.01", "-0.001", "4.004", "5"})
    void parse_scoreOutsideZeroToFour_isOutOfRange(String raw) {
        JevAnswers answers = converter.parse(json(answers(Map.of("urgency",
                "{\"type\":\"score\",\"score\":" + raw + "}"))));

        assertThat(answers.failures()).containsExactly(Map.entry(JevQuestion.URGENCY, JevFailureType.OUT_OF_RANGE));
    }

    @ParameterizedTest
    @CsvSource({"2.005,3.01", "2.004,3.00", "1.345,2.35", "0.005,1.01", "0.0049,1.00", "1e-999999999,1.00"})
    void parse_scoreRoundsHalfUpToTwoDecimals(String raw, String expected) {
        JevAnswers answers = converter.parse(json(answers(Map.of("difficulty",
                "{\"type\":\"score\",\"score\":" + raw + "}"))));

        assertThat(answers.value(JevQuestion.DIFFICULTY).toPlainString()).isEqualTo(expected);
    }

    @Test
    void parse_notJson_allInvalidResponse() {
        JevAnswers answers = converter.parse(json("<html>502</html>"));

        assertThat(answers.values()).isEmpty();
        assertThat(answers.failures()).hasSize(5).containsValues(JevFailureType.INVALID_RESPONSE);
    }

    @Test
    void parse_nonObjectRootOrEmptyBody_allInvalidResponse() {
        assertThat(converter.parse(json("[1,2]")).failures()).hasSize(5)
                .containsValues(JevFailureType.INVALID_RESPONSE);
        assertThat(converter.parse(json("")).failures()).hasSize(5)
                .containsValues(JevFailureType.INVALID_RESPONSE);
    }

    /** answers 不是物件（例如字串、陣列）：整份回應不合法，不是逐題缺漏。 */
    @Test
    void parse_answersNotAnObject_allInvalidResponse() {
        assertThat(converter.parse(json("{\"answers\":\"oops\"}")).failures()).hasSize(5)
                .containsValues(JevFailureType.INVALID_RESPONSE);
        assertThat(converter.parse(json("{\"answers\":[1,2]}")).failures()).hasSize(5)
                .containsValues(JevFailureType.INVALID_RESPONSE);
    }

    /** answers 為 null 視同沒有任何答案。 */
    @Test
    void parse_nullAnswers_allMissing() {
        assertThat(converter.parse(json("{\"answers\":null}")).failures()).hasSize(5)
                .containsValues(JevFailureType.MISSING);
    }

    /** 未知的題目與欄位（例如多出的題目、usage、額外說明欄位）一律忽略，不影響已知五題。 */
    @Test
    void parse_unknownFieldsAndQuestionsAreIgnored() {
        JevAnswers answers = converter.parse(json("{\"answers\":{"
                + "\"needs_escalation\":{\"type\":\"noul\",\"noul\":0.5,\"explain\":\"x\"},"
                + "\"security_incident\":{\"type\":\"noul\",\"noul\":0.5},"
                + "\"difficulty\":{\"type\":\"score\",\"score\":3},"
                + "\"urgency\":{\"type\":\"score\",\"score\":3},"
                + "\"impact\":{\"type\":\"score\",\"score\":3},"
                + "\"unknown_question\":{\"type\":\"noul\",\"noul\":\"abc\"}},"
                + "\"extra\":true}"));

        assertThat(answers.failures()).isEmpty();
        assertThat(answers.values()).hasSize(5);
    }

    /** 極端的指數寫法不會讓解析丟出例外或被當成合法值。 */
    @Test
    void parse_extremeExponents_areRejectedWithoutThrowing() {
        JevAnswers answers = converter.parse(json(answers(Map.of(
                "needs_escalation", "{\"type\":\"noul\",\"noul\":1e999999999}",
                "difficulty", "{\"type\":\"score\",\"score\":-1e999999999}",
                "urgency", "{\"type\":\"score\",\"score\":1e999999999}"))));

        assertThat(answers.value(JevQuestion.NEEDS_ESCALATION)).isNull();
        assertThat(answers.value(JevQuestion.DIFFICULTY)).isNull();
        assertThat(answers.value(JevQuestion.URGENCY)).isNull();
        assertThat(answers.failures()).containsKeys(
                JevQuestion.NEEDS_ESCALATION, JevQuestion.DIFFICULTY, JevQuestion.URGENCY);
    }

    @Test
    void parse_resultMapsAreUnmodifiable() {
        JevAnswers answers = converter.parse(json(answers(Map.of())));

        assertThat(answers.values().getClass().getSimpleName()).contains("Unmodifiable");
        assertThat(answers.value(JevQuestion.IMPACT)).isEqualTo(new BigDecimal("2.00"));
    }
}
