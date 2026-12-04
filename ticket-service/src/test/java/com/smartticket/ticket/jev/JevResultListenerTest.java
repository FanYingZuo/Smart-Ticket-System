package com.smartticket.ticket.jev;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class JevResultListenerTest {

    private final JevResultHandler handler = mock(JevResultHandler.class);
    private final JevResultListener listener = new JevResultListener(handler);

    @Test
    void passesBodyAndRequestIdHeaderToHandler() {
        MessageProperties properties = new MessageProperties();
        properties.setHeader("X-Request-Id", "req-1");
        byte[] body = "{}".getBytes();

        listener.onMessage(new Message(body, properties));

        verify(handler).handle(body, "req-1");
    }

    @Test
    void missingOrNonTextHeader_isPassedAsNull() {
        byte[] body = "{}".getBytes();
        listener.onMessage(new Message(body, new MessageProperties()));
        MessageProperties numeric = new MessageProperties();
        numeric.setHeader("X-Request-Id", 123);
        listener.onMessage(new Message(body, numeric));

        verify(handler, times(2)).handle(body, null);
    }
}
