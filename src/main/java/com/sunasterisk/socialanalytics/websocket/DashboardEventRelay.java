package com.sunasterisk.socialanalytics.websocket;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jms.annotation.JmsListener;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

/**
 * Pushes the {@link DashboardEvent}s of the JMS topic {@value DashboardEventPublisher#JMS_TOPIC}, sent by any
 * instance (this one included), to the browsers connected to this instance on
 * {@value DashboardEventPublisher#METRICS_TOPIC} (Spring's simple broker, in memory). Each instance has its own
 * non-durable subscription to the topic, so each receives every event, through one consumer, so each pushes it
 * once. Nothing is delivered again: a failure to push is logged, and the next event or a reload shows the change.
 */
@Component
public class DashboardEventRelay {

    /** Listener container factory of the topic ({@code JmsConfig}). */
    public static final String LISTENER_FACTORY = "dashboardEventListenerFactory";

    private static final Logger log = LoggerFactory.getLogger(DashboardEventRelay.class);

    private final SimpMessagingTemplate messagingTemplate;

    public DashboardEventRelay(SimpMessagingTemplate messagingTemplate) {
        this.messagingTemplate = messagingTemplate;
    }

    @JmsListener(destination = DashboardEventPublisher.JMS_TOPIC, containerFactory = LISTENER_FACTORY)
    public void push(DashboardEvent event) {
        try {
            messagingTemplate.convertAndSend(DashboardEventPublisher.METRICS_TOPIC, event);
            log.debug("Pushed {}", event);
        } catch (MessagingException ex) {
            log.warn("Could not push {} to {}", event, DashboardEventPublisher.METRICS_TOPIC, ex);
        }
    }
}
