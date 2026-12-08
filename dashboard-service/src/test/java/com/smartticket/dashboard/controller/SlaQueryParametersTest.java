package com.smartticket.dashboard.controller;

import com.smartticket.dashboard.exception.BusinessException;
import com.smartticket.dashboard.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** from、to 的解析與 400 VALIDATION_FAILED（architecture.md 9.5）。 */
class SlaQueryParametersTest {

    private static MultiValueMap<String, String> params(String... keyValues) {
        MultiValueMap<String, String> map = new LinkedMultiValueMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.add(keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    @Test
    void absentParametersMeanUnbounded() {
        SlaQueryParameters query = SlaQueryParameters.parse(params());

        assertThat(query.from()).isNull();
        assertThat(query.to()).isNull();
    }

    @Test
    void parsesIsoLocalDateTimeWithAndWithoutSeconds() {
        SlaQueryParameters query = SlaQueryParameters.parse(
                params("from", "2026-12-01T00:00", "to", "2026-12-31T23:59:59"));

        assertThat(query.from()).isEqualTo(LocalDateTime.of(2026, 12, 1, 0, 0));
        assertThat(query.to()).isEqualTo(LocalDateTime.of(2026, 12, 31, 23, 59, 59));
    }

    @Test
    void fromNotBeforeToIsRejectedWithFieldError() {
        assertValidation(params("from", "2026-12-02T00:00", "to", "2026-12-01T00:00"), "from");
        // 相等也不合法：to 不含，區間為空
        assertValidation(params("from", "2026-12-01T00:00", "to", "2026-12-01T00:00"), "from");
    }

    @Test
    void invalidFormatsAndDuplicatesAreRejected() {
        assertValidation(params("from", "2026-12-01 00:00"), "from");
        assertValidation(params("to", "2026-12-01T00:00Z"), "to");
        assertValidation(params("from", ""), "from");
        assertValidation(params("from", "2026-12-01T00:00", "from", "2026-12-02T00:00"), "from");
    }

    @Test
    void allProblemsAreReportedTogether() {
        assertThatThrownBy(() -> SlaQueryParameters.parse(params("from", "bad", "to", "also-bad")))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED);
                    assertThat(ex.getFieldErrors()).containsKeys("from", "to");
                });
    }

    private static void assertValidation(MultiValueMap<String, String> parameters, String field) {
        assertThatThrownBy(() -> SlaQueryParameters.parse(parameters))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED);
                    assertThat(ex.getFieldErrors()).containsKey(field);
                });
    }
}
