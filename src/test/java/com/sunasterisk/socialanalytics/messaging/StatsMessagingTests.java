package com.sunasterisk.socialanalytics.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.sunasterisk.socialanalytics.job.ResubmitStatsRefreshJob;

import com.sunasterisk.socialanalytics.service.StatsChanges;
import com.sunasterisk.socialanalytics.service.StatsRefreshMessage;
import com.sunasterisk.socialanalytics.support.StatsQueue;
import com.sunasterisk.socialanalytics.support.TestcontainersConfiguration;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jms.UncategorizedJmsException;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.modulith.events.EventPublication;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.modulith.events.config.StalenessProperties;
import org.springframework.modulith.events.core.EventPublicationRegistry;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Messages on a real broker (Artemis in Testcontainers, with the redelivery settings of docker-compose). */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class StatsMessagingTests {

    @MockitoSpyBean
    private JmsTemplate jmsTemplate;

    @Autowired
    private StatsChanges statsChanges;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private IncompleteEventPublications incompletePublications;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    @Qualifier(StatsRefreshPublisher.EXECUTOR)
    private ThreadPoolTaskExecutor sendExecutor;

    @Autowired
    private Clock clock;

    @Autowired
    private EventPublicationRegistry registry;

    @Autowired
    private StalenessProperties staleness;

    private TransactionTemplate transaction;

    @BeforeEach
    void setUp() {
        transaction = new TransactionTemplate(transactionManager);
        clearInvocations(jmsTemplate);
    }

    @Test
    void sentOnlyAfterTheTransactionCommits() {
        Instant capturedAt = Instant.parse("2026-03-01T18:00:00Z");

        transaction.executeWithoutResult(status -> {
            statsChanges.snapshotsChanged(capturedAt);
            // Still inside the transaction: nothing sent yet.
            verify(jmsTemplate, never()).convertAndSend(eq(StatsRefreshQueues.QUEUE), any(Object.class));
        });

        // 18:00 UTC is 01:00 the next day in Vietnam. Sent on the send thread, so shortly after the commit.
        verify(jmsTemplate, timeout(5000)).convertAndSend(StatsRefreshQueues.QUEUE,
                StatsRefreshMessage.metricsChanged(LocalDate.of(2026, 3, 2)));
    }

    @Test
    void theCommitDoesNotWaitForTheSend() throws Exception {
        Instant capturedAt = Instant.parse("2001-08-01T03:00:00Z");
        StatsRefreshMessage expected = StatsRefreshMessage.metricsChanged(LocalDate.of(2001, 8, 1));
        // A broker that hangs: the send doesn't return until released.
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<String> sendThread = new AtomicReference<>();
        doAnswer(invocation -> {
            sendThread.set(Thread.currentThread().getName());
            release.await(30, TimeUnit.SECONDS);
            return null;
        }).when(jmsTemplate).convertAndSend(StatsRefreshQueues.QUEUE, expected);

        try {
            long start = System.nanoTime();
            transaction.executeWithoutResult(status -> statsChanges.snapshotsChanged(capturedAt));
            Duration commit = Duration.ofNanos(System.nanoTime() - start);

            await("send started", () -> sendThread.get() != null);
            assertThat(sendThread.get()).startsWith("stats-refresh-send-");
            assertThat(commit).as("commit while the send hangs").isLessThan(Duration.ofSeconds(2));
            // Spring Modulith marks the event completed (deletes it) only once the send returns.
            assertThat(publications("2001-08-01")).as("kept while the send hangs").isEqualTo(1);
        } finally {
            release.countDown();
        }
        await("deleted once sent", () -> publications("2001-08-01") == 0);
    }

    @Test
    void aSendThatFailsIsKeptWithTheCommittedChangeAndSentWhenResubmitted() {
        // A day of its own, so this test's publication is told apart from the others'. Neither send reaches the
        // broker: a refresh from 2001 would recompute thousands of days and hold up the queue for the next tests.
        Instant capturedAt = Instant.parse("2001-07-01T03:00:00Z");
        StatsRefreshMessage expected = StatsRefreshMessage.metricsChanged(LocalDate.of(2001, 7, 1));
        doThrow(new UncategorizedJmsException("broker down")).doNothing().when(jmsTemplate)
                .convertAndSend(StatsRefreshQueues.QUEUE, expected);

        // The broker is down at commit: the change still commits and the caller gets no error.
        assertThatCode(() -> transaction.executeWithoutResult(status -> statsChanges.snapshotsChanged(capturedAt)))
                .doesNotThrowAnyException();
        await("send failed", () -> "FAILED".equals(status("2001-07-01")));
        assertThat(publications("2001-07-01")).as("kept to be sent again").isEqualTo(1);

        incompletePublications.resubmitIncompletePublicationsOlderThan(Duration.ZERO);

        verify(jmsTemplate, timeout(5000).times(2)).convertAndSend(StatsRefreshQueues.QUEUE, expected);
        await("deleted once sent", () -> publications("2001-07-01") == 0);
    }

    @Test
    void aResubmitTakesNoMoreEventsThanTheSendQueueHasRoomFor() throws Exception {
        awaitNoPublications();
        // More failed events than the queue holds, each of its own day in 2002 (none reaches the broker).
        int events = sendExecutor.getQueueCapacity() + 5;
        doThrow(new UncategorizedJmsException("broker down")).when(jmsTemplate)
                .convertAndSend(eq(StatsRefreshQueues.QUEUE), any(StatsRefreshMessage.class));
        for (int i = 0; i < events; i++) {
            Instant capturedAt = Instant.parse("2002-01-01T03:00:00Z").plus(Duration.ofDays(i));
            transaction.executeWithoutResult(status -> statsChanges.snapshotsChanged(capturedAt));
        }
        await("all sends failed", () -> statusCount("2002-", "FAILED") == events);

        // The broker is back, but the send thread is held up by another send: the queue is all the room there is.
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch holding = new CountDownLatch(1);
        StatsRefreshMessage holder = StatsRefreshMessage.metricsChanged(LocalDate.of(2003, 1, 1));
        doAnswer(invocation -> {
            if (holder.equals(invocation.getArgument(1))) {
                holding.countDown();
                release.await(30, TimeUnit.SECONDS);
            }
            return null;
        }).when(jmsTemplate).convertAndSend(eq(StatsRefreshQueues.QUEUE), any(StatsRefreshMessage.class));
        ResubmitStatsRefreshJob job = new ResubmitStatsRefreshJob(incompletePublications, sendExecutor, clock,
                Duration.ZERO);
        try {
            transaction.executeWithoutResult(status ->
                    statsChanges.snapshotsChanged(Instant.parse("2003-01-01T03:00:00Z")));
            assertThat(holding.await(5, TimeUnit.SECONDS)).as("send thread held up").isTrue();

            job.resubmit();

            assertThat(statusCount("2002-", "RESUBMITTED")).as("queued").isEqualTo(sendExecutor.getQueueCapacity());
            assertThat(statusCount("2002-", "FAILED")).as("left for the next run").isEqualTo(5);
        } finally {
            release.countDown();
        }
        await("queued ones sent", () -> publications("2002-") == 5);

        job.resubmit();

        await("all sent", () -> publications("2002-") == 0 && publications("2003-01-01") == 0);
    }

    @Test
    void aResubmittedEventTheQueueTurnedAwayIsMarkedStaleAndResubmitted() {
        Instant capturedAt = Instant.parse("2001-09-01T03:00:00Z");
        StatsRefreshMessage expected = StatsRefreshMessage.metricsChanged(LocalDate.of(2001, 9, 1));
        doThrow(new UncategorizedJmsException("broker down")).doNothing().when(jmsTemplate)
                .convertAndSend(StatsRefreshQueues.QUEUE, expected);
        transaction.executeWithoutResult(status -> statsChanges.snapshotsChanged(capturedAt));
        await("send failed", () -> "FAILED".equals(status("2001-09-01")));
        // As left by a resubmission the full queue turned away (or a shutdown with it queued), 11 minutes ago.
        jdbcTemplate.update("update EVENT_PUBLICATION set STATUS = 'RESUBMITTED', LAST_RESUBMISSION_DATE = ? "
                + "where SERIALIZED_EVENT like ?", Timestamp.from(clock.instant().minus(Duration.ofMinutes(11))),
                like("2001-09-01"));

        incompletePublications.resubmitIncompletePublicationsOlderThan(Duration.ZERO);
        verify(jmsTemplate, after(500).times(1)).convertAndSend(StatsRefreshQueues.QUEUE, expected);
        assertThat(status("2001-09-01")).as("Modulith skips it").isEqualTo("RESUBMITTED");

        // What the staleness monitor runs every spring.modulith.events.staleness.check-interval.
        assertThat(staleness.getStaleness(EventPublication.Status.RESUBMITTED)).isEqualTo(Duration.ofMinutes(10));
        registry.markStalePublicationsFailed(staleness);
        assertThat(status("2001-09-01")).isEqualTo("FAILED");

        incompletePublications.resubmitIncompletePublicationsOlderThan(Duration.ZERO);
        verify(jmsTemplate, timeout(5000).times(2)).convertAndSend(StatsRefreshQueues.QUEUE, expected);
        await("deleted once sent", () -> publications("2001-09-01") == 0);
    }

    /** {@code value} is a date, or the start of one ("2002-"). */
    private long publications(String value) {
        return jdbcTemplate.queryForObject("select count(*) from EVENT_PUBLICATION where SERIALIZED_EVENT like ?",
                Long.class, like(value));
    }

    private long statusCount(String value, String status) {
        return jdbcTemplate.queryForObject("select count(*) from EVENT_PUBLICATION where SERIALIZED_EVENT like ? "
                + "and STATUS = ?", Long.class, like(value), status);
    }

    private String status(String date) {
        return jdbcTemplate.queryForList("select STATUS from EVENT_PUBLICATION where SERIALIZED_EVENT like ?",
                String.class, like(date)).stream().findFirst().orElse(null);
    }

    private static String like(String value) {
        return "%\"" + value + (value.endsWith("-") ? "%" : "\"%");
    }

    private void awaitNoPublications() {
        await("earlier tests' events sent", () -> jdbcTemplate.queryForObject(
                "select count(*) from EVENT_PUBLICATION", Long.class) == 0);
    }

    private static void await(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as(what + " within 15s").isLessThan(deadline);
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }

    @Test
    void notSentWhenTheTransactionRollsBack() {
        transaction.executeWithoutResult(status -> {
            statsChanges.snapshotsChanged(Instant.parse("2026-03-01T03:00:00Z"));
            status.setRollbackOnly();
        });

        verify(jmsTemplate, after(500).never()).convertAndSend(eq(StatsRefreshQueues.QUEUE), any(Object.class));
    }

    @Test
    void aMessageThatKeepsFailingEndsInTheDeadLetterQueueAndIsLogged(CapturedOutput output) throws Exception {
        // Let earlier tests' refreshes go first, so the timing below only measures the redeliveries.
        StatsQueue.awaitDrained(jmsTemplate, jdbcTemplate);
        String marker = "poison-" + Instant.now().toEpochMilli();
        // Claims to be a refresh message but isn't valid JSON: conversion fails on every delivery.
        jmsTemplate.send(StatsRefreshQueues.QUEUE, session -> {
            var message = session.createTextMessage("{not json " + marker);
            message.setStringProperty("_type", "stats-refresh");
            return message;
        });

        // 4 deliveries, 1s + 2s + 4s apart (docker/artemis/broker.properties), then the dead letter queue.
        long start = System.nanoTime();
        while (deadLetterLine(output, marker) == null) {
            assertThat(Duration.ofNanos(System.nanoTime() - start)).as("dead letter logged within 30s")
                    .isLessThan(Duration.ofSeconds(30));
            Thread.sleep(200);
        }
        assertThat(Duration.ofNanos(System.nanoTime() - start)).as("after the redelivery delays")
                .isGreaterThanOrEqualTo(Duration.ofSeconds(7));
        assertThat(deadLetterLine(output, marker)).contains("ERROR")
                .contains("from " + StatsRefreshQueues.QUEUE);
        assertThat(output.getOut().lines().filter(line -> line.contains("Execution of JMS message listener failed")))
                .as("failed deliveries").hasSize(4);
    }

    private static String deadLetterLine(CapturedOutput output, String marker) {
        return output.getOut().lines()
                .filter(line -> line.contains("moved to " + StatsRefreshQueues.DEAD_LETTER_QUEUE)
                        && line.contains(marker))
                .findFirst().orElse(null);
    }

    @Test
    void aValidMessageIsProcessedByTheListener(CapturedOutput output) {
        jmsTemplate.convertAndSend(StatsRefreshQueues.QUEUE, StatsRefreshMessage.metricsChanged(LocalDate.now()));

        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (!output.getOut().contains("Recomputed statistics")) {
            assertThat(System.nanoTime()).as("listener ran within 20s").isLessThan(deadline);
            Thread.onSpinWait();
        }
    }
}
