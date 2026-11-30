package com.sunasterisk.socialanalytics.messaging;

/** The queues of the statistics refresh messages ({@code docs/03-kien-truc.md}, section 5). */
public final class StatsRefreshQueues {

    /** Where {@code StatsRefreshMessage}s are sent and recomputed by {@link StatsRefreshListener}. */
    public static final String QUEUE = "analytics.stats-refresh";

    /** Where the broker moves a message that failed all its deliveries ({@link DeadLetterListener}). */
    public static final String DEAD_LETTER_QUEUE = "analytics.stats-refresh.dlq";

    private StatsRefreshQueues() {
    }
}
