package com.sunasterisk.socialanalytics.service;

import java.time.LocalDate;
import org.jspecify.annotations.Nullable;

/**
 * Body of a message on the statistics refresh queue ({@code messaging.StatsRefreshQueues}): recompute the
 * statistics from {@code fromDate} (a day in the application time zone) to today. Only ids and a date: no post data,
 * no token. Also published as a Spring event inside the transaction that made the change;
 * {@code messaging.StatsRefreshPublisher} sends it once that transaction commits.
 *
 * @param batchId the import ({@link StatsRefreshType#IMPORT_COMPLETED})
 * @param runId the job run ({@link StatsRefreshType#METRICS_UPDATED})
 */
public record StatsRefreshMessage(StatsRefreshType type, LocalDate fromDate, @Nullable Long batchId,
        @Nullable Long runId) {

    public static StatsRefreshMessage importCompleted(long batchId, LocalDate fromDate) {
        return new StatsRefreshMessage(StatsRefreshType.IMPORT_COMPLETED, fromDate, batchId, null);
    }

    public static StatsRefreshMessage metricsUpdated(long runId, LocalDate fromDate) {
        return new StatsRefreshMessage(StatsRefreshType.METRICS_UPDATED, fromDate, null, runId);
    }

    public static StatsRefreshMessage metricsChanged(LocalDate fromDate) {
        return new StatsRefreshMessage(StatsRefreshType.METRICS_CHANGED, fromDate, null, null);
    }
}
