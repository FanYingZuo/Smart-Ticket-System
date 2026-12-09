package com.smartticket.aiassist.messaging;

import com.smartticket.aiassist.web.RequestIdValve;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.retry.MessageRecoverer;
import org.springframework.amqp.rabbit.support.ListenerExecutionFailedException;

/**
 * 重試用完（或遇到毒訊息）後，把原訊息連同失敗原因送到死信 exchange，進入死信佇列，之後不再處理（architecture.md 5.2、第 7 節）。
 * <ul>
 *   <li>原訊息內容與 header 原封不動；另加 x-failure-reason、x-failure-type（例外類別名稱）、x-failed-at。
 *       不放例外原文與堆疊。</li>
 *   <li>送到死信 exchange 失敗時改丟 {@link AmqpRejectAndDontRequeueException}，由主佇列的 x-dead-letter-* 由 broker 轉入死信佇列。</li>
 *   <li>不自動重放死信佇列的訊息。log 只記 messageId、失敗原因與例外類型，不記訊息內容。</li>
 * </ul>
 */
public class DeadLetterRecoverer implements MessageRecoverer {

    public static final String FAILURE_REASON_HEADER = "x-failure-reason";
    public static final String FAILURE_TYPE_HEADER = "x-failure-type";
    public static final String FAILED_AT_HEADER = "x-failed-at";

    private static final Logger LOG = LoggerFactory.getLogger(DeadLetterRecoverer.class);
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Taipei");

    private final RabbitTemplate rabbitTemplate;
    private final String deadLetterExchange;
    private final String deadLetterRoutingKey;
    private final String deadLetterQueue;

    /** @param deadLetterQueue 只用於 log 文字 */
    public DeadLetterRecoverer(RabbitTemplate rabbitTemplate, String deadLetterExchange,
                               String deadLetterRoutingKey, String deadLetterQueue) {
        this.rabbitTemplate = rabbitTemplate;
        this.deadLetterExchange = deadLetterExchange;
        this.deadLetterRoutingKey = deadLetterRoutingKey;
        this.deadLetterQueue = deadLetterQueue;
    }

    @Override
    public void recover(Message message, Throwable cause) {
        MessageProperties properties = message.getMessageProperties();
        String previousRequestId = MDC.get(RequestIdValve.MDC_KEY);
        String requestId = MessageIds.validOrNull(properties.getHeader(RequestIdValve.HEADER_NAME));
        if (requestId != null) {
            MDC.put(RequestIdValve.MDC_KEY, requestId);
        }
        try {
            Throwable failure = unwrap(cause);
            PoisonMessageException poison = findPoison(cause);
            String reason = poison != null
                    ? "訊息無法處理，未重試：" + poison.getMessage()
                    : "處理失敗，已重試 " + ConsumerRetry.MAX_RETRIES + " 次仍失敗";
            String messageId = MessageIds.validOrNull(properties.getMessageId());

            properties.setHeader(FAILURE_REASON_HEADER, reason);
            properties.setHeader(FAILURE_TYPE_HEADER, failure.getClass().getSimpleName());
            properties.setHeader(FAILED_AT_HEADER, ZonedDateTime.now(BUSINESS_ZONE).toLocalDateTime().toString());
            properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);

            try {
                rabbitTemplate.send(deadLetterExchange, deadLetterRoutingKey, message);
            } catch (RuntimeException ex) {
                LOG.error("訊息處理失敗，且無法送到死信 exchange，改以 reject 交給 broker 轉入死信佇列 {}：messageId={} 原因={} 例外類型={} 發布例外類型={}",
                        deadLetterQueue, messageId, reason, failure.getClass().getSimpleName(),
                        ex.getClass().getSimpleName());
                throw new AmqpRejectAndDontRequeueException("死信發布失敗");
            }
            LOG.error("訊息處理失敗，已移入死信佇列 {}：messageId={} 原因={} 例外類型={}",
                    deadLetterQueue, messageId, reason, failure.getClass().getSimpleName());
        } finally {
            if (previousRequestId != null) {
                MDC.put(RequestIdValve.MDC_KEY, previousRequestId);
            } else {
                MDC.remove(RequestIdValve.MDC_KEY);
            }
        }
    }

    /** 去掉框架包裝用的外層例外，取得實際失敗的例外。 */
    private static Throwable unwrap(Throwable cause) {
        Throwable current = cause;
        while ((current instanceof ListenerExecutionFailedException) && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private static PoisonMessageException findPoison(Throwable cause) {
        for (Throwable current = cause; current != null; current = current.getCause()) {
            if (current instanceof PoisonMessageException poison) {
                return poison;
            }
        }
        return null;
    }
}
