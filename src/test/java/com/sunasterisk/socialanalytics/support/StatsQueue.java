package com.sunasterisk.socialanalytics.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.sunasterisk.socialanalytics.messaging.StatsRefreshQueues;
import java.time.Duration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jms.core.JmsTemplate;

/**
 * The statistics queue is shared by every test and handled one message at a time (exclusive queue). Tests that
 * edit old snapshots leave refreshes of hundreds of days behind them (seconds each on a slow CI machine), so a test
 * waiting for its own message first lets those go, then times only its own. A refresh may also still wait to be
 * sent (the send runs after commit on its own thread): its event is in {@code EVENT_PUBLICATION} until then.
 */
public final class StatsQueue {

    private StatsQueue() {
    }

    public static void awaitDrained(JmsTemplate jmsTemplate, JdbcTemplate jdbcTemplate) throws InterruptedException {
        long start = System.nanoTime();
        while (jdbcTemplate.queryForObject("select count(*) from EVENT_PUBLICATION", Long.class) > 0) {
            assertThat(Duration.ofNanos(System.nanoTime() - start)).as("statistics refreshes sent")
                    .isLessThan(Duration.ofMinutes(1));
            Thread.sleep(50);
        }
        while (Boolean.TRUE.equals(jmsTemplate.browse(StatsRefreshQueues.QUEUE,
                (session, browser) -> browser.getEnumeration().hasMoreElements()))) {
            assertThat(Duration.ofNanos(System.nanoTime() - start)).as("statistics queue drained")
                    .isLessThan(Duration.ofMinutes(5));
            Thread.sleep(200);
        }
    }
}
