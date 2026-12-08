package com.smartticket.aiassist;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartticket.aiassist.assistant.AssistantProperties;
import com.smartticket.aiassist.config.ModelHttpProperties;
import com.smartticket.aiassist.triage.TicketTriageService;
import com.smartticket.aiassist.triage.TriageProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;

/** 確認設定可綁定、Bean 可組起來；API Key 用假值，不會連線 OpenAI。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "spring.ai.openai.api-key=test-fake-key")
class AiAssistContextTest {

    @Autowired
    TicketTriageService service;

    @Autowired
    TriageProperties properties;

    @Autowired
    ModelHttpProperties modelHttp;

    @Autowired
    AssistantProperties assistant;

    @Autowired
    Environment environment;

    /** architecture.md 5.1：不重試、連線 5 秒、讀取 20 秒；整體與呼叫 ticket-service 的逾時不變。 */
    @Test
    void modelCallSettingsMatchSpecification() {
        assertThat(environment.getProperty("spring.ai.retry.max-attempts")).isEqualTo("1");
        assertThat(modelHttp.connectTimeout()).isEqualTo(Duration.ofSeconds(5));
        assertThat(modelHttp.readTimeout()).isEqualTo(Duration.ofSeconds(20));
        assertThat(assistant.timeout()).isEqualTo(Duration.ofSeconds(20));
        assertThat(assistant.ticketServiceTimeout()).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void contextLoadsWithWhitelistFromConfig() {
        assertThat(service).isNotNull();
        assertThat(properties.categories()).containsExactly("NETWORK", "SOFTWARE", "OTHER");
        assertThat(properties.timeout()).isEqualTo(Duration.ofSeconds(8));
        assertThat(properties.teams()).containsExactly("general", "network", "software");
    }
}
