package com.sunasterisk.socialanalytics.messaging;

import com.sunasterisk.socialanalytics.service.StatsRefreshMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Sends a {@link StatsRefreshMessage} to the queue once the transaction that published it has committed: a rolled
 * back change sends nothing, and the listener never reads data that isn't committed yet. Every publisher runs in a
 * transaction ({@code StatsChanges}); an event published outside one is not sent.
 *
 * <p>Spring Modulith stores the event in {@code EVENT_PUBLICATION} within that transaction and deletes it once this
 * method returns. The send runs on {@value #EXECUTOR} (one thread, a small queue; {@code AsyncConfig}), not on the
 * request thread: the request gives its database connection back right after the commit, and Modulith's own
 * writes around the send (state before, delete after, each in a new transaction) take one connection at a time,
 * whatever the number of requests. A send that fails (broker down or hanging, {@code callTimeout}), or that the full
 * queue turns away, leaves the event stored; {@code ResubmitStatsRefreshJob} sends it again.
 */
@Component
public class StatsRefreshPublisher {

    /** Executor bean of the sends. */
    public static final String EXECUTOR = "statsRefreshSendExecutor";

    private static final Logger log = LoggerFactory.getLogger(StatsRefreshPublisher.class);

    private final JmsTemplate jmsTemplate;

    public StatsRefreshPublisher(JmsTemplate jmsTemplate) {
        this.jmsTemplate = jmsTemplate;
    }

    @Async(EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void send(StatsRefreshMessage message) {
        jmsTemplate.convertAndSend(StatsRefreshQueues.QUEUE, message);
        log.debug("Sent {}", message);
    }
}
