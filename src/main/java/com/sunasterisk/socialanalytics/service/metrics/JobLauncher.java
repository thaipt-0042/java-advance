package com.sunasterisk.socialanalytics.service.metrics;

import net.javacrumbs.shedlock.core.SimpleLock;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

/**
 * Runs a manual run in the background ({@code @Async}, one thread), so the request that started it returns at
 * once. The job lock was taken by the request; it is released here when the run ends, whatever happens. A separate
 * bean from {@link MetricUpdateService} because {@code @Async} only works through the Spring proxy.
 */
@Service
public class JobLauncher {

    /** Name of the one-thread executor bean manual runs run on (defined in {@code AsyncConfig}). */
    public static final String EXECUTOR = "jobLauncherExecutor";

    @Async(EXECUTOR)
    public void launch(Runnable run, SimpleLock lock) {
        try {
            run.run();
        } finally {
            lock.unlock();
        }
    }
}
