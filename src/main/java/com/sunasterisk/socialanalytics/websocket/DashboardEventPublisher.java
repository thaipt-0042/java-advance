package com.sunasterisk.socialanalytics.websocket;

import jakarta.jms.Topic;
import org.apache.activemq.artemis.api.jms.ActiveMQJMSClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.jms.JmsException;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Sends {@link DashboardEvent}s, once the transaction that published them commits, to the JMS topic
 * {@value #JMS_TOPIC}. Every instance receives them there ({@link DashboardEventRelay}) and pushes them to the
 * browsers connected to it on {@value #METRICS_TOPIC}: a browser gets every event whichever instance it is
 * connected to, and whichever instance recomputed the statistics or ran the job.
 *
 * <p>The send runs on {@value #EXECUTOR} (one thread), not on the thread that committed: that thread still holds
 * its database connection while the after-commit listeners run, and a broker that hangs would hold it up to the
 * send's timeout. An event only tells the page to reload: a send that fails, or that the full queue turns away, is
 * logged and dropped; the next event, or a reload, shows the change.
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

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void publish(DashboardEvent event) {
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
