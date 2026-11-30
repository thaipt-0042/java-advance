package com.sunasterisk.socialanalytics.job;

import com.sunasterisk.socialanalytics.config.properties.MetricsJobProperties;
import com.sunasterisk.socialanalytics.service.metrics.MetricUpdateService;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * {@code updateSocialMetricsJob}: the hourly entry point of the metrics job ({@code app.metrics-job.cron}, in the
 * application time zone). Only schedules and locks; the work is in {@link MetricUpdateService}. When another run
 * holds the lock (manual run, or another instance), ShedLock skips this turn.
 *
 * <p>The lock is kept at least 30 seconds, even when the run is done sooner: the cron fires on each instance's own
 * clock, so an instance whose clock is behind would otherwise start a second run in the same hour once the first
 * has released the lock. In exchange, a manual run in the 30 seconds after a scheduled one gets 409.
 */
@Component
public class UpdateSocialMetricsJob {

    private final MetricUpdateService metricUpdateService;

    public UpdateSocialMetricsJob(MetricUpdateService metricUpdateService) {
        this.metricUpdateService = metricUpdateService;
    }

    @Scheduled(cron = "${app.metrics-job.cron}", zone = "${app.time-zone}")
    @SchedulerLock(name = MetricsJobProperties.LOCK_NAME, lockAtLeastFor = "PT30S")
    public void updateSocialMetricsJob() {
        metricUpdateService.runScheduled();
    }
}
