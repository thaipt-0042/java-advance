package com.sunasterisk.socialanalytics.messaging;

import com.sunasterisk.socialanalytics.service.StatsRefreshMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Sends a {@link StatsRefreshMessage} to the queue once the transaction that published it has committed: a rolled
 * back change sends nothing, and the listener never reads data that isn't committed yet. Every publisher runs in a
 * transaction ({@code StatsChanges}); an event published outside one is not sent.
 *
 * <p>Spring Modulith stores the event in {@code EVENT_PUBLICATION} within that transaction and deletes it once this
 * method returns. If the broker can't be reached, the error is thrown here, after the commit: the change stays
 * committed, the caller gets no error, and the stored event is sent again by {@code ResubmitStatsRefreshJob}.
 */
@Component
public class StatsRefreshPublisher {

    private static final Logger log = LoggerFactory.getLogger(StatsRefreshPublisher.class);

    private final JmsTemplate jmsTemplate;

    public StatsRefreshPublisher(JmsTemplate jmsTemplate) {
        this.jmsTemplate = jmsTemplate;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void send(StatsRefreshMessage message) {
        jmsTemplate.convertAndSend(StatsRefreshQueues.QUEUE, message);
        log.debug("Sent {}", message);
    }
}
