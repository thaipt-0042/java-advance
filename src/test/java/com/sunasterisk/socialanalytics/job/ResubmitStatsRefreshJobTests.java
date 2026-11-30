package com.sunasterisk.socialanalytics.job;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.modulith.events.IncompleteEventPublications;

class ResubmitStatsRefreshJobTests {

    @Test
    void resubmitsTheEventsOlderThanTheConfiguredAge() {
        IncompleteEventPublications publications = mock(IncompleteEventPublications.class);

        new ResubmitStatsRefreshJob(publications, Duration.ofMinutes(1)).resubmit();

        verify(publications).resubmitIncompletePublicationsOlderThan(Duration.ofMinutes(1));
    }
}
