package com.sunasterisk.socialanalytics.websocket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.sunasterisk.socialanalytics.entity.RunStatus;
import jakarta.jms.Destination;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.jms.UncategorizedJmsException;
import org.springframework.jms.core.JmsTemplate;

@ExtendWith(OutputCaptureExtension.class)
class DashboardEventPublisherTests {

    private static final Instant NOW = Instant.parse("2026-11-20T03:00:00Z");

    private final JmsTemplate jmsTemplate = mock(JmsTemplate.class);
    private final DashboardEventPublisher publisher = new DashboardEventPublisher(jmsTemplate, new SyncTaskExecutor());

    @Test
    void sendsEventsToTheJmsTopicOfAllInstances() throws Exception {
        DashboardEvent stats = new DashboardEvent.StatsUpdated(NOW, LocalDate.of(2026, 11, 1),
                LocalDate.of(2026, 11, 20));
        DashboardEvent job = new DashboardEvent.JobFinished(NOW, 7, RunStatus.PARTIAL, NOW);

        publisher.publish(stats);
        publisher.publish(job);

        verify(jmsTemplate).convertAndSend(DashboardEventPublisher.TOPIC, stats);
        verify(jmsTemplate).convertAndSend(DashboardEventPublisher.TOPIC, job);
        assertThat(DashboardEventPublisher.TOPIC.getTopicName()).isEqualTo("analytics.dashboard-events");
        assertThat(stats.type()).isEqualTo("STATS_UPDATED");
        assertThat(job.type()).isEqualTo("JOB_FINISHED");
    }

    @Test
    void aBrokerFailureIsLoggedNotThrown(CapturedOutput output) {
        doThrow(new UncategorizedJmsException("broker stopped")).when(jmsTemplate)
                .convertAndSend(any(Destination.class), any(Object.class));

        assertThatCode(() -> publisher.publish(new DashboardEvent.JobFinished(NOW, 7, RunStatus.FAILED, NOW)))
                .doesNotThrowAnyException();
        assertThat(output.getOut()).contains("Could not send").contains("analytics.dashboard-events");
    }

    @Test
    void aFullQueueDropsTheEvent(CapturedOutput output) {
        TaskExecutor full = task -> {
            throw new TaskRejectedException("full");
        };

        assertThatCode(() -> new DashboardEventPublisher(jmsTemplate, full)
                .publish(new DashboardEvent.JobFinished(NOW, 7, RunStatus.FAILED, NOW)))
                .doesNotThrowAnyException();
        assertThat(output.getOut()).contains("Dropped").contains("dashboardEventSendExecutor");
        verifyNoInteractions(jmsTemplate);
    }
}
