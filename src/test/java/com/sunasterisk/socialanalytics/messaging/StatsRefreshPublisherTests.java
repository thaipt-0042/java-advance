package com.sunasterisk.socialanalytics.messaging;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import com.sunasterisk.socialanalytics.service.StatsRefreshMessage;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.jms.UncategorizedJmsException;
import org.springframework.jms.core.JmsTemplate;

class StatsRefreshPublisherTests {

    @Test
    void anUnreachableBrokerIsThrownSoTheStoredEventStaysToBeSentAgain() {
        // After the commit: the caller never sees it (StatsMessagingTests), Spring Modulith keeps the event.
        JmsTemplate jmsTemplate = mock(JmsTemplate.class);
        doThrow(new UncategorizedJmsException("broker down")).when(jmsTemplate)
                .convertAndSend(eq(StatsRefreshQueues.QUEUE), any(Object.class));

        assertThatThrownBy(() -> new StatsRefreshPublisher(jmsTemplate)
                .send(StatsRefreshMessage.metricsChanged(LocalDate.of(2026, 3, 1))))
                .isInstanceOf(UncategorizedJmsException.class);
    }
}
