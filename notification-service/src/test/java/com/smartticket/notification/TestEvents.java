package com.smartticket.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.nio.charset.StandardCharsets;

/** 測試用的事件 JSON，格式與 ticket-service 發布的相同。 */
public final class TestEvents {

    public static final String EVENT_ID = "0b0c7a3e-1111-4222-8333-444455556666";

    private TestEvents() {
    }

    public static ObjectMapper objectMapper() {
        return new ObjectMapper().registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    public static byte[] json(String eventId, String requestId) {
        String request = requestId == null ? "null" : "\"" + requestId + "\"";
        return ("{\"eventId\":\"" + eventId + "\",\"ticketId\":7,\"fromStatus\":\"ASSIGNED\","
                + "\"toStatus\":\"PENDING\",\"changedBy\":\"engineer_a\","
                + "\"changedAt\":\"2026-11-20T17:30:15.123456\",\"requestId\":" + request + "}")
                .getBytes(StandardCharsets.UTF_8);
    }

    public static byte[] json(String requestId) {
        return json(EVENT_ID, requestId);
    }
}
