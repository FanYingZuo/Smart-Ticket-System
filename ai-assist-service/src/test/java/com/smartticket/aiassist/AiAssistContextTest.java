package com.smartticket.aiassist;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartticket.aiassist.triage.TicketTriageService;
import com.smartticket.aiassist.triage.TriageProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** 確認設定可綁定、Bean 可組起來；API Key 用假值，不會連線 OpenAI。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "spring.ai.openai.api-key=test-fake-key")
class AiAssistContextTest {

    @Autowired
    TicketTriageService service;

    @Autowired
    TriageProperties properties;

    @Test
    void contextLoadsWithWhitelistFromConfig() {
        assertThat(service).isNotNull();
        assertThat(properties.categories()).containsExactly("NETWORK", "SOFTWARE", "OTHER");
        assertThat(properties.timeout()).isEqualTo(Duration.ofSeconds(8));
        assertThat(properties.teams()).containsExactly("general", "network", "software");
    }
}
