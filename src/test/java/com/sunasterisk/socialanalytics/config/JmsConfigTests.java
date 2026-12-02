package com.sunasterisk.socialanalytics.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sunasterisk.socialanalytics.entity.RunStatus;
import com.sunasterisk.socialanalytics.service.StatsRefreshMessage;
import com.sunasterisk.socialanalytics.websocket.DashboardEvent;
import jakarta.jms.TextMessage;
import java.time.Instant;
import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.jms.support.converter.MessageConversionException;
import org.springframework.jms.support.converter.MessageConverter;

class JmsConfigTests {

    private final MessageConverter converter = new JmsConfig().jmsMessageConverter();

    @Test
    void readsTheMappedAlias() throws Exception {
        Object body = converter.fromMessage(message("stats-refresh",
                "{\"type\":\"METRICS_CHANGED\",\"fromDate\":\"2026-03-01\"}"));

        assertThat(body).isEqualTo(StatsRefreshMessage.metricsChanged(LocalDate.of(2026, 3, 1)));
    }

    @Test
    void readsTheDashboardEvents() throws Exception {
        assertThat(converter.fromMessage(message("dashboard-job-finished", """
                {"type": "JOB_FINISHED", "occurredAt": "2026-11-20T03:00:06Z", "runId": 7, "status": "PARTIAL",
                 "finishedAt": "2026-11-20T03:00:05Z"}
                """))).isEqualTo(new DashboardEvent.JobFinished(Instant.parse("2026-11-20T03:00:06Z"), 7,
                RunStatus.PARTIAL, Instant.parse("2026-11-20T03:00:05Z")));
        assertThat(converter.fromMessage(message("dashboard-stats-updated", """
                {"type": "STATS_UPDATED", "occurredAt": "2026-11-20T03:00:06Z", "fromDate": "2026-11-01",
                 "toDate": "2026-11-20"}
                """))).isEqualTo(new DashboardEvent.StatsUpdated(Instant.parse("2026-11-20T03:00:06Z"),
                LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 20)));
    }

    @Test
    void neverLoadsAClassNamedByTheMessage() throws Exception {
        // Anyone who can reach the broker could name any class on the classpath.
        Canary.created.set(0);

        assertThatThrownBy(() -> converter.fromMessage(message(Canary.class.getName(), "{}")))
                .isInstanceOf(MessageConversionException.class);
        assertThat(Canary.created).hasValue(0);
    }

    private static TextMessage message(String type, String text) throws Exception {
        TextMessage message = mock(TextMessage.class);
        when(message.getStringProperty("_type")).thenReturn(type);
        when(message.getText()).thenReturn(text);
        return message;
    }

    public static class Canary {

        static final AtomicInteger created = new AtomicInteger();

        public Canary() {
            created.incrementAndGet();
        }
    }
}
