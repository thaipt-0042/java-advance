package com.sunasterisk.socialanalytics.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.sunasterisk.socialanalytics.support.TestcontainersConfiguration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.test.context.ActiveProfiles;

/**
 * The {@code @Scheduled} jobs run on their own scheduler, not on the WebSocket broker's
 * ({@code messageBrokerTaskScheduler}, whose threads also send the STOMP heartbeats).
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, SchedulingTests.Probe.class})
@ActiveProfiles("test")
class SchedulingTests {

    @Autowired
    private Probe probe;

    @Test
    void scheduledJobsRunOnTheSchedulingPool() throws Exception {
        assertThat(probe.thread.get(10, TimeUnit.SECONDS)).startsWith("scheduling-");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Probe {

        final CompletableFuture<String> thread = new CompletableFuture<>();

        @Scheduled(fixedDelay = 100)
        void run() {
            thread.complete(Thread.currentThread().getName());
        }
    }
}
