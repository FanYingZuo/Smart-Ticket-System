package com.smartticket.ticket.event;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.TicketStatus;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Iterator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class RabbitTicketEventPublisherTest {

    private final ObjectMapper objectMapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private final RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
    private final RabbitTicketEventPublisher publisher = new RabbitTicketEventPublisher(rabbitTemplate, objectMapper);

    private static TicketSnapshot snapshot() {
        return new TicketSnapshot(Priority.P1, TicketStatus.PENDING, "network", 3L,
                LocalDateTime.of(2026, 11, 20, 15, 0, 0), LocalDateTime.of(2026, 11, 20, 16, 0, 0), null,
                false, null, 4L);
    }

    private static TicketStatusChangedEvent event(String requestId) {
        return new TicketStatusChangedEvent("0b0c7a3e-1111-4222-8333-444455556666", 7L, TicketStatus.ASSIGNED,
                TicketStatus.PENDING, "engineer_a", LocalDateTime.of(2026, 11, 20, 17, 30, 15), requestId,
                snapshot());
    }

    private static TicketClosedEvent closed(String resolution) {
        return new TicketClosedEvent("5e6f7a8b-1111-4222-8333-444455556677", 7L, "螢幕無法顯示", "開機後黑屏",
                "NETWORK", Priority.P2, resolution, LocalDateTime.of(2026, 12, 8, 10, 0, 0), "req-c");
    }

    @Test
    void sendsClosedEventWithClosedRoutingKeyAndExpectedFields() throws IOException {
        publisher.publish(closed("已更換螢幕排線"));

        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(rabbitTemplate).send(eq("ticket.events"), eq("ticket.closed"), captor.capture());
        Message message = captor.getValue();
        assertThat(message.getMessageProperties().getMessageId()).isEqualTo("5e6f7a8b-1111-4222-8333-444455556677");
        assertThat((Object) message.getMessageProperties().getHeader("X-Request-Id")).isEqualTo("req-c");

        JsonNode json = objectMapper.readTree(new String(message.getBody(), StandardCharsets.UTF_8));
        assertThat(json.get("eventId").asText()).isEqualTo("5e6f7a8b-1111-4222-8333-444455556677");
        assertThat(json.get("ticketId").asLong()).isEqualTo(7L);
        assertThat(json.get("title").asText()).isEqualTo("螢幕無法顯示");
        assertThat(json.get("description").asText()).isEqualTo("開機後黑屏");
        assertThat(json.get("category").asText()).isEqualTo("NETWORK");
        assertThat(json.get("priority").asText()).isEqualTo("P2");
        assertThat(json.get("resolution").asText()).isEqualTo("已更換螢幕排線");
        assertThat(json.get("closedAt").asText()).isEqualTo("2026-12-08T10:00:00");
        assertThat(json.get("requestId").asText()).isEqualTo("req-c");
        assertThat(json.has("status")).isFalse();
    }

    @Test
    void sendsClosedEventWithNullResolution() throws IOException {
        publisher.publish(closed(null));

        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(rabbitTemplate).send(eq("ticket.events"), eq("ticket.closed"), captor.capture());
        JsonNode json = objectMapper.readTree(captor.getValue().getBody());
        assertThat(json.get("resolution").isNull()).isTrue();
    }

    @Test
    void sendsJsonToEventsExchangeWithStatusChangedRoutingKey() throws IOException {
        publisher.publish(event("req-1"));

        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(rabbitTemplate).send(eq("ticket.events"), eq("ticket.status.changed"), captor.capture());
        Message message = captor.getValue();
        assertThat(message.getMessageProperties().getContentType()).isEqualTo("application/json");
        assertThat(message.getMessageProperties().getDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(message.getMessageProperties().getMessageId()).isEqualTo("0b0c7a3e-1111-4222-8333-444455556666");
        assertThat((Object) message.getMessageProperties().getHeader("X-Request-Id")).isEqualTo("req-1");

        JsonNode json = objectMapper.readTree(new String(message.getBody(), StandardCharsets.UTF_8));
        assertThat(json.get("eventId").asText()).isEqualTo("0b0c7a3e-1111-4222-8333-444455556666");
        assertThat(json.get("ticketId").asLong()).isEqualTo(7L);
        assertThat(json.get("fromStatus").asText()).isEqualTo("ASSIGNED");
        assertThat(json.get("toStatus").asText()).isEqualTo("PENDING");
        assertThat(json.get("changedBy").asText()).isEqualTo("engineer_a");
        assertThat(json.get("changedAt").asText()).isEqualTo("2026-11-20T17:30:15");
        assertThat(json.get("requestId").asText()).isEqualTo("req-1");
    }

    /** 事件只含約定的欄位，不夾帶 Token 或其他資料。 */
    @Test
    void bodyContainsOnlyTheAgreedFields() throws IOException {
        publisher.publish(event("req-1"));

        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(rabbitTemplate).send(any(String.class), any(String.class), captor.capture());
        JsonNode json = objectMapper.readTree(captor.getValue().getBody());
        Iterator<String> names = json.fieldNames();
        List<String> fields = new java.util.ArrayList<>();
        names.forEachRemaining(fields::add);
        assertThat(fields).containsExactlyInAnyOrder(
                "eventId", "ticketId", "fromStatus", "toStatus", "changedBy", "changedAt", "requestId", "ticket");
    }

    /** 快照欄位與版本隨事件發布（architecture.md 9.6），不含 title、description。 */
    @Test
    void statusChangedEvent_carriesSnapshotWithCommittedVersion() throws IOException {
        publisher.publish(event("req-1"));

        JsonNode ticket = objectMapper.readTree(sentStatusChanged().getBody()).get("ticket");
        List<String> fields = new java.util.ArrayList<>();
        ticket.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).containsExactlyInAnyOrder("priority", "status", "assignedTeam", "assigneeId",
                "createdAt", "respondedAt", "resolvedAt", "responseBreached", "resolutionBreached", "version");
        assertThat(ticket.get("priority").asText()).isEqualTo("P1");
        assertThat(ticket.get("status").asText()).isEqualTo("PENDING");
        assertThat(ticket.get("assignedTeam").asText()).isEqualTo("network");
        assertThat(ticket.get("assigneeId").asLong()).isEqualTo(3L);
        assertThat(ticket.get("createdAt").asText()).isEqualTo("2026-11-20T15:00:00");
        assertThat(ticket.get("respondedAt").asText()).isEqualTo("2026-11-20T16:00:00");
        assertThat(ticket.get("resolvedAt").isNull()).isTrue();
        assertThat(ticket.get("responseBreached").asBoolean()).isFalse();
        assertThat(ticket.get("resolutionBreached").isNull()).isTrue();
        assertThat(ticket.get("version").asLong()).isEqualTo(4L);
    }

    private Message sentStatusChanged() {
        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(rabbitTemplate).send(eq("ticket.events"), eq("ticket.status.changed"), captor.capture());
        return captor.getValue();
    }

    // ---- 轉派事件（architecture.md 9.6，2026-12-07 新增）----

    private static TicketReassignedEvent reassigned(String requestId) {
        return new TicketReassignedEvent("2b0c7a3e-1111-4222-8333-444455556666", 7L, "general", "network",
                "admin_a", LocalDateTime.of(2026, 12, 8, 9, 15, 0), requestId, snapshot());
    }

    @Test
    void reassignedEvent_isSentWithReassignedRoutingKey_andCarriesFieldsAndSnapshot() throws IOException {
        publisher.publish(reassigned("req-5"));

        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(rabbitTemplate).send(eq("ticket.events"), eq("ticket.reassigned"), captor.capture());
        Message message = captor.getValue();
        assertThat(message.getMessageProperties().getMessageId()).isEqualTo("2b0c7a3e-1111-4222-8333-444455556666");
        assertThat((Object) message.getMessageProperties().getHeader("X-Request-Id")).isEqualTo("req-5");

        JsonNode json = objectMapper.readTree(message.getBody());
        List<String> fields = new java.util.ArrayList<>();
        json.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).containsExactlyInAnyOrder(
                "eventId", "ticketId", "fromTeam", "toTeam", "changedBy", "changedAt", "requestId", "ticket");
        assertThat(json.get("fromTeam").asText()).isEqualTo("general");
        assertThat(json.get("toTeam").asText()).isEqualTo("network");
        assertThat(json.get("changedBy").asText()).isEqualTo("admin_a");
        assertThat(json.get("changedAt").asText()).isEqualTo("2026-12-08T09:15:00");
        assertThat(json.get("ticket").get("version").asLong()).isEqualTo(4L);
        assertThat(json.get("ticket").get("assignedTeam").asText()).isEqualTo("network");
    }

    @Test
    void reassignedEvent_brokerFailure_propagatesToCaller() {
        doThrow(new AmqpConnectException(new java.net.ConnectException("refused")))
                .when(rabbitTemplate).send(any(String.class), any(String.class), any(Message.class));

        assertThatThrownBy(() -> publisher.publish(reassigned("req-5"))).isInstanceOf(AmqpConnectException.class);
    }

    @Test
    void omitsRequestIdHeader_whenNoRequestId() {
        publisher.publish(event(null));

        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(rabbitTemplate).send(any(String.class), any(String.class), captor.capture());
        assertThat(captor.getValue().getMessageProperties().getHeaders()).doesNotContainKey("X-Request-Id");
    }

    /** 7 天自動結案沒有請求，結案事件的 requestId 為 null：JSON 為 null，且 AMQP 不帶 X-Request-Id（architecture.md 9.6）。 */
    @Test
    void closedEvent_withoutRequestId_omitsHeader_andSendsNullRequestId() throws IOException {
        publisher.publish(new TicketClosedEvent("5e6f7a8b-1111-4222-8333-444455556677", 7L, "螢幕無法顯示", "開機後黑屏",
                "NETWORK", Priority.P2, "已更換螢幕排線", LocalDateTime.of(2026, 12, 8, 10, 0, 0), null));

        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(rabbitTemplate).send(eq("ticket.events"), eq("ticket.closed"), captor.capture());
        Message message = captor.getValue();
        assertThat(message.getMessageProperties().getHeaders()).doesNotContainKey("X-Request-Id");
        assertThat(objectMapper.readTree(message.getBody()).get("requestId").isNull()).isTrue();
    }

    @Test
    void brokerFailure_propagatesToCaller() {
        doThrow(new AmqpConnectException(new java.net.ConnectException("refused")))
                .when(rabbitTemplate).send(any(String.class), any(String.class), any(Message.class));

        assertThatThrownBy(() -> publisher.publish(event("req-1"))).isInstanceOf(AmqpConnectException.class);
    }

    // ---- 工單已建立事件（architecture.md 5.2）----

    private static final String CREATED_EVENT_ID = "1b0c7a3e-1111-4222-8333-444455556666";

    private static TicketCreatedEvent created(String requestId) {
        return new TicketCreatedEvent(CREATED_EVENT_ID, 9L, "螢幕無法顯示", "開機後黑屏", Priority.P2, "NETWORK",
                requestId);
    }

    private Message sentCreated() {
        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(rabbitTemplate).send(eq("ticket.events"), eq("ticket.created"), captor.capture());
        return captor.getValue();
    }

    @Test
    void createdEvent_isSentWithCreatedRoutingKey_eventIdAsMessageId_andRequestIdHeader() throws IOException {
        publisher.publish(created("req-9"));

        Message message = sentCreated();
        MessageProperties properties = message.getMessageProperties();
        assertThat(properties.getContentType()).isEqualTo("application/json");
        assertThat(properties.getContentEncoding()).isEqualTo("UTF-8");
        assertThat(properties.getDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(properties.getMessageId()).isEqualTo(CREATED_EVENT_ID);
        assertThat((Object) properties.getHeader("X-Request-Id")).isEqualTo("req-9");

        JsonNode json = objectMapper.readTree(new String(message.getBody(), StandardCharsets.UTF_8));
        assertThat(json.get("eventId").asText()).isEqualTo(CREATED_EVENT_ID);
        assertThat(json.get("ticketId").isIntegralNumber()).isTrue();
        assertThat(json.get("ticketId").asLong()).isEqualTo(9L);
        assertThat(json.get("title").asText()).isEqualTo("螢幕無法顯示");
        assertThat(json.get("description").asText()).isEqualTo("開機後黑屏");
        assertThat(json.get("priority").asText()).isEqualTo("P2");
        assertThat(json.get("category").asText()).isEqualTo("NETWORK");
        assertThat(json.get("requestId").asText()).isEqualTo("req-9");
    }

    /** 欄位名稱為 camelCase，只含約定的欄位（architecture.md 5.2），不夾帶 Token 或其他資料。 */
    @Test
    void createdEvent_bodyContainsOnlyTheAgreedCamelCaseFields() throws IOException {
        publisher.publish(created("req-9"));

        JsonNode json = objectMapper.readTree(sentCreated().getBody());
        List<String> fields = new java.util.ArrayList<>();
        json.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).containsExactlyInAnyOrder(
                "eventId", "ticketId", "title", "description", "priority", "category", "requestId");
    }

    @Test
    void createdEvent_withoutRequestAndOptionalFields_sendsNullsAndOmitsHeader() throws IOException {
        publisher.publish(new TicketCreatedEvent(CREATED_EVENT_ID, 9L, "沒有分類", null, Priority.P3, null, null));

        Message message = sentCreated();
        assertThat(message.getMessageProperties().getHeaders()).doesNotContainKey("X-Request-Id");
        JsonNode json = objectMapper.readTree(message.getBody());
        assertThat(json.get("description").isNull()).isTrue();
        assertThat(json.get("category").isNull()).isTrue();
        assertThat(json.get("requestId").isNull()).isTrue();
    }

    /** 事件物件被誤寫進 log 時也不會帶出標題與描述。 */
    @Test
    void createdEvent_toString_omitsTitleAndDescription() {
        assertThat(created("req-9").toString())
                .contains(CREATED_EVENT_ID, "9")
                .doesNotContain("螢幕無法顯示", "開機後黑屏");
    }

    @Test
    void createdEvent_brokerFailure_propagatesToCaller() {
        doThrow(new AmqpConnectException(new java.net.ConnectException("refused")))
                .when(rabbitTemplate).send(any(String.class), any(String.class), any(Message.class));

        assertThatThrownBy(() -> publisher.publish(created("req-9"))).isInstanceOf(AmqpConnectException.class);
    }
}
