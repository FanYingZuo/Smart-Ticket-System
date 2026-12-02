package com.smartticket.notification.messaging;

import com.smartticket.notification.config.EventTopology;
import com.smartticket.notification.service.PoisonMessageException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.support.ListenerExecutionFailedException;
import org.springframework.amqp.rabbit.retry.MessageRecoverer;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.regex.Pattern;

/**
 * 重試用完（或遇到毒訊息）後的處理：把原訊息連同失敗原因送到死信 exchange，進入死信佇列，之後不再處理。
 *
 * <ul>
 *   <li>原訊息內容與 header 原封不動；另加 {@code x-failure-reason}（本系統自訂文字）、
 *       {@code x-failure-type}（例外類別名稱）、{@code x-failed-at}。不放例外原文與堆疊，避免夾帶敏感資料。</li>
 *   <li>送到死信 exchange 失敗時，改丟 {@link AmqpRejectAndDontRequeueException}：訊息以 reject（不放回）處理，
 *       由主佇列的 x-dead-letter-* 設定由 broker 轉入死信佇列，仍不會遺失（只是少了失敗原因 header）。</li>
 *   <li>不自動重放死信佇列的訊息。</li>
 * </ul>
 */
public class DeadLetterRecoverer implements MessageRecoverer {

    private static final Logger LOG = LoggerFactory.getLogger(DeadLetterRecoverer.class);
    private static final String MDC_KEY = "requestId";
    private static final Pattern VALID_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final RabbitTemplate rabbitTemplate;
    private final Clock clock;
    private final int maxRetries;

    public DeadLetterRecoverer(RabbitTemplate rabbitTemplate, Clock clock, int maxRetries) {
        this.rabbitTemplate = rabbitTemplate;
        this.clock = clock;
        this.maxRetries = maxRetries;
    }

    @Override
    public void recover(Message message, Throwable cause) {
        MessageProperties properties = message.getMessageProperties();
        String previousRequestId = MDC.get(MDC_KEY);
        Object header = properties.getHeader(EventTopology.REQUEST_ID_HEADER);
        // 處理完畢後 MDC 已清掉；用訊息 header 的 request id 讓這筆紀錄也能被查到
        if (header instanceof String id && VALID_ID.matcher(id).matches()) {
            MDC.put(MDC_KEY, id);
        }
        try {
            Throwable failure = unwrap(cause);
            PoisonMessageException poison = findPoison(cause);
            String reason = poison != null
                    ? "訊息無法處理，未重試：" + poison.getMessage()
                    : "處理失敗，已重試 " + maxRetries + " 次仍失敗";

            properties.setHeader(EventTopology.FAILURE_REASON_HEADER, reason);
            properties.setHeader(EventTopology.FAILURE_TYPE_HEADER, failure.getClass().getSimpleName());
            properties.setHeader(EventTopology.FAILED_AT_HEADER, LocalDateTime.now(clock).toString());
            properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);

            try {
                rabbitTemplate.send(EventTopology.DEAD_LETTER_EXCHANGE, EventTopology.DEAD_LETTER_ROUTING_KEY,
                        message);
            } catch (RuntimeException ex) {
                LOG.error("訊息處理失敗，且無法送到死信 exchange，改以 reject 交給 broker 轉入死信佇列：messageId={} 原因={} 例外類型={} 發布例外類型={}",
                        properties.getMessageId(), reason, failure.getClass().getSimpleName(),
                        ex.getClass().getSimpleName());
                throw new AmqpRejectAndDontRequeueException("死信發布失敗");
            }
            LOG.error("訊息處理失敗，已移入死信佇列 {}：messageId={} 原因={} 例外類型={}",
                    EventTopology.DEAD_LETTER_QUEUE, properties.getMessageId(), reason,
                    failure.getClass().getSimpleName());
        } finally {
            if (previousRequestId != null) {
                MDC.put(MDC_KEY, previousRequestId);
            } else {
                MDC.remove(MDC_KEY);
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
