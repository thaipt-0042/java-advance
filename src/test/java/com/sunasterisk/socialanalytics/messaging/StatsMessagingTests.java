package com.sunasterisk.socialanalytics.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.sunasterisk.socialanalytics.service.StatsChanges;
import com.sunasterisk.socialanalytics.service.StatsRefreshMessage;
import com.sunasterisk.socialanalytics.support.StatsQueue;
import com.sunasterisk.socialanalytics.support.TestcontainersConfiguration;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jms.UncategorizedJmsException;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.modulith.events.IncompleteEventPublications;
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

        // 18:00 UTC is 01:00 the next day in Vietnam.
        verify(jmsTemplate).convertAndSend(StatsRefreshQueues.QUEUE,
                StatsRefreshMessage.metricsChanged(LocalDate.of(2026, 3, 2)));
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
        assertThat(publications("2001-07-01")).as("kept to be sent again").isEqualTo(1);

        incompletePublications.resubmitIncompletePublicationsOlderThan(Duration.ZERO);

        verify(jmsTemplate, times(2)).convertAndSend(StatsRefreshQueues.QUEUE, expected);
        assertThat(publications("2001-07-01")).as("deleted once sent").isZero();
    }

    private long publications(String fromDate) {
        return jdbcTemplate.queryForObject("select count(*) from EVENT_PUBLICATION where SERIALIZED_EVENT like ?",
                Long.class, "%\"" + fromDate + "\"%");
    }

    @Test
    void notSentWhenTheTransactionRollsBack() {
        transaction.executeWithoutResult(status -> {
            statsChanges.snapshotsChanged(Instant.parse("2026-03-01T03:00:00Z"));
            status.setRollbackOnly();
        });

        verify(jmsTemplate, never()).convertAndSend(eq(StatsRefreshQueues.QUEUE), any(Object.class));
    }

    @Test
    void aMessageThatKeepsFailingEndsInTheDeadLetterQueueAndIsLogged(CapturedOutput output) throws Exception {
        // Let earlier tests' refreshes go first, so the timing below only measures the redeliveries.
        StatsQueue.awaitDrained(jmsTemplate);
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
