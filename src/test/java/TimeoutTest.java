import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// One limit covers the whole run. A run that is not finished in time fails with a timeout.
class TimeoutTest {

    static final Duration SHORT_LIMIT = Duration.ofMillis(200);
    static final Duration SLOW_FILE_SLEEP = Duration.ofSeconds(10);
    // The slow run must end soon after the limit, not after the slow file's sleep.
    static final Duration PROMPT_RETURN = Duration.ofSeconds(2);
    static final Duration RUN_LIMIT = Duration.ofMillis(1_000);
    // Each file alone fits the limit, the two together do not.
    static final Duration PER_FILE_SLEEP = Duration.ofMillis(600);
    static final int THREADS = 2;
    static final int ONE_THREAD = 1;
    static final long LIGHT_KG = 20_000L;

    @TempDir
    Path dir;

    // A tally whose readFile sleeps first for every file accepted by the test.
    static BatchTally sleepingTally(Path dir, Duration limit, String slowFile, Duration sleep) {
        return new BatchTally(dir, limit) {
            @Override
            FileResult readFile(Path f) {
                if (slowFile == null || f.getFileName().toString().equals(slowFile)) {
                    sleep(sleep);
                }
                return super.readFile(f);
            }
        };
    }

    static void sleep(Duration d) {
        try {
            Thread.sleep(d.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while sleeping", e);
        }
    }

    void writeTwoFiles() throws Exception {
        Manifests.write(dir, "a.log", Manifests.line("VESSEL_001", "DUA001-01", "EXPORT",
                LIGHT_KG));
        Manifests.write(dir, "b.log", Manifests.line("VESSEL_002", "DUA002-01", "EXPORT",
                LIGHT_KG));
    }

    @Test
    void slowFileFailsTheRunWithTimeout() throws Exception {
        writeTwoFiles();
        BatchTally job = sleepingTally(dir, SHORT_LIMIT, "b.log", SLOW_FILE_SLEEP);
        long start = System.nanoTime();
        ManifestException e = assertThrows(ManifestException.class, () -> job.tally(THREADS));
        Duration took = Duration.ofNanos(System.nanoTime() - start);
        assertInstanceOf(TimeoutException.class, e.getCause());
        assertTrue(e.getMessage().contains("b.log"), e.getMessage());
        assertTrue(e.getMessage().contains("200 ms limit for the run"), e.getMessage());
        assertTrue(took.compareTo(PROMPT_RETURN) < 0, "took " + took);
    }

    @Test
    void totalWaitIsBoundedAcrossFiles() throws Exception {
        writeTwoFiles();
        BatchTally job = sleepingTally(dir, RUN_LIMIT, null, PER_FILE_SLEEP);
        ManifestException e = assertThrows(ManifestException.class, () -> job.tally(ONE_THREAD));
        assertInstanceOf(TimeoutException.class, e.getCause());
        assertTrue(e.getMessage().contains("b.log"), e.getMessage());
    }
}
