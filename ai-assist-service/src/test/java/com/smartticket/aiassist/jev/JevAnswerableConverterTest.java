package com.smartticket.aiassist.jev;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * 問答把關（Jev (c)）的組請求與解析（architecture.md 5.4、6.3）：請求只有 answerable 一題、內容字數上限、
 * 解析規則與 (b) 的 noul 相同。同時證明 (b) 的五題沒有被改動。
 */
class JevAnswerableConverterTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final JevConverter converter = new JevConverter(mapper);

    private static byte[] json(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private JsonNode requestJson(String question, List<JevEvidence> evidences) throws Exception {
        return mapper.readTree(mapper.writeValueAsBytes(
                converter.toAnswerableRequest("jev-test-model", question, evidences)));
    }

    private static JevEvidence evidence(String content) {
        return new JevEvidence("ARTICLE", 12L, "標題", content);
    }

    private static String answerable(String valueJson) {
        return "{\"answers\":{\"answerable\":{\"type\":\"noul\",\"noul\":" + valueJson + "}},"
                + "\"usage\":{\"input_tokens\":120}}";
    }

    // ---- 組請求 ----

    @Test
    void request_hasModelStateAndOnlyTheAnswerableQuestion() throws Exception {
        JsonNode request = requestJson("VPN 連不上怎麼辦？", List.of(
                new JevEvidence("ARTICLE", 12L, "VPN 設定", "第一段內容"),
                new JevEvidence("TICKET", 7L, "舊工單", "工單內容")));

        assertThat(request.fieldNames()).toIterable().containsExactly("model", "state", "questions");
        assertThat(request.get("model").asText()).isEqualTo("jev-test-model");

        JsonNode questions = request.get("questions");
        assertThat(questions.fieldNames()).toIterable().containsExactly("answerable");
        JsonNode answerable = questions.get("answerable");
        assertThat(answerable.fieldNames()).toIterable().containsExactly("type", "instructions");
        assertThat(answerable.get("type").asText()).isEqualTo("noul");
        assertThat(answerable.get("instructions").asText()).isEqualTo("以下檢索到的內容是否足以回答這個問題");

        JsonNode state = request.get("state");
        assertThat(state.fieldNames()).toIterable().containsExactly("question", "results");
        assertThat(state.get("question").asText()).isEqualTo("VPN 連不上怎麼辦？");
        JsonNode results = state.get("results");
        assertThat(results).hasSize(2);
        assertThat(results.get(0).fieldNames()).toIterable()
                .containsExactly("sourceType", "sourceId", "title", "content");
        assertThat(results.get(0).get("sourceType").asText()).isEqualTo("ARTICLE");
        assertThat(results.get(0).get("sourceId").asLong()).isEqualTo(12L);
        assertThat(results.get(0).get("title").asText()).isEqualTo("VPN 設定");
        assertThat(results.get(0).get("content").asText()).isEqualTo("第一段內容");
        assertThat(results.get(1).get("sourceType").asText()).isEqualTo("TICKET");
        assertThat(results.get(1).get("sourceId").asLong()).isEqualTo(7L);
    }

    @ParameterizedTest
    @CsvSource({"0,0", "1,1", "499,499", "500,500", "501,500", "600,500", "10000,500"})
    void request_contentIsCappedAt500Characters(int length, int expected) throws Exception {
        String content = "a".repeat(length);

        JsonNode results = requestJson("q", List.of(evidence(content))).get("state").get("results");

        assertThat(results.get(0).get("content").asText()).hasSize(expected);
        assertThat(content).startsWith(results.get(0).get("content").asText());
    }

    /** 只截送給 Jev 的內容：來源物件本身（交給模型的內容）不被改動。 */
    @Test
    void request_doesNotModifyTheEvidenceItself() {
        String content = "b".repeat(800);
        JevEvidence evidence = evidence(content);

        converter.toAnswerableRequest("jev-latest", "q", List.of(evidence));

        assertThat(evidence.content()).hasSize(800);
    }

    /** 以 Unicode 字元（code point）計：第 500 個字元是非 BMP 字元時，不會切在代理對中間。 */
    @Test
    void request_truncationNeverSplitsASurrogatePair() throws Exception {
        String emoji = "😀"; // U+1F600，UTF-16 為兩個 char
        // 前 499 個字元是 a，第 500 個是 emoji，後面還有字：String.substring(0, 500) 會把 emoji 切成半個
        String content = "a".repeat(499) + emoji + "bbbb";

        String sent = requestJson("q", List.of(evidence(content))).get("state").get("results").get(0)
                .get("content").asText();

        assertThat(sent).isEqualTo("a".repeat(499) + emoji);
        assertThat(sent.codePointCount(0, sent.length())).isEqualTo(500);
        assertThat(sent.length()).isEqualTo(501);
        assertThat(Character.isLowSurrogate(sent.charAt(sent.length() - 1))).isTrue();
        assertThat(Character.isHighSurrogate(sent.charAt(sent.length() - 2))).isTrue();
    }

    /** 恰好 500 個字元（其中含非 BMP 字元，UTF-16 長度超過 500）不被截。 */
    @Test
    void request_exactly500CodePointsWithNonBmpCharactersIsUnchanged() throws Exception {
        String emoji = "😀";
        String content = emoji.repeat(250) + "c".repeat(250);
        assertThat(content.length()).isEqualTo(750);

        String sent = requestJson("q", List.of(evidence(content))).get("state").get("results").get(0)
                .get("content").asText();

        assertThat(sent).isEqualTo(content);
    }

    @Test
    void request_501NonBmpCharactersAreCutToExactly500() throws Exception {
        String emoji = "😀";

        String sent = requestJson("q", List.of(evidence(emoji.repeat(501)))).get("state").get("results").get(0)
                .get("content").asText();

        assertThat(sent).isEqualTo(emoji.repeat(500));
    }

    @Test
    void request_nullTitleAndContentBecomeEmptyStrings() {
        Map<String, Object> request = converter.toAnswerableRequest("jev-latest", "q",
                List.of(new JevEvidence("ARTICLE", 1L, null, null)));

        @SuppressWarnings("unchecked")
        Map<String, Object> state = (Map<String, Object>) request.get("state");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> results = (List<Map<String, Object>>) state.get("results");
        assertThat(results.get(0)).containsEntry("title", "").containsEntry("content", "");
    }

    @Test
    void request_keepsTheOrderOfTheResults() throws Exception {
        JsonNode results = requestJson("q", List.of(
                new JevEvidence("ARTICLE", 3L, "三", "c3"),
                new JevEvidence("TICKET", 1L, "一", "c1"),
                new JevEvidence("ARTICLE", 2L, "二", "c2"))).get("state").get("results");

        assertThat(results).extracting(node -> node.get("sourceId").asLong()).containsExactly(3L, 1L, 2L);
    }

    /** 序列化成 UTF-8 JSON 後，中文與非 BMP 字元都能無損還原。 */
    @Test
    void request_serializesNonBmpAndChineseTextLosslessly() throws Exception {
        String question = "問題 😀 ?";

        JsonNode request = requestJson(question, List.of(new JevEvidence("ARTICLE", 1L, "標題😀", "內容")));

        assertThat(request.get("state").get("question").asText()).isEqualTo(question);
        assertThat(request.get("state").get("results").get(0).get("title").asText()).isEqualTo("標題😀");
    }

    /** answerable 不屬於 (b)：(b) 的請求與題目列舉仍然只有五題。 */
    @Test
    void jevBRequestAndQuestionEnumAreUnchanged() {
        Map<String, Object> request = converter.toRequest("jev-latest", "標題", "描述", "P2", "NETWORK");

        @SuppressWarnings("unchecked")
        Map<String, Object> questions = (Map<String, Object>) request.get("questions");
        assertThat(questions.keySet()).containsExactly(
                "needs_escalation", "security_incident", "difficulty", "urgency", "impact");
        assertThat(JevQuestion.values()).hasSize(5)
                .extracting(JevQuestion::wireName).doesNotContain("answerable");
        assertThat(JevAnswers.allFailed(JevFailureType.TIMEOUT).failures()).hasSize(5);
    }

    // ---- 解析回應 ----

    @ParameterizedTest
    @CsvSource({"0.9", "0.7", "0", "1", "0.0", "1.0", "0.123456789"})
    void parse_validNoulIsKeptAsIs(String value) {
        JevAnswerableResult result = converter.parseAnswerable(json(answerable(value)));

        assertThat(result.failure()).isNull();
        assertThat(result.probability()).isEqualByComparingTo(value);
    }

    @Test
    void parse_typeIsOptional() {
        JevAnswerableResult result = converter.parseAnswerable(
                json("{\"answers\":{\"answerable\":{\"noul\":0.8}}}"));

        assertThat(result.failure()).isNull();
        assertThat(result.probability()).isEqualByComparingTo("0.8");
    }

    @ParameterizedTest
    @CsvSource({"1.01", "-0.01", "1.5", "-1", "100"})
    void parse_outOfRange(String value) {
        assertThat(converter.parseAnswerable(json(answerable(value))).failure())
                .isEqualTo(JevFailureType.OUT_OF_RANGE);
    }

    @ParameterizedTest
    @CsvSource({"\"0.9\"", "true", "[0.9]", "{}"})
    void parse_nonNumberIsTypeMismatch(String value) {
        JevAnswerableResult result = converter.parseAnswerable(json(answerable(value)));

        assertThat(result.failure()).isEqualTo(JevFailureType.TYPE_MISMATCH);
        assertThat(result.probability()).isNull();
    }

    @Test
    void parse_noulMissingOrNull_isMissing() {
        assertThat(converter.parseAnswerable(json("{\"answers\":{\"answerable\":{\"type\":\"noul\"}}}")).failure())
                .isEqualTo(JevFailureType.MISSING);
        assertThat(converter.parseAnswerable(json(answerable("null"))).failure()).isEqualTo(JevFailureType.MISSING);
        // 值放在別的鍵底下，等同缺漏
        assertThat(converter.parseAnswerable(
                json("{\"answers\":{\"answerable\":{\"type\":\"noul\",\"score\":0.9}}}")).failure())
                .isEqualTo(JevFailureType.MISSING);
    }

    @Test
    void parse_answerableMissingOrNull_isMissing() {
        assertThat(converter.parseAnswerable(json("{\"answers\":{}}")).failure()).isEqualTo(JevFailureType.MISSING);
        assertThat(converter.parseAnswerable(json("{\"answers\":{\"answerable\":null}}")).failure())
                .isEqualTo(JevFailureType.MISSING);
        assertThat(converter.parseAnswerable(json("{\"usage\":{}}")).failure()).isEqualTo(JevFailureType.MISSING);
        assertThat(converter.parseAnswerable(json("{\"answers\":null}")).failure()).isEqualTo(JevFailureType.MISSING);
    }

    /** 只讀 answerable：回應裡只有 (b) 的五題，對問答而言就是缺漏。 */
    @Test
    void parse_onlyReadsAnswerable_otherQuestionsAreIgnored() {
        String jevBResponse = "{\"answers\":{"
                + "\"needs_escalation\":{\"type\":\"noul\",\"noul\":0.9},"
                + "\"security_incident\":{\"type\":\"noul\",\"noul\":0.9},"
                + "\"difficulty\":{\"type\":\"score\",\"score\":3}}}";

        assertThat(converter.parseAnswerable(json(jevBResponse)).failure()).isEqualTo(JevFailureType.MISSING);
    }

    @Test
    void parse_unknownFieldsAreIgnored() {
        JevAnswerableResult result = converter.parseAnswerable(json(
                "{\"answers\":{\"answerable\":{\"type\":\"noul\",\"noul\":0.75,\"explain\":\"x\"},"
                        + "\"other\":{\"type\":\"noul\",\"noul\":\"abc\"}},\"extra\":true}"));

        assertThat(result.failure()).isNull();
        assertThat(result.probability()).isEqualByComparingTo("0.75");
    }

    @Test
    void parse_declaredTypeMustBeNoul() {
        assertThat(converter.parseAnswerable(
                json("{\"answers\":{\"answerable\":{\"type\":\"score\",\"noul\":0.9}}}")).failure())
                .isEqualTo(JevFailureType.TYPE_MISMATCH);
        assertThat(converter.parseAnswerable(
                json("{\"answers\":{\"answerable\":{\"type\":7,\"noul\":0.9}}}")).failure())
                .isEqualTo(JevFailureType.TYPE_MISMATCH);
    }

    @Test
    void parse_answerNotAnObject_isTypeMismatch() {
        assertThat(converter.parseAnswerable(json("{\"answers\":{\"answerable\":0.9}}")).failure())
                .isEqualTo(JevFailureType.TYPE_MISMATCH);
        assertThat(converter.parseAnswerable(json("{\"answers\":{\"answerable\":\"yes\"}}")).failure())
                .isEqualTo(JevFailureType.TYPE_MISMATCH);
    }

    @Test
    void parse_wholeResponseInvalid_isInvalidResponse() {
        assertThat(converter.parseAnswerable(json("<html>502</html>")).failure())
                .isEqualTo(JevFailureType.INVALID_RESPONSE);
        assertThat(converter.parseAnswerable(json("")).failure()).isEqualTo(JevFailureType.INVALID_RESPONSE);
        assertThat(converter.parseAnswerable(json("[1,2]")).failure()).isEqualTo(JevFailureType.INVALID_RESPONSE);
        assertThat(converter.parseAnswerable(json("\"text\"")).failure()).isEqualTo(JevFailureType.INVALID_RESPONSE);
        assertThat(converter.parseAnswerable(json("{\"answers\":\"oops\"}")).failure())
                .isEqualTo(JevFailureType.INVALID_RESPONSE);
        assertThat(converter.parseAnswerable(json("{\"answers\":[1]}")).failure())
                .isEqualTo(JevFailureType.INVALID_RESPONSE);
        // 合法 JSON 後面接多餘內容也不接受
        assertThat(converter.parseAnswerable(json(answerable("0.9") + " garbage")).failure())
                .isEqualTo(JevFailureType.INVALID_RESPONSE);
    }

    @Test
    void parse_extremeExponentsDoNotThrow() {
        assertThat(converter.parseAnswerable(json(answerable("1e999999999"))).failure())
                .isEqualTo(JevFailureType.OUT_OF_RANGE);
        assertThat(converter.parseAnswerable(json(answerable("-1e999999999"))).failure())
                .isEqualTo(JevFailureType.OUT_OF_RANGE);
    }

    /** 與 (b) 的 noul 規則一致：同一個值，兩邊的判斷相同。 */
    @ParameterizedTest
    @CsvSource({"0.12,true", "0,true", "1,true", "1.0001,false", "-0.0001,false"})
    void parse_acceptsExactlyWhatJevBAcceptsForNoul(String value, boolean valid) {
        String jevB = "{\"answers\":{\"needs_escalation\":{\"type\":\"noul\",\"noul\":" + value + "}}}";

        boolean acceptedByB = !converter.parse(json(jevB)).failures().containsKey(JevQuestion.NEEDS_ESCALATION);
        boolean acceptedByC = converter.parseAnswerable(json(answerable(value))).failure() == null;

        assertThat(acceptedByB).isEqualTo(valid);
        assertThat(acceptedByC).isEqualTo(valid);
    }
}
