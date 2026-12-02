package com.sunasterisk.socialanalytics.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.modulith.events.EventPublication;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

class ResubmitStatsRefreshJobTests {

    private static final Instant NOW = Instant.parse("2026-03-01T03:00:00Z");

    private final IncompleteEventPublications publications = mock(IncompleteEventPublications.class);
    private final ThreadPoolTaskExecutor sendExecutor = mock(ThreadPoolTaskExecutor.class);

    @Test
    void resubmitsTheEventsOlderThanTheConfiguredAge() {
        when(sendExecutor.getQueueCapacity()).thenReturn(50);

        Predicate<EventPublication> filter = resubmitFilter();

        assertThat(filter.test(publishedAt(NOW.minusSeconds(61)))).isTrue();
        assertThat(filter.test(publishedAt(NOW.minusSeconds(59)))).as("may still be being sent").isFalse();
    }

    @Test
    void takesNoMoreEventsThanTheSendQueueHasRoomFor() {
        when(sendExecutor.getQueueCapacity()).thenReturn(50);
        when(sendExecutor.getQueueSize()).thenReturn(47);

        Predicate<EventPublication> filter = resubmitFilter();

        List<EventPublication> old = List.of(publishedAt(NOW.minusSeconds(300)), publishedAt(NOW.minusSeconds(200)),
                publishedAt(NOW.minusSeconds(100)), publishedAt(NOW.minusSeconds(90)));
        assertThat(old.stream().filter(filter)).as("3 places left in the queue").hasSize(3);
    }

    @SuppressWarnings("unchecked")
    private Predicate<EventPublication> resubmitFilter() {
        new ResubmitStatsRefreshJob(publications, sendExecutor, Clock.fixed(NOW, ZoneOffset.UTC),
                Duration.ofMinutes(1)).resubmit();
        ArgumentCaptor<Predicate<EventPublication>> filter = ArgumentCaptor.forClass(Predicate.class);
        verify(publications).resubmitIncompletePublications(filter.capture());
        return filter.getValue();
    }

    private static EventPublication publishedAt(Instant instant) {
        EventPublication publication = mock(EventPublication.class);
        when(publication.getPublicationDate()).thenReturn(instant);
        return publication;
    }
}
