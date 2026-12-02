package com.smartticket.aiassist;

import com.smartticket.aiassist.triage.TriageProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(TriageProperties.class)
public class AiAssistServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(AiAssistServiceApplication.class, args);
    }
}
