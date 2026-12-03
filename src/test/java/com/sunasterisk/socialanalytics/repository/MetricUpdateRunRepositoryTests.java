package com.sunasterisk.socialanalytics.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.sunasterisk.socialanalytics.entity.MetricUpdateRun;
import com.sunasterisk.socialanalytics.entity.RunTrigger;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class MetricUpdateRunRepositoryTests extends JpaRepositoryTestBase {

    // Later than any run another test class may have committed to the shared database.
    private static final Instant T = Instant.parse("2099-01-01T00:00:00Z");

    @Autowired
    private MetricUpdateRunRepository repository;

    @Test
    void theLastUpdateIsTheEndOfTheLastSucceededOrPartialRun() {
        save(T, 1, 0);
        save(T.plusSeconds(3600), 2, 1);
        assertThat(repository.findLastUpdate()).contains(T.plusSeconds(3600 + 5));

        // A later FAILED run and a run still going don't count.
        save(T.plusSeconds(7200), 2, 2);
        repository.saveAndFlush(new MetricUpdateRun(RunTrigger.MANUAL, T.plusSeconds(10800)));
        assertThat(repository.findLastUpdate()).contains(T.plusSeconds(3600 + 5));
    }

    private void save(Instant startedAt, int accounts, int failed) {
        MetricUpdateRun run = new MetricUpdateRun(RunTrigger.SCHEDULED, startedAt);
        run.finish(startedAt.plusSeconds(5), accounts, failed, accounts - failed, failed == 0 ? null : "x");
        repository.saveAndFlush(run);
    }
}
