package com.smartticket.ticket.repository;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 在 H2（MySQL 相容模式）上執行 data.sql。ALTER TABLE ... AUTO_INCREMENT 是 MySQL 專屬語法，不在此執行。
 * 另用獨立的記憶體資料庫，避免相容模式與測試資料影響其他測試。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "spring.datasource.url=jdbc:h2:mem:seeddata;MODE=MySQL")
class SeedDataSqlTest {

    /** keycloak/smart-ticket-realm.json 中 test-employee 的固定使用者 ID */
    private static final String TEST_EMPLOYEE_ID = "11111111-1111-4111-8111-111111111111";

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void seedAndBackfill_areRepeatableAndOnlyFillEmptySeedRows() throws IOException {
        runDataSql();

        assertThat(requesterIds()).hasSize(5).containsOnly(TEST_EMPLOYEE_ID);

        // 模擬加欄位前就存在的資料庫：舊列為空字串；另有一列已有其他值、一列非測試資料
        jdbcTemplate.update("UPDATE tickets SET requester_id = '' WHERE id <> 2");
        jdbcTemplate.update("UPDATE tickets SET requester_id = 'kept-value' WHERE id = 2");
        jdbcTemplate.update("INSERT INTO tickets (id, title, priority, status, requester_id, paused_minutes, "
                + "created_at) VALUES (6, 'other', 'P3', 'OPEN', '', 0, CURRENT_TIMESTAMP)");

        runDataSql();
        runDataSql();

        assertThat(requesterIds()).containsExactly(
                TEST_EMPLOYEE_ID, "kept-value", TEST_EMPLOYEE_ID, TEST_EMPLOYEE_ID, TEST_EMPLOYEE_ID, "");
    }

    private List<String> requesterIds() {
        return jdbcTemplate.queryForList("SELECT requester_id FROM tickets ORDER BY id", String.class);
    }

    private void runDataSql() throws IOException {
        String script = new ClassPathResource("data.sql").getContentAsString(StandardCharsets.UTF_8)
                .replaceAll("(?m)^--.*$", "");
        // 敘述以行尾分號結束，內容中沒有行尾分號的字串值
        Arrays.stream(script.split(";\\s*(\\r?\\n|$)"))
                .map(String::strip)
                .filter(statement -> !statement.isEmpty() && !statement.startsWith("ALTER TABLE"))
                .forEach(jdbcTemplate::execute);
    }
}
