package com.sunasterisk.socialanalytics.job;

import java.time.Duration;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Sends again the statistics refresh events whose message could not be sent (broker down or restarting): they stay
 * in {@code EVENT_PUBLICATION} until sent. Every minute by default ({@code app.stats-refresh.resubmit-cron}), for
 * events at least {@code app.stats-refresh.resubmit-older-than} old, so an event still being sent is left alone.
 * One instance at a time (ShedLock), so an event is not sent twice by two instances; a message received twice would
 * be harmless anyway, recomputing is idempotent.
 */
@Component
public class ResubmitStatsRefreshJob {

    static final String LOCK_NAME = "stats-refresh-resubmit";

    private final IncompleteEventPublications publications;
    private final Duration olderThan;

    public ResubmitStatsRefreshJob(IncompleteEventPublications publications,
            @Value("${app.stats-refresh.resubmit-older-than}") Duration olderThan) {
        this.publications = publications;
        this.olderThan = olderThan;
    }

    @Scheduled(cron = "${app.stats-refresh.resubmit-cron}", zone = "${app.time-zone}")
    @SchedulerLock(name = LOCK_NAME, lockAtMostFor = "PT5M")
    public void resubmit() {
        publications.resubmitIncompletePublicationsOlderThan(olderThan);
    }
}
