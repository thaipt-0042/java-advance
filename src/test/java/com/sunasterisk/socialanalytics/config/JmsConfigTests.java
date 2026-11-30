package com.sunasterisk.socialanalytics.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sunasterisk.socialanalytics.messaging.StatsRefreshMessage;
import jakarta.jms.TextMessage;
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
