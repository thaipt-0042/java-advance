package com.sunasterisk.socialanalytics.job;

import com.sunasterisk.socialanalytics.messaging.StatsRefreshPublisher;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

/**
 * Sends again the statistics refresh events whose message could not be sent (broker down or restarting, or the send
 * queue full): they stay in {@code EVENT_PUBLICATION} until sent. Every minute by default
 * ({@code app.stats-refresh.resubmit-cron}), for events published at least
 * {@code app.stats-refresh.resubmit-older-than} ago, so an event still being sent is left alone. One instance at a
 * time (ShedLock), so an event is not sent twice by two instances; a message received twice would be harmless anyway,
 * recomputing is idempotent.
 *
 * <p>A resubmitted event goes through the send queue of {@link StatsRefreshPublisher}, so a run takes no more events
 * than the queue has room for; the rest wait for the next run. An event the queue turned away would stay marked
 * {@code RESUBMITTED}, which Spring Modulith never resubmits again. The few that can still end up so (a request
 * filling the queue at the same moment, a shutdown with sends queued) are marked failed after
 * {@code spring.modulith.events.staleness.resubmitted}, and the next run takes them.
 */
@Component
public class ResubmitStatsRefreshJob {

    static final String LOCK_NAME = "stats-refresh-resubmit";

    private final IncompleteEventPublications publications;
    private final ThreadPoolTaskExecutor sendExecutor;
    private final Clock clock;
    private final Duration olderThan;

    public ResubmitStatsRefreshJob(IncompleteEventPublications publications,
            @Qualifier(StatsRefreshPublisher.EXECUTOR) ThreadPoolTaskExecutor sendExecutor, Clock clock,
            @Value("${app.stats-refresh.resubmit-older-than}") Duration olderThan) {
        this.publications = publications;
        this.sendExecutor = sendExecutor;
        this.clock = clock;
        this.olderThan = olderThan;
    }

    @Scheduled(cron = "${app.stats-refresh.resubmit-cron}", zone = "${app.time-zone}")
    @SchedulerLock(name = LOCK_NAME, lockAtMostFor = "PT5M")
    public void resubmit() {
        // Spring Modulith dates publications with the same Clock bean.
        Instant publishedBefore = clock.instant().minus(olderThan);
        AtomicInteger room = new AtomicInteger(sendExecutor.getQueueCapacity() - sendExecutor.getQueueSize());
        // Modulith tests each publication in turn, just before marking it resubmitted and sending it.
        publications.resubmitIncompletePublications(publication ->
                publication.getPublicationDate().isBefore(publishedBefore) && room.getAndDecrement() > 0);
    }
}
