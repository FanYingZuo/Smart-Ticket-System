package com.smartticket.ticket.messaging;

import com.smartticket.ticket.config.BusinessTimeZone;
import com.smartticket.ticket.event.TicketEventTopology;
import com.smartticket.ticket.web.RequestIdValve;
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

import java.time.Clock;

/**
 * 重試用完（或遇到毒訊息）後的處理，比照 notification-service：把原訊息連同失敗原因送到死信 exchange，
 * 進入死信佇列，之後不再處理。目的地由建構子指定，每個消費的佇列各用一個實例。
 *
 * <ul>
 *   <li>原訊息內容與 header 原封不動；另加 {@code x-failure-reason}（本系統自訂文字）、
 *       {@code x-failure-type}（例外類別名稱）、{@code x-failed-at}（Asia/Taipei 當地時間）。
 *       不放例外原文與堆疊，避免夾帶敏感資料。</li>
 *   <li>送到死信 exchange 失敗時，改丟 {@link AmqpRejectAndDontRequeueException}：訊息以 reject（不放回）處理，
 *       由主佇列的 x-dead-letter-* 設定由 broker 轉入死信佇列，仍不會遺失（只是少了失敗原因 header）。</li>
 *   <li>不自動重放死信佇列的訊息。</li>
 *   <li>log 只記 messageId、失敗原因與例外類型，不記訊息內容（architecture.md 4.2、5.2）。</li>
 * </ul>
 */
public class DeadLetterRecoverer implements MessageRecoverer {

    /** 死信訊息 header：失敗原因（本系統自訂文字，不含例外原文） */
    public static final String FAILURE_REASON_HEADER = "x-failure-reason";
    /** 死信訊息 header：失敗的例外類型（只有類別名稱） */
    public static final String FAILURE_TYPE_HEADER = "x-failure-type";
    /** 死信訊息 header：進入死信佇列的時間（Asia/Taipei，ISO-8601） */
    public static final String FAILED_AT_HEADER = "x-failed-at";

    private static final Logger LOG = LoggerFactory.getLogger(DeadLetterRecoverer.class);

    private final RabbitTemplate rabbitTemplate;
    private final Clock clock;
    private final int maxRetries;
    private final String deadLetterExchange;
    private final String deadLetterRoutingKey;
    private final String deadLetterQueue;

    /**
     * @param deadLetterQueue 只用於 log 文字：死信 routing key 綁定的佇列名稱
     */
    public DeadLetterRecoverer(RabbitTemplate rabbitTemplate, Clock clock, int maxRetries,
                               String deadLetterExchange, String deadLetterRoutingKey, String deadLetterQueue) {
        this.rabbitTemplate = rabbitTemplate;
        this.clock = clock;
        this.maxRetries = maxRetries;
        this.deadLetterExchange = deadLetterExchange;
        this.deadLetterRoutingKey = deadLetterRoutingKey;
        this.deadLetterQueue = deadLetterQueue;
    }

    @Override
    public void recover(Message message, Throwable cause) {
        MessageProperties properties = message.getMessageProperties();
        String previousRequestId = MDC.get(RequestIdValve.MDC_KEY);
        // 處理完畢後 MDC 已清掉；用訊息 header 的 request id 讓這筆紀錄也能被查到
        String requestId = MessageIds.validOrNull(properties.getHeader(TicketEventTopology.REQUEST_ID_HEADER));
        if (requestId != null) {
            MDC.put(RequestIdValve.MDC_KEY, requestId);
        }
        try {
            Throwable failure = unwrap(cause);
            PoisonMessageException poison = findPoison(cause);
            String reason = poison != null
                    ? "訊息無法處理，未重試：" + poison.getMessage()
                    : "處理失敗，已重試 " + maxRetries + " 次仍失敗";
            // messageId 來自訊息，格式不合法時不寫進 log
            String messageId = MessageIds.validOrNull(properties.getMessageId());

            properties.setHeader(FAILURE_REASON_HEADER, reason);
            properties.setHeader(FAILURE_TYPE_HEADER, failure.getClass().getSimpleName());
            properties.setHeader(FAILED_AT_HEADER, BusinessTimeZone.now(clock).toString());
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
