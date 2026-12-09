package com.smartticket.aiassist.jev;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;

/** 監聽器只取出內容與 X-Request-Id header 交給處理器（architecture.md 4.2、5.2）；header 不是字串時視為沒有。 */
class TicketCreatedListenerTest {

    private static final byte[] BODY = "{}".getBytes(StandardCharsets.UTF_8);

    private final TicketCreatedHandler handler = mock(TicketCreatedHandler.class);
    private final TicketCreatedListener listener = new TicketCreatedListener(handler);

    private static Message message(Object requestIdHeader) {
        MessageProperties properties = new MessageProperties();
        if (requestIdHeader != null) {
            properties.setHeader("X-Request-Id", requestIdHeader);
        }
        return new Message(BODY, properties);
    }

    @Test
    void passesBodyAndRequestIdHeader() {
        listener.onMessage(message("req-1"));

        verify(handler).handle(BODY, "req-1");
    }

    @Test
    void missingHeader_passesNull() {
        listener.onMessage(message(null));

        verify(handler).handle(BODY, null);
    }

    @Test
    void nonStringHeader_passesNull() {
        listener.onMessage(message(12345));

        verify(handler).handle(BODY, null);
    }
}
