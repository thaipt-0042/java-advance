package com.sunasterisk.socialanalytics.websocket;

import jakarta.jms.Topic;
import org.apache.activemq.artemis.api.jms.ActiveMQJMSClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.jms.JmsException;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Sends {@link DashboardEvent}s, once the transaction that published them commits, to the JMS topic
 * {@value #JMS_TOPIC}. Every instance receives them there ({@link DashboardEventRelay}) and pushes them to the
 * browsers connected to it on {@value #METRICS_TOPIC}: a browser gets every event whichever instance it is
 * connected to, and whichever instance recomputed the statistics or ran the job.
 *
 * <p>The send runs on {@value #EXECUTOR} (one thread), not on the thread that committed: that thread still holds
 * its database connection after the commit, and a broker that hangs would hold it up to the send's timeout. An
 * event only tells the page to reload: a send that fails, or that the full queue turns away, is logged and dropped;
 * the next event, or a reload, shows the change.
 *
 * <p>A plain {@code @EventListener} that waits for the commit itself, as {@code @TransactionalEventListener(phase =
 * AFTER_COMMIT, fallbackExecution = true)} would (same checks, run in {@code afterCompletion} once committed), but
 * that Spring Modulith doesn't track: Modulith stores the event of every after-commit transactional listener in
 * {@code EVENT_PUBLICATION} and updates it around the listener, in new transactions, while the committing thread
 * still holds its connection. For a hint that is dropped on failure, that was two writes and a second connection
 * per commit for nothing: with as many committing threads as pool connections, every commit waited for the pool's
 * timeout.
 */
@Component
public class DashboardEventPublisher {

    /** The only destination clients subscribe to. */
    public static final String METRICS_TOPIC = "/topic/metrics";

    /** JMS topic that carries the events to every instance. */
    public static final String JMS_TOPIC = "analytics.dashboard-events";

    /** Executor bean of the sends. */
    public static final String EXECUTOR = "dashboardEventSendExecutor";

    static final Topic TOPIC = ActiveMQJMSClient.createTopic(JMS_TOPIC);

    private static final Logger log = LoggerFactory.getLogger(DashboardEventPublisher.class);

    private final JmsTemplate jmsTemplate;
    private final TaskExecutor executor;

    public DashboardEventPublisher(JmsTemplate jmsTemplate, @Qualifier(EXECUTOR) TaskExecutor executor) {
        this.jmsTemplate = jmsTemplate;
        this.executor = executor;
    }

    @EventListener
    public void publish(DashboardEvent event) {
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == STATUS_COMMITTED) {
                        submit(event);
                    }
                }
            });
        } else {
            submit(event);
        }
    }

    private void submit(DashboardEvent event) {
        try {
            executor.execute(() -> send(event));
        } catch (TaskRejectedException ex) {
            log.warn("Dropped {}: the queue of {} is full", event, EXECUTOR);
        }
    }

    private void send(DashboardEvent event) {
        try {
            jmsTemplate.convertAndSend(TOPIC, event);
            log.debug("Sent {}", event);
        } catch (JmsException ex) {
            log.warn("Could not send {} to {}", event, JMS_TOPIC, ex);
        }
    }
}
